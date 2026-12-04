import { Router } from "express";
import { rateLimit } from "express-rate-limit";
import { createHash, randomBytes, randomUUID } from "node:crypto";
import { google } from "googleapis";
import { OAuth2Client } from "google-auth-library";
import { z } from "zod";
import { config } from "../../config.js";
import { db } from "../../db.js";
import { requireAccount, type AccountRequest } from "../auth/routes.js";

export const billingRoutes = Router();
const anonymousRoute = (path: string) => path === "/anonymous-entitlement" || path === "/send-authorizations/anonymous" || path === "/google-play/verify/anonymous" || /^\/send-authorizations\/anonymous\/[^/]+\/result$/.test(path);
billingRoutes.use((req, res, next) => req.path === "/google-play/rtdn" || anonymousRoute(req.path) ? next() : requireAccount(req, res, next));

const hash = (value: string) => createHash("sha256").update(value).digest("hex");
const accountRef = (userId: string) => hash(`${config.PLAY_PACKAGE_NAME}:${userId}`).slice(0, 64);
const anonymousAccountRef = (installationId: string) => hash(`${config.PLAY_PACKAGE_NAME}:anonymous:${installationId}`).slice(0, 64);
const anonymousPlayVerifyLimit = rateLimit({ windowMs: 15 * 60_000, limit: 20, standardHeaders: true, legacyHeaders: false });

function anonymousEntitlement(installationId: string) {
  db.prepare("INSERT OR IGNORE INTO anonymous_quotas(installation_id) VALUES(?)").run(installationId);
  const quota = db.prepare("SELECT free_quota,used FROM anonymous_quotas WHERE installation_id=?").get(installationId) as { free_quota: number; used: number };
  const subscription = db.prepare(`SELECT product_id,state,expiry_at FROM anonymous_play_subscriptions
    WHERE installation_id=? AND state IN ('SUBSCRIPTION_STATE_ACTIVE','SUBSCRIPTION_STATE_IN_GRACE_PERIOD','SUBSCRIPTION_STATE_CANCELED')
    ORDER BY expiry_at DESC LIMIT 1`).get(installationId) as { product_id: string; state: string; expiry_at: string | null } | undefined;
  const subscriptionActive = !!subscription?.expiry_at && Date.parse(subscription.expiry_at) > Date.now();
  return {
    state: subscriptionActive ? "active" : (quota.used < quota.free_quota ? "free" : "subscription_required"),
    source: subscriptionActive ? "google_play" : "free",
    planId: subscriptionActive ? subscription!.product_id : null,
    expiresAt: subscriptionActive ? subscription!.expiry_at : null,
    freeUsed: quota.used,
    freeGranted: quota.free_quota,
    freeRemaining: Math.max(0, quota.free_quota - quota.used),
    productId: config.PLAY_SUBSCRIPTION_PRODUCT_ID,
    billingAvailable: Boolean(config.PLAY_SERVICE_ACCOUNT_JSON),
    obfuscatedAccountId: anonymousAccountRef(installationId)
  };
}

billingRoutes.get("/anonymous-entitlement", (req, res) => {
  const installationId = z.string().uuid().safeParse(req.query.installationId);
  if (!installationId.success) return res.status(400).json({ error: "invalid_device" });
  res.json(anonymousEntitlement(installationId.data));
});

