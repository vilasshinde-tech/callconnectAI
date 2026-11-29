import { Router } from "express";
import { createHash, randomBytes, randomUUID } from "node:crypto";
import { google } from "googleapis";
import { OAuth2Client } from "google-auth-library";
import { z } from "zod";
import { config } from "../../config.js";
import { db } from "../../db.js";
import { requireAccount, type AccountRequest } from "../auth/routes.js";

export const billingRoutes = Router();
billingRoutes.use((req, res, next) => req.path === "/google-play/rtdn" ? next() : requireAccount(req, res, next));

const hash = (value: string) => createHash("sha256").update(value).digest("hex");
const accountRef = (userId: string) => hash(`${config.PLAY_PACKAGE_NAME}:${userId}`).slice(0, 64);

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
  const parsed = z.object({ installationId: z.string().uuid(), name: z.string().trim().min(1).max(100).default("Android phone") }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_device", details: parsed.error.flatten() });
  const userId = (req as AccountRequest).accountId!;
  const existing = db.prepare("SELECT user_id FROM devices WHERE id=?").get(parsed.data.installationId) as { user_id: string | null } | undefined;
  if (existing && existing.user_id !== userId) return res.status(409).json({ error: "device_linked_to_another_account" });
  db.prepare(`INSERT INTO devices(id,name,platform,user_id,last_seen_at) VALUES(?,?,'android',?,CURRENT_TIMESTAMP)
    ON CONFLICT(id) DO UPDATE SET name=excluded.name,last_seen_at=CURRENT_TIMESTAMP`)
    .run(parsed.data.installationId, parsed.data.name, userId);
  res.json({ deviceId: parsed.data.installationId });
});

billingRoutes.post("/send-authorizations", (req, res) => {
  const parsed = z.object({
    callId: z.string().min(1).max(200),
    deviceId: z.string().uuid(),
    recipientHash: z.string().regex(/^[a-f0-9]{64}$/i),
    automatic: z.boolean().default(true)
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_send_authorization", details: parsed.error.flatten() });
  const userId = (req as AccountRequest).accountId!;
  const idempotencyKey = req.header("idempotency-key")?.trim();
  if (!idempotencyKey || idempotencyKey.length < 16 || idempotencyKey.length > 128) return res.status(400).json({ error: "idempotency_key_required" });
  const device = db.prepare("SELECT id FROM devices WHERE id=? AND user_id=? AND platform='android'").get(parsed.data.deviceId, userId);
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
    db.prepare(`INSERT INTO whatsapp_send_authorizations(id,user_id,device_id,call_id,recipient_hash,quota_source,status,idempotency_key)
      VALUES(?,?,?,?,?,?,'authorized',?)`).run(id, userId, parsed.data.deviceId, parsed.data.callId, parsed.data.recipientHash, source, idempotencyKey);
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
    const existing = db.prepare("SELECT quota_source,status FROM whatsapp_send_authorizations WHERE id=? AND user_id=?")
      .get(req.params.id, userId) as { quota_source: string; status: string } | undefined;
    if (!existing) return "missing";
    if (existing.status !== "authorized") return "already_finished";
    db.prepare("UPDATE whatsapp_send_authorizations SET status=?,finished_at=CURRENT_TIMESTAMP WHERE id=? AND user_id=?")
      .run(status, req.params.id, userId);
    if (parsed.data.status === "failed_before_send" && existing.quota_source === "free") {
      db.prepare("UPDATE free_quotas SET used=MAX(0,used-1),updated_at=CURRENT_TIMESTAMP WHERE user_id=?").run(userId);
    }
    return "updated";
  }).immediate();
  if (updated === "missing") return res.status(404).json({ error: "authorization_not_found" });
  res.json({ ok: true, entitlement: entitlement(userId) });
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
    if (extAccount !== accountRef(userId)) return res.status(409).json({ error: "purchase_linked_to_another_account" });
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
    if (!linked) {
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
      db.prepare("UPDATE play_subscriptions SET state=?,expiry_at=?,latest_order_id=?,acknowledged=?,last_verified_at=CURRENT_TIMESTAMP WHERE purchase_token_hash=?")
        .run(data.subscriptionState ?? "unknown", expiryAt, line?.latestSuccessfulOrderId ?? null,
          data.acknowledgementState === "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED" ? 1 : 0, tokenHash);
      db.prepare("UPDATE account_entitlements SET state=?,source='google_play',plan_id=?,valid_until=?,updated_at=CURRENT_TIMESTAMP WHERE user_id=? AND source='google_play'")
        .run(active ? "active" : "expired", productId, expiryAt, linked.user_id);
      db.prepare("UPDATE play_rtdn_messages SET processed_at=CURRENT_TIMESTAMP WHERE message_id=?").run(message.messageId);
    })();
    res.json({ ok: true, subscriptionState: data.subscriptionState ?? "unknown" });
  } catch (error) {
    db.prepare("DELETE FROM play_rtdn_messages WHERE message_id=? AND processed_at IS NULL").run(message.messageId);
    console.error(JSON.stringify({ event: "play_rtdn_processing_failed", messageId: message.messageId, error: String(error) }));
    res.status(500).json({ error: "play_rtdn_processing_failed" });
  }
});