billingRoutes.post("/send-authorizations/anonymous", (req, res) => {
  const parsed = z.object({
    callId: z.string().min(1).max(200),
    deviceId: z.string().uuid(),
    recipientHash: z.string().regex(/^[a-f0-9]{64}$/i),
    automatic: z.boolean().default(true)
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_send_authorization", details: parsed.error.flatten() });
  const idempotencyKey = req.header("idempotency-key")?.trim();
  if (!idempotencyKey || idempotencyKey.length < 16 || idempotencyKey.length > 128) return res.status(400).json({ error: "idempotency_key_required" });

  const installationId = parsed.data.deviceId;
  db.prepare("INSERT OR IGNORE INTO anonymous_quotas(installation_id) VALUES(?)").run(installationId);
  const existing = db.prepare("SELECT id,status FROM anonymous_send_authorizations WHERE installation_id=? AND (call_id=? OR idempotency_key=?)")
    .get(installationId, parsed.data.callId, idempotencyKey) as { id: string; status: string } | undefined;
  if (existing && existing.status !== "failed") return res.json({ authorizationId: existing.id, authorized: true, duplicateRequest: true, entitlement: anonymousEntitlement(installationId), anonymous: true });

  const id = existing?.id ?? randomUUID();
  const reserve = db.transaction(() => {
    const quota = db.prepare("SELECT free_quota,used FROM anonymous_quotas WHERE installation_id=?")
      .get(installationId) as { free_quota: number; used: number };
    const grant = anonymousEntitlement(installationId);
    const quotaSource = grant.state === "active" ? "subscription" : "free";
    if (parsed.data.automatic) {
      const duplicate = db.prepare("SELECT call_id FROM anonymous_send_authorizations WHERE installation_id=? AND recipient_hash=? AND status IN ('authorized','confirmed','uncertain') LIMIT 1")
        .get(installationId, parsed.data.recipientHash);
      if (duplicate) return "duplicate_recipient" as const;
    }
    if (quotaSource === "free") {
      if (quota.used >= quota.free_quota) return "no_quota" as const;
      const changed = db.prepare("UPDATE anonymous_quotas SET used=used+1,updated_at=CURRENT_TIMESTAMP WHERE installation_id=? AND used<free_quota")
        .run(installationId);
      if (changed.changes !== 1) return "no_quota" as const;
    }
    if (existing) {
      db.prepare(`UPDATE anonymous_send_authorizations SET recipient_hash=?,automatic=?,quota_source=?,status='authorized',idempotency_key=?,finished_at=NULL
        WHERE id=? AND installation_id=? AND status='failed'`)
        .run(parsed.data.recipientHash, parsed.data.automatic ? 1 : 0, quotaSource, idempotencyKey, id, installationId);
    } else {
      db.prepare(`INSERT INTO anonymous_send_authorizations(id,installation_id,call_id,recipient_hash,automatic,quota_source,status,idempotency_key)
        VALUES(?,?,?,?,?,?,'authorized',?)`).run(id, installationId, parsed.data.callId, parsed.data.recipientHash, parsed.data.automatic ? 1 : 0, quotaSource, idempotencyKey);
    }
    return quotaSource;
  }).immediate();

  if (reserve === "duplicate_recipient") return res.status(409).json({ error: "recipient_already_replied", code: "duplicate_recipient" });
  if (reserve === "no_quota") return res.status(402).json({ error: "subscription_required", code: "subscription_required", entitlement: anonymousEntitlement(installationId) });
  res.status(201).json({ authorizationId: id, authorized: true, quotaSource: reserve, entitlement: anonymousEntitlement(installationId), anonymous: true });
});

billingRoutes.post("/send-authorizations/anonymous/:id/result", (req, res) => {
  const parsed = z.object({
    installationId: z.string().uuid(),
    status: z.enum(["confirmed", "failed_before_send", "uncertain"])
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_send_result" });
  const result = db.transaction(() => {
    const existing = db.prepare("SELECT status,quota_source FROM anonymous_send_authorizations WHERE id=? AND installation_id=?")
      .get(req.params.id, parsed.data.installationId) as { status: string; quota_source: string } | undefined;
    if (!existing) return "missing" as const;
    if (existing.status !== "authorized") return "already_finished" as const;
    const status = parsed.data.status === "failed_before_send" ? "failed" : parsed.data.status;
    db.prepare("UPDATE anonymous_send_authorizations SET status=?,finished_at=CURRENT_TIMESTAMP WHERE id=? AND installation_id=?")
      .run(status, req.params.id, parsed.data.installationId);
    if (parsed.data.status === "failed_before_send" && existing.quota_source === "free") {
      db.prepare("UPDATE anonymous_quotas SET used=MAX(0,used-1),updated_at=CURRENT_TIMESTAMP WHERE installation_id=?")
        .run(parsed.data.installationId);
    }
    return "updated" as const;
  }).immediate();
  if (result === "missing") return res.status(404).json({ error: "authorization_not_found" });
  res.json({ ok: true, entitlement: anonymousEntitlement(parsed.data.installationId) });
});

function entitlement(userId: string) {
  const quota = db.prepare("SELECT free_quota,used FROM free_quotas WHERE user_id=?").get(userId) as { free_quota: number; used: number } | undefined;
  const row = db.prepare("SELECT state,source,plan_id,valid_until FROM account_entitlements WHERE user_id=?").get(userId) as { state: string; source: string; plan_id: string | null; valid_until: string | null } | undefined;
  const subscriptionActive = row?.state === "active" && (!row.valid_until || Date.parse(row.valid_until) > Date.now());
  return {
    state: subscriptionActive ? "active" : (quota && quota.used < quota.free_quota ? "free" : "subscription_required"),
    source: subscriptionActive ? row?.source : "free",
    planId: subscriptionActive ? row?.plan_id : null,
    expiresAt: subscriptionActive ? row?.valid_until : null,
    freeUsed: quota?.used ?? 0,
    freeGranted: quota?.free_quota ?? 500,
    freeRemaining: Math.max(0, (quota?.free_quota ?? 500) - (quota?.used ?? 0)),
    productId: config.PLAY_SUBSCRIPTION_PRODUCT_ID,
    billingAvailable: Boolean(config.PLAY_SERVICE_ACCOUNT_JSON),
    obfuscatedAccountId: accountRef(userId)
  };
}

billingRoutes.get("/entitlement", (req, res) => {
  res.json(entitlement((req as AccountRequest).accountId!));
});

billingRoutes.post("/devices/register", (req, res) => {
  const parsed = z.object({ installationId: z.string().uuid(), anonymousQuotaId: z.string().uuid().optional(), name: z.string().trim().min(1).max(100).default("Android phone") }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_device", details: parsed.error.flatten() });
  const userId = (req as AccountRequest).accountId!;
  const existing = db.prepare("SELECT user_id FROM devices WHERE id=?").get(parsed.data.installationId) as { user_id: string | null } | undefined;
  if (existing?.user_id && existing.user_id !== userId) return res.status(409).json({ error: "device_linked_to_another_account" });
  const quotaId = parsed.data.anonymousQuotaId ?? parsed.data.installationId;
  db.prepare("INSERT OR IGNORE INTO anonymous_quotas(installation_id) VALUES(?)").run(quotaId);
  const quotaOwner = db.prepare("SELECT linked_user_id FROM anonymous_quotas WHERE installation_id=?").get(quotaId) as { linked_user_id: string | null };
  if (quotaOwner.linked_user_id && quotaOwner.linked_user_id !== userId) return res.status(409).json({ error: "device_quota_linked_to_another_account" });
  db.transaction(() => {
    db.prepare(`INSERT INTO devices(id,name,platform,user_id,last_seen_at,anonymous_quota_id) VALUES(?,?,'android',?,CURRENT_TIMESTAMP,?)
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,last_seen_at=CURRENT_TIMESTAMP,user_id=excluded.user_id,anonymous_quota_id=excluded.anonymous_quota_id`)
      .run(parsed.data.installationId, parsed.data.name, userId, quotaId);
    const anonymousQuota = db.prepare("SELECT used,linked_user_id FROM anonymous_quotas WHERE installation_id=?")
      .get(quotaId) as { used: number; linked_user_id: string | null };
    if (anonymousQuota.linked_user_id === null) {
      if (anonymousQuota.used) {
        db.prepare("UPDATE free_quotas SET used=MIN(free_quota,used+?),updated_at=CURRENT_TIMESTAMP WHERE user_id=?")
          .run(anonymousQuota.used, userId);
      }
      db.prepare("UPDATE anonymous_quotas SET linked_user_id=? WHERE installation_id=? AND linked_user_id IS NULL")
        .run(userId, quotaId);
    }
    const activeAnonymousSubscription = db.prepare(`SELECT product_id,expiry_at FROM anonymous_play_subscriptions
      WHERE installation_id=? AND state IN ('SUBSCRIPTION_STATE_ACTIVE','SUBSCRIPTION_STATE_IN_GRACE_PERIOD','SUBSCRIPTION_STATE_CANCELED')
      AND expiry_at>? ORDER BY expiry_at DESC LIMIT 1`).get(quotaId, new Date().toISOString()) as { product_id: string; expiry_at: string } | undefined;
    if (activeAnonymousSubscription) {
      db.prepare("UPDATE anonymous_play_subscriptions SET linked_user_id=? WHERE installation_id=?")
        .run(userId, quotaId);
      db.prepare("UPDATE account_entitlements SET state='active',source='google_play',plan_id=?,valid_until=?,updated_at=CURRENT_TIMESTAMP WHERE user_id=?")
        .run(activeAnonymousSubscription.product_id, activeAnonymousSubscription.expiry_at, userId);
    }
  })();
  res.json({ deviceId: parsed.data.installationId });
});

billingRoutes.post("/send-authorizations", (req, res) => {
  const parsed = z.object({
    callId: z.string().min(1).max(200),
    deviceId: z.string().uuid(),
    anonymousQuotaId: z.string().uuid().optional(),
    recipientHash: z.string().regex(/^[a-f0-9]{64}$/i),
    automatic: z.boolean().default(true)
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_send_authorization", details: parsed.error.flatten() });
  const userId = (req as AccountRequest).accountId!;
  const idempotencyKey = req.header("idempotency-key")?.trim();
  if (!idempotencyKey || idempotencyKey.length < 16 || idempotencyKey.length > 128) return res.status(400).json({ error: "idempotency_key_required" });
  const device = parsed.data.anonymousQuotaId
    ? db.prepare("SELECT id FROM devices WHERE id=? AND user_id=? AND platform='android' AND anonymous_quota_id=?")
      .get(parsed.data.deviceId, userId, parsed.data.anonymousQuotaId)
    : db.prepare("SELECT id FROM devices WHERE id=? AND user_id=? AND platform='android'").get(parsed.data.deviceId, userId);
  if (!device) return res.status(403).json({ error: "device_not_registered_to_account" });

  const existing = db.prepare("SELECT id,quota_source,status FROM whatsapp_send_authorizations WHERE user_id=? AND (call_id=? OR idempotency_key=?)")
    .get(userId, parsed.data.callId, idempotencyKey) as { id: string; quota_source: string; status: string } | undefined;
  if (existing) return res.json({ authorizationId: existing.id, authorized: true, duplicateRequest: true, entitlement: entitlement(userId) });

  const grant = entitlement(userId);
  if (grant.state !== "active" && grant.freeRemaining <= 0) return res.status(402).json({ error: "subscription_required", code: "subscription_required", entitlement: grant });
  const id = randomUUID();
  const source = grant.state === "active" ? "subscription" : "free";
  const reserve = db.transaction(() => {
    const duplicateRecipient = parsed.data.automatic
      ? db.prepare("SELECT call_id FROM whatsapp_send_authorizations WHERE user_id=? AND recipient_hash=? AND quota_source!='released' AND status IN ('authorized','confirmed','uncertain') LIMIT 1").get(userId, parsed.data.recipientHash)
      : undefined;
    if (duplicateRecipient) return { duplicateRecipient: true as const };
    if (source === "free") {
      const changed = db.prepare("UPDATE free_quotas SET used=used+1,updated_at=CURRENT_TIMESTAMP WHERE user_id=? AND used<free_quota").run(userId);
      if (changed.changes !== 1) return { noQuota: true as const };
    }
    if (parsed.data.anonymousQuotaId) {
      db.prepare("UPDATE anonymous_quotas SET used=MIN(free_quota,used+1),updated_at=CURRENT_TIMESTAMP WHERE installation_id=?")
        .run(parsed.data.anonymousQuotaId);
    }
    db.prepare(`INSERT INTO whatsapp_send_authorizations(id,user_id,device_id,anonymous_quota_id,call_id,recipient_hash,quota_source,status,idempotency_key)
      VALUES(?,?,?,?,?,?,?,'authorized',?)`).run(id, userId, parsed.data.deviceId, parsed.data.anonymousQuotaId ?? null, parsed.data.callId, parsed.data.recipientHash, source, idempotencyKey);
    return { authorized: true as const };
  }).immediate();
  if ("duplicateRecipient" in reserve) return res.status(409).json({ error: "recipient_already_replied", code: "duplicate_recipient" });
  if ("noQuota" in reserve) return res.status(402).json({ error: "subscription_required", code: "subscription_required", entitlement: entitlement(userId) });
  res.status(201).json({ authorizationId: id, authorized: true, quotaSource: source, entitlement: entitlement(userId) });
});

billingRoutes.post("/send-authorizations/:id/result", (req, res) => {
  const parsed = z.object({ status: z.enum(["confirmed", "failed_before_send", "uncertain"]) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_send_result" });
  const userId = (req as AccountRequest).accountId!;
  const status = parsed.data.status === "failed_before_send" ? "failed" : parsed.data.status;
  const updated = db.transaction(() => {
    const existing = db.prepare("SELECT quota_source,status,anonymous_quota_id FROM whatsapp_send_authorizations WHERE id=? AND user_id=?")
      .get(req.params.id, userId) as { quota_source: string; status: string; anonymous_quota_id: string | null } | undefined;
    if (!existing) return "missing";
    if (existing.status !== "authorized") return "already_finished";
    db.prepare("UPDATE whatsapp_send_authorizations SET status=?,finished_at=CURRENT_TIMESTAMP WHERE id=? AND user_id=?")
      .run(status, req.params.id, userId);
    if (parsed.data.status === "failed_before_send" && existing.quota_source === "free") {
      db.prepare("UPDATE free_quotas SET used=MAX(0,used-1),updated_at=CURRENT_TIMESTAMP WHERE user_id=?").run(userId);
    }
    if (parsed.data.status === "failed_before_send" && existing.anonymous_quota_id) {
      db.prepare("UPDATE anonymous_quotas SET used=MAX(0,used-1),updated_at=CURRENT_TIMESTAMP WHERE installation_id=?")
        .run(existing.anonymous_quota_id);
    }
    return "updated";
  }).immediate();
  if (updated === "missing") return res.status(404).json({ error: "authorization_not_found" });
  res.json({ ok: true, entitlement: entitlement(userId) });
});

billingRoutes.post("/google-play/verify/anonymous", anonymousPlayVerifyLimit, async (req, res) => {
  const parsed = z.object({
    installationId: z.string().uuid(),
    purchaseToken: z.string().min(20).max(5000),
    productId: z.string().min(1).max(200)
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_purchase" });
  if (!config.PLAY_SERVICE_ACCOUNT_JSON) return res.status(503).json({ error: "play_verification_not_configured" });
  if (parsed.data.productId !== config.PLAY_SUBSCRIPTION_PRODUCT_ID) return res.status(400).json({ error: "unknown_subscription_product" });

  const tokenHash = hash(parsed.data.purchaseToken);
  const knownAnonymousPurchase = db.prepare("SELECT 1 AS found FROM anonymous_play_subscriptions WHERE purchase_token_hash=? LIMIT 1")
    .get(tokenHash) as { found: number } | undefined;
  const existingAccountPurchase = db.prepare("SELECT user_id FROM play_subscriptions WHERE purchase_token_hash=?")
    .get(tokenHash) as { user_id: string } | undefined;

  try {
    const credentials = JSON.parse(config.PLAY_SERVICE_ACCOUNT_JSON) as Record<string, unknown>;
    const auth = new google.auth.GoogleAuth({ credentials, scopes: ["https://www.googleapis.com/auth/androidpublisher"] });
    const publisher = google.androidpublisher({ version: "v3", auth });
    const { data } = await publisher.purchases.subscriptionsv2.get({ packageName: config.PLAY_PACKAGE_NAME, token: parsed.data.purchaseToken });
    const line = data.lineItems?.find((item) => item.productId === parsed.data.productId);
    if (!line) return res.status(403).json({ error: "product_mismatch" });
    const extAccount = data.externalAccountIdentifiers?.obfuscatedExternalAccountId;
    const matchesInstall = extAccount === anonymousAccountRef(parsed.data.installationId);
    const matchesKnownAccount = !!existingAccountPurchase && extAccount === accountRef(existingAccountPurchase.user_id);
    if (extAccount && !matchesInstall && !knownAnonymousPurchase && !matchesKnownAccount) {
      return res.status(409).json({ error: "purchase_linked_to_another_installation" });
    }
    const expiryAt = line.expiryTime ?? null;
    const eligibleState = ["SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD", "SUBSCRIPTION_STATE_CANCELED"].includes(data.subscriptionState ?? "");
    if (!eligibleState || !expiryAt || Date.parse(expiryAt) <= Date.now()) {
      return res.status(402).json({ error: "subscription_not_active", subscriptionState: data.subscriptionState ?? "unknown" });
    }

    if (data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING") {
      await publisher.purchases.subscriptions.acknowledge({
        packageName: config.PLAY_PACKAGE_NAME,
        subscriptionId: parsed.data.productId,
        token: parsed.data.purchaseToken,
        requestBody: {}
      });
    }

    db.prepare("INSERT OR IGNORE INTO anonymous_quotas(installation_id) VALUES(?)").run(parsed.data.installationId);
    db.transaction(() => {
      db.prepare(`INSERT INTO anonymous_play_subscriptions(id,installation_id,linked_user_id,product_id,purchase_token_hash,state,expiry_at,latest_order_id,acknowledged,last_verified_at)
        VALUES(?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
        ON CONFLICT(installation_id,purchase_token_hash) DO UPDATE SET linked_user_id=excluded.linked_user_id,product_id=excluded.product_id,
        state=excluded.state,expiry_at=excluded.expiry_at,latest_order_id=excluded.latest_order_id,acknowledged=excluded.acknowledged,last_verified_at=CURRENT_TIMESTAMP`)
        .run(randomUUID(), parsed.data.installationId, existingAccountPurchase?.user_id ?? null, parsed.data.productId, tokenHash,
          data.subscriptionState!, expiryAt, line.latestSuccessfulOrderId ?? null,
          data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING" || data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED" ? 1 : 0);
      if (existingAccountPurchase) {
        db.prepare("UPDATE account_entitlements SET state='active',source='google_play',plan_id=?,valid_until=?,updated_at=CURRENT_TIMESTAMP WHERE user_id=?")
          .run(parsed.data.productId, expiryAt, existingAccountPurchase.user_id);
        if (data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING") {
          db.prepare("UPDATE play_subscriptions SET acknowledged=1 WHERE purchase_token_hash=?").run(tokenHash);
        }
      }
    })();

    res.json({ ok: true, entitlement: anonymousEntitlement(parsed.data.installationId) });
  } catch (error) {
    console.error(JSON.stringify({ event: "anonymous_play_subscription_verification_failed", installationId: parsed.data.installationId, error: String(error) }));
    res.status(502).json({ error: "play_verification_failed" });
  }
});

billingRoutes.post("/google-play/verify", async (req, res) => {
  const parsed = z.object({ purchaseToken: z.string().min(20).max(5000), productId: z.string().min(1).max(200) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_purchase" });
  if (!config.PLAY_SERVICE_ACCOUNT_JSON) return res.status(503).json({ error: "play_verification_not_configured" });
  if (parsed.data.productId !== config.PLAY_SUBSCRIPTION_PRODUCT_ID) return res.status(400).json({ error: "unknown_subscription_product" });
  const userId = (req as AccountRequest).accountId!;
  const credentials = JSON.parse(config.PLAY_SERVICE_ACCOUNT_JSON) as Record<string, unknown>;
  const auth = new google.auth.GoogleAuth({ credentials, scopes: ["https://www.googleapis.com/auth/androidpublisher"] });
  const publisher = google.androidpublisher({ version: "v3", auth });
  try {
    const { data } = await publisher.purchases.subscriptionsv2.get({ packageName: config.PLAY_PACKAGE_NAME, token: parsed.data.purchaseToken });
    const line = data.lineItems?.find((item) => item.productId === parsed.data.productId);
    if (!line) return res.status(403).json({ error: "product_mismatch" });
    const extAccount = data.externalAccountIdentifiers?.obfuscatedExternalAccountId;
    const linkedAnonymousPurchase = db.prepare("SELECT linked_user_id FROM anonymous_play_subscriptions WHERE purchase_token_hash=? LIMIT 1")
      .get(hash(parsed.data.purchaseToken)) as { linked_user_id: string | null } | undefined;
    if (extAccount !== accountRef(userId) && linkedAnonymousPurchase?.linked_user_id !== userId) return res.status(409).json({ error: "purchase_linked_to_another_account" });
    const expiryAt = line.expiryTime ?? null;
    const withinTerm = !!expiryAt && Date.parse(expiryAt) > Date.now();
    const eligibleState = ["SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD", "SUBSCRIPTION_STATE_CANCELED"].includes(data.subscriptionState ?? "");
    const active = eligibleState && withinTerm;
    if (!active) return res.status(402).json({ error: "subscription_not_active", subscriptionState: data.subscriptionState ?? "unknown" });

    const tokenHash = hash(parsed.data.purchaseToken);
    const linked = db.prepare("SELECT user_id FROM play_subscriptions WHERE purchase_token_hash=?").get(tokenHash) as { user_id: string } | undefined;
    if (linked && linked.user_id !== userId) return res.status(409).json({ error: "purchase_linked_to_another_account" });
    db.transaction(() => {
      db.prepare(`INSERT INTO play_subscriptions(id,user_id,product_id,purchase_token_hash,state,expiry_at,latest_order_id,acknowledged,last_verified_at)
        VALUES(?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
        ON CONFLICT(purchase_token_hash) DO UPDATE SET state=excluded.state,expiry_at=excluded.expiry_at,latest_order_id=excluded.latest_order_id,last_verified_at=CURRENT_TIMESTAMP`)
        .run(randomUUID(), userId, parsed.data.productId, tokenHash, data.subscriptionState!, expiryAt, line.latestSuccessfulOrderId ?? null,
          data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED" ? 1 : 0);
      db.prepare("UPDATE account_entitlements SET state='active',source='google_play',plan_id=?,valid_until=?,updated_at=CURRENT_TIMESTAMP WHERE user_id=?")
        .run(parsed.data.productId, expiryAt, userId);
    })();

    if (data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING") {
      await publisher.purchases.subscriptions.acknowledge({
        packageName: config.PLAY_PACKAGE_NAME,
        subscriptionId: parsed.data.productId,
        token: parsed.data.purchaseToken,
        requestBody: {}
      });
      db.prepare("UPDATE play_subscriptions SET acknowledged=1 WHERE purchase_token_hash=?").run(tokenHash);
    }
    res.json({ ok: true, entitlement: entitlement(userId) });
  } catch (error) {
    console.error(JSON.stringify({ event: "play_subscription_verification_failed", userId, error: String(error) }));
    res.status(502).json({ error: "play_verification_failed" });
  }
});

/** Google Play RTDN push: verify Pub/Sub OIDC identity, dedupe, then re-read state from Play. */
billingRoutes.post("/google-play/rtdn", async (req, res) => {
  if (!config.PUBSUB_OIDC_AUDIENCE || !config.PUBSUB_OIDC_EMAIL) return res.status(503).json({ error: "play_rtdn_not_configured" });
  if (!config.PLAY_SERVICE_ACCOUNT_JSON) return res.status(503).json({ error: "play_verification_not_configured" });
  const authorization = req.header("authorization") ?? "";
  const jwt = authorization.match(/^Bearer\s+(.+)$/i)?.[1];
  if (!jwt) return res.sendStatus(401);
  try {
    const ticket = await new OAuth2Client().verifyIdToken({ idToken: jwt, audience: config.PUBSUB_OIDC_AUDIENCE });
    if (ticket.getPayload()?.email !== config.PUBSUB_OIDC_EMAIL || ticket.getPayload()?.email_verified !== true) return res.sendStatus(401);
  } catch { return res.sendStatus(401); }
  const message = req.body?.message;
  if (typeof message?.messageId !== "string" || typeof message?.data !== "string") return res.status(400).json({ error: "invalid_pubsub_message" });
  const inserted = db.prepare("INSERT OR IGNORE INTO play_rtdn_messages(message_id) VALUES(?)").run(message.messageId);
  if (inserted.changes === 0) return res.json({ ok: true, duplicate: true });
  try {
    const notification = JSON.parse(Buffer.from(message.data, "base64").toString("utf8")) as {
      packageName?: string; subscriptionNotification?: { purchaseToken?: string; subscriptionId?: string; notificationType?: number };
    };
    const purchaseToken = notification.subscriptionNotification?.purchaseToken;
    const productId = notification.subscriptionNotification?.subscriptionId;
    if (notification.packageName !== config.PLAY_PACKAGE_NAME || !purchaseToken || !productId) {
      db.prepare("UPDATE play_rtdn_messages SET processed_at=CURRENT_TIMESTAMP WHERE message_id=?").run(message.messageId);
      return res.json({ ok: true, ignored: true });
    }
    const tokenHash = hash(purchaseToken);
    const linked = db.prepare("SELECT user_id FROM play_subscriptions WHERE purchase_token_hash=?").get(tokenHash) as { user_id: string } | undefined;
    const anonymousLinked = db.prepare("SELECT DISTINCT linked_user_id FROM anonymous_play_subscriptions WHERE purchase_token_hash=?")
      .all(tokenHash) as Array<{ linked_user_id: string | null }>;
    const anonymousUserIds = anonymousLinked.map((row) => row.linked_user_id).filter((value): value is string => !!value);
    if (!linked && anonymousLinked.length === 0) {
      db.prepare("UPDATE play_rtdn_messages SET processed_at=CURRENT_TIMESTAMP WHERE message_id=?").run(message.messageId);
      return res.json({ ok: true, ignored: true });
    }
    const auth = new google.auth.GoogleAuth({
      credentials: JSON.parse(config.PLAY_SERVICE_ACCOUNT_JSON) as Record<string, unknown>,
      scopes: ["https://www.googleapis.com/auth/androidpublisher"]
    });
    const publisher = google.androidpublisher({ version: "v3", auth });
    const { data } = await publisher.purchases.subscriptionsv2.get({ packageName: config.PLAY_PACKAGE_NAME, token: purchaseToken });
    const line = data.lineItems?.find((item) => item.productId === productId);
    const expiryAt = line?.expiryTime ?? null;
    const active = !!expiryAt && Date.parse(expiryAt) > Date.now() && [
      "SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD", "SUBSCRIPTION_STATE_CANCELED"
    ].includes(data.subscriptionState ?? "");
    db.transaction(() => {
      if (linked) {
        db.prepare("UPDATE play_subscriptions SET state=?,expiry_at=?,latest_order_id=?,acknowledged=?,last_verified_at=CURRENT_TIMESTAMP WHERE purchase_token_hash=?")
          .run(data.subscriptionState ?? "unknown", expiryAt, line?.latestSuccessfulOrderId ?? null,
            data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED" ? 1 : 0, tokenHash);
      }
      db.prepare("UPDATE anonymous_play_subscriptions SET state=?,expiry_at=?,latest_order_id=?,acknowledged=?,last_verified_at=CURRENT_TIMESTAMP WHERE purchase_token_hash=?")
        .run(data.subscriptionState ?? "unknown", expiryAt, line?.latestSuccessfulOrderId ?? null,
          data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED" ? 1 : 0, tokenHash);
      for (const userId of new Set([linked?.user_id, ...anonymousUserIds].filter((value): value is string => !!value))) {
        db.prepare("UPDATE account_entitlements SET state=?,source='google_play',plan_id=?,valid_until=?,updated_at=CURRENT_TIMESTAMP WHERE user_id=? AND source='google_play'")
          .run(active ? "active" : "expired", productId, expiryAt, userId);
      }
      db.prepare("UPDATE play_rtdn_messages SET processed_at=CURRENT_TIMESTAMP WHERE message_id=?").run(message.messageId);
    })();
    res.json({ ok: true, subscriptionState: data.subscriptionState ?? "unknown" });
  } catch (error) {
    db.prepare("DELETE FROM play_rtdn_messages WHERE message_id=? AND processed_at IS NULL").run(message.messageId);
    console.error(JSON.stringify({ event: "play_rtdn_processing_failed", messageId: message.messageId, error: String(error) }));
    res.status(500).json({ error: "play_rtdn_processing_failed" });
  }
});
