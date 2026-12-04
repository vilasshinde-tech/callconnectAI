import { Router, type Request, type Response, type NextFunction } from "express";
import { createHash, randomBytes, randomUUID, timingSafeEqual } from "node:crypto";
import { z } from "zod";
import { rateLimit } from "express-rate-limit";
import { config } from "../../config.js";
import { db } from "../../db.js";
import { activateAccount, adjustFreeQuota, createAccount, listAccounts, listAdminAudit, revokeAccount } from "./admin.js";

export const adminRoutes = Router();

type AdminRequest = Request & { adminUsername?: string; adminSessionId?: string };
type AdminSession = { id: string; username: string };
const ADMIN_SESSION_TTL_MS = 30 * 24 * 60 * 60_000;
const tokenHash = (token: string) => createHash("sha256").update(token).digest("hex");
const sameSecret = (supplied: string, expected: string) =>
  timingSafeEqual(createHash("sha256").update(supplied).digest(), createHash("sha256").update(expected).digest());
const adminLoginLimit = rateLimit({
  windowMs: 15 * 60_000,
  limit: 5,
  standardHeaders: true,
  legacyHeaders: false,
  handler: (_req, res) => res.status(429).json({
    error: "too_many_attempts",
    message: "Too many admin sign-in attempts. Wait 15 minutes before trying again."
  })
});

function findAdminSession(token: string): AdminSession | undefined {
  if (token.length < 32) return undefined;
  return db.prepare(`SELECT id,username FROM admin_sessions
    WHERE token_hash=? AND revoked_at IS NULL AND datetime(expires_at)>CURRENT_TIMESTAMP`)
    .get(tokenHash(token)) as AdminSession | undefined;
}

export function isAdminSessionToken(token: string): boolean {
  const session = findAdminSession(token);
  if (!session) return false;
  touchAdminSession(session.id);
  return true;
}

function touchAdminSession(sessionId: string) {
  const expiresAt = new Date(Date.now() + ADMIN_SESSION_TTL_MS).toISOString();
  db.prepare("UPDATE admin_sessions SET expires_at=? WHERE id=? AND revoked_at IS NULL").run(expiresAt, sessionId);
}

adminRoutes.post("/login", adminLoginLimit, (req, res) => {
  if (!config.ADMIN_PASSWORD) return res.status(503).json({ error: "admin_login_not_configured", message: "Set ADMIN_PASSWORD in the backend environment." });
  const parsed = z.object({
    username: z.string().trim().min(1).max(64),
    password: z.string().min(1).max(256)
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_login", details: parsed.error.flatten() });

  const usernameMatches = sameSecret(parsed.data.username, config.ADMIN_USERNAME);
  const passwordMatches = sameSecret(parsed.data.password, config.ADMIN_PASSWORD);
  if (!usernameMatches || !passwordMatches) return res.status(401).json({ error: "invalid_credentials" });

  const token = randomBytes(48).toString("base64url");
  const expiresAt = new Date(Date.now() + ADMIN_SESSION_TTL_MS).toISOString();
  const id = randomUUID();
  db.prepare("DELETE FROM admin_sessions WHERE revoked_at IS NOT NULL OR datetime(expires_at)<=CURRENT_TIMESTAMP").run();
  db.prepare("INSERT INTO admin_sessions(id,username,token_hash,expires_at) VALUES(?,?,?,?)")
    .run(id, config.ADMIN_USERNAME, tokenHash(token), expiresAt);
  res.json({ token, username: config.ADMIN_USERNAME, expiresAt });
});

function requireAdmin(req: Request, res: Response, next: NextFunction) {
  const supplied = (req.header("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const admin = req as AdminRequest;
  if (config.ADMIN_API_TOKEN && sameSecret(supplied, config.ADMIN_API_TOKEN)) {
    admin.adminUsername = config.ADMIN_USERNAME;
    return next();
  }
  const session = findAdminSession(supplied);
  if (!session) return res.status(401).json({ error: "admin_unauthorized" });
  touchAdminSession(session.id);
  admin.adminUsername = session.username;
  admin.adminSessionId = session.id;
  next();
}

adminRoutes.use(requireAdmin);

adminRoutes.get("/me", (req, res) => res.json({ username: (req as AdminRequest).adminUsername }));

adminRoutes.post("/logout", (req, res) => {
  const sessionId = (req as AdminRequest).adminSessionId;
  if (sessionId) db.prepare("UPDATE admin_sessions SET revoked_at=CURRENT_TIMESTAMP WHERE id=? AND revoked_at IS NULL").run(sessionId);
  res.json({ ok: true });
});

adminRoutes.get("/summary", (_req, res) => {
  const userCounts = db.prepare(`SELECT COUNT(*) AS total,
      SUM(CASE WHEN date(u.created_at)=date('now') THEN 1 ELSE 0 END) AS new_today,
      SUM(CASE WHEN date(u.created_at)>=date('now','-6 days') THEN 1 ELSE 0 END) AS new_this_week,
      SUM(CASE WHEN strftime('%Y-%m',u.created_at)=strftime('%Y-%m','now') THEN 1 ELSE 0 END) AS new_this_month,
      (SELECT COUNT(DISTINCT user_id) FROM auth_sessions WHERE revoked_at IS NULL AND datetime(expires_at)>CURRENT_TIMESTAMP) AS with_live_sessions
    FROM users u`).get() as Record<string, number>;
  const subscriptionCounts = db.prepare(`SELECT
      SUM(CASE WHEN e.state='active' AND datetime(e.valid_until)>CURRENT_TIMESTAMP THEN 1 ELSE 0 END) AS active,
      SUM(CASE WHEN e.state='expired' OR (e.state='active' AND datetime(e.valid_until)<=CURRENT_TIMESTAMP) THEN 1 ELSE 0 END) AS expired,
      SUM(CASE WHEN COALESCE(e.state,'free')='free' THEN 1 ELSE 0 END) AS free,
      SUM(CASE WHEN COALESCE(q.used,0)>=COALESCE(q.free_quota,500) AND COALESCE(e.state,'free')!='active' THEN 1 ELSE 0 END) AS accounts_at_limit
    FROM users u LEFT JOIN account_entitlements e ON e.user_id=u.id LEFT JOIN free_quotas q ON q.user_id=u.id`).get() as Record<string, number>;
  const callCounts = db.prepare(`SELECT COUNT(*) AS total,
      SUM(CASE WHEN c.status='incoming' THEN 1 ELSE 0 END) AS incoming,
      SUM(CASE WHEN c.status='outgoing' THEN 1 ELSE 0 END) AS outgoing,
      SUM(CASE WHEN c.status='answered' THEN 1 ELSE 0 END) AS answered,
      SUM(CASE WHEN c.status='missed' THEN 1 ELSE 0 END) AS missed,
      SUM(CASE WHEN c.status='rejected' THEN 1 ELSE 0 END) AS rejected,
      COUNT(DISTINCT c.caller_number) AS unique_numbers,
      COALESCE(SUM(CASE WHEN c.status='answered' AND c.ended_at IS NOT NULL AND c.ended_at>=c.occurred_at
        THEN MAX(0,CAST((julianday(c.ended_at)-julianday(c.occurred_at))*86400 AS INTEGER)) ELSE 0 END),0) AS talk_seconds
    FROM calls c JOIN devices d ON d.id=c.device_id WHERE d.user_id IS NOT NULL`).get() as Record<string, number>;
  const messageCounts = db.prepare(`SELECT COUNT(*) AS attempted,
      SUM(CASE WHEN m.status IN ('sent','delivered','read','confirmed') THEN 1 ELSE 0 END) AS sent,
      SUM(CASE WHEN m.status IN ('delivered','read') THEN 1 ELSE 0 END) AS delivered,
      SUM(CASE WHEN m.status='failed' THEN 1 ELSE 0 END) AS failed,
      SUM(CASE WHEN m.status IN ('queued','pending','handoff','authorized','uncertain') THEN 1 ELSE 0 END) AS pending
    FROM messages m JOIN calls c ON c.id=m.call_id JOIN devices d ON d.id=c.device_id WHERE d.user_id IS NOT NULL`).get() as Record<string, number>;
  const deviceCounts = db.prepare(`SELECT COUNT(*) AS total,
      SUM(CASE WHEN last_seen_at>=datetime('now','-15 minutes') THEN 1 ELSE 0 END) AS recently_seen
    FROM devices WHERE user_id IS NOT NULL`).get() as Record<string, number>;
  const totalUsers = Number(userCounts.total ?? 0);
  const active = Number(subscriptionCounts.active ?? 0);
  res.json({
    accounts: totalUsers,
    active_subscriptions: active,
    accounts_at_limit: Number(subscriptionCounts.accounts_at_limit ?? 0),
    users: { total: totalUsers, with_live_sessions: Number(userCounts.with_live_sessions ?? 0),
      without_live_sessions: Math.max(0, totalUsers - Number(userCounts.with_live_sessions ?? 0)),
      new_today: Number(userCounts.new_today ?? 0), new_this_week: Number(userCounts.new_this_week ?? 0),
      new_this_month: Number(userCounts.new_this_month ?? 0), suspended: { available: false, reason: "Account suspension status is not stored yet." } },
    subscriptions: { active, expired: Number(subscriptionCounts.expired ?? 0), free: Number(subscriptionCounts.free ?? 0) },
    calls: { ...callCounts, total: Number(callCounts.total ?? 0), talk_seconds: Number(callCounts.talk_seconds ?? 0), answer_rate: null },
    messages: Object.fromEntries(Object.entries(messageCounts).map(([key,value]) => [key, Number(value ?? 0)])),
    devices: { total: Number(deviceCounts.total ?? 0), recently_seen: Number(deviceCounts.recently_seen ?? 0) },
    revenue: { available: false, reason: "Verified payment amounts are not recorded, so revenue cannot be calculated." },
    dataNotes: { activeUsers: "Users with at least one unexpired account session.", answerRate: "Not calculated because the synced call record does not reliably associate answered outcomes with incoming calls." }
  });
});

adminRoutes.get("/users", (req, res) => {
  const parsed = z.object({
    search: z.string().trim().max(100).optional(),
    subscription: z.enum(["free", "active", "expired", "revoked"]).optional(),
    page: z.coerce.number().int().min(1).default(1),
    pageSize: z.coerce.number().int().min(1).max(100).default(25)
  }).safeParse(req.query);
  if (!parsed.success) return res.status(400).json({ error: "invalid_user_filters", details: parsed.error.flatten() });
  const { search, subscription, page, pageSize } = parsed.data;
  const pattern = search ? `%${search.replace(/[\\%_]/g, "\\$&")}%` : null;
  const state = `CASE WHEN e.state='active' AND datetime(e.valid_until)<=CURRENT_TIMESTAMP THEN 'expired' ELSE COALESCE(e.state,'free') END`;
  const where = `(? IS NULL OR u.name LIKE ? ESCAPE '\\' OR COALESCE(u.email,'') LIKE ? ESCAPE '\\' OR u.id LIKE ? ESCAPE '\\')
    AND (? IS NULL OR ${state}=?)`;
  const args = [pattern,pattern,pattern,pattern,subscription ?? null,subscription ?? null];
  const total = (db.prepare(`SELECT COUNT(*) AS total FROM users u LEFT JOIN account_entitlements e ON e.user_id=u.id WHERE ${where}`).get(...args) as {total:number}).total;
  const users = db.prepare(`SELECT u.id,u.name,u.email,u.created_at,${state} AS entitlement_state,e.plan_id,e.valid_until,
      COALESCE(q.free_quota,500) AS free_quota,COALESCE(q.used,0) AS free_used,
      (SELECT COUNT(*) FROM devices d WHERE d.user_id=u.id) AS device_count
    FROM users u LEFT JOIN account_entitlements e ON e.user_id=u.id LEFT JOIN free_quotas q ON q.user_id=u.id
    WHERE ${where} ORDER BY u.created_at DESC LIMIT ? OFFSET ?`).all(...args,pageSize,(page-1)*pageSize);
  res.json({ page,pageSize,total,users });
});

adminRoutes.get("/devices", (req, res) => {
  const parsed = z.object({ search: z.string().trim().max(100).optional(), page: z.coerce.number().int().min(1).default(1), pageSize: z.coerce.number().int().min(1).max(100).default(25) }).safeParse(req.query);
  if (!parsed.success) return res.status(400).json({ error: "invalid_device_filters", details: parsed.error.flatten() });
  const {search,page,pageSize}=parsed.data;
  const pattern=search?`%${search.replace(/[\\%_]/g,"\\$&")}%`:null;
  const where=`d.user_id IS NOT NULL AND (? IS NULL OR d.id LIKE ? ESCAPE '\\' OR d.name LIKE ? ESCAPE '\\' OR u.name LIKE ? ESCAPE '\\' OR u.id LIKE ? ESCAPE '\\')`;
  const args=[pattern,pattern,pattern,pattern,pattern];
  const total=(db.prepare(`SELECT COUNT(*) AS total FROM devices d JOIN users u ON u.id=d.user_id WHERE ${where}`).get(...args) as {total:number}).total;
  const devices=db.prepare(`SELECT d.id,d.name,d.platform,d.created_at,d.last_seen_at,d.user_id,u.name AS user_name,
      CASE WHEN datetime(d.last_seen_at)>=datetime('now','-15 minutes') THEN 'online' ELSE 'inactive' END AS connection_status
    FROM devices d JOIN users u ON u.id=d.user_id WHERE ${where} ORDER BY d.last_seen_at DESC LIMIT ? OFFSET ?`)
    .all(...args,pageSize,(page-1)*pageSize);
  res.json({page,pageSize,total,devices});
});

adminRoutes.get("/analytics", (req, res) => {
  const parsed = z.object({
    from: z.string().date().optional(),
    to: z.string().date().optional(),
    userId: z.string().trim().min(1).max(100).optional(),
    deviceId: z.string().trim().min(1).max(100).optional(),
    includeTalkTimeByNumber: z.enum(["true", "false"]).optional().default("false").transform(value => value === "true"),
    numberSearch: z.string().trim().max(100).optional(),
    numberPage: z.coerce.number().int().min(1).default(1),
    numberPageSize: z.coerce.number().int().min(1).max(100).default(25)
  }).refine((value) => !value.from || !value.to || value.from <= value.to).safeParse(req.query);
  if (!parsed.success) return res.status(400).json({ error: "invalid_analytics_filters", details: parsed.error.flatten() });

  const { from, to, userId, deviceId, includeTalkTimeByNumber, numberSearch, numberPage, numberPageSize } = parsed.data;
  const where = `d.user_id IS NOT NULL AND (? IS NULL OR d.user_id=?) AND (? IS NULL OR d.id=?)
    AND (? IS NULL OR date(c.occurred_at)>=date(?)) AND (? IS NULL OR date(c.occurred_at)<=date(?))`;
  const args = [userId ?? null, userId ?? null, deviceId ?? null, deviceId ?? null,
    from ?? null, from ?? null, to ?? null, to ?? null];
  const calls = db.prepare(`
    SELECT COUNT(*) AS total_calls,
      SUM(CASE WHEN c.status='incoming' THEN 1 ELSE 0 END) AS incoming_calls,
      SUM(CASE WHEN c.status='outgoing' THEN 1 ELSE 0 END) AS outgoing_calls,
      SUM(CASE WHEN c.status='answered' THEN 1 ELSE 0 END) AS answered_calls,
      SUM(CASE WHEN c.status='missed' THEN 1 ELSE 0 END) AS missed_calls,
      SUM(CASE WHEN c.status='rejected' THEN 1 ELSE 0 END) AS rejected_calls,
      SUM(CASE WHEN c.status NOT IN ('incoming','outgoing','answered','missed','rejected') THEN 1 ELSE 0 END) AS other_calls,
      COUNT(DISTINCT c.caller_number) AS unique_phone_numbers,
      COALESCE(SUM(CASE WHEN c.status='answered' AND c.ended_at IS NOT NULL AND c.ended_at>=c.occurred_at
        THEN MAX(0,CAST((julianday(c.ended_at)-julianday(c.occurred_at))*86400 AS INTEGER)) ELSE 0 END),0) AS talk_seconds,
      COUNT(DISTINCT d.user_id) AS users_with_calls
    FROM calls c JOIN devices d ON d.id=c.device_id WHERE ${where}
  `).get(...args) as Record<string, number>;
  const users = db.prepare(`SELECT COUNT(*) AS total_users,
      SUM(CASE WHEN date(created_at)=date('now') THEN 1 ELSE 0 END) AS new_today,
      SUM(CASE WHEN date(created_at)>=date('now','-6 days') THEN 1 ELSE 0 END) AS new_last_7_days,
      SUM(CASE WHEN strftime('%Y-%m',created_at)=strftime('%Y-%m','now') THEN 1 ELSE 0 END) AS new_this_month,
      SUM(CASE WHEN e.state='active' AND datetime(e.valid_until)>CURRENT_TIMESTAMP THEN 1 ELSE 0 END) AS subscribed_users,
      SUM(CASE WHEN e.state='expired' OR (e.state='active' AND datetime(e.valid_until)<=CURRENT_TIMESTAMP) THEN 1 ELSE 0 END) AS expired_subscriptions
    FROM users u LEFT JOIN account_entitlements e ON e.user_id=u.id
    WHERE (? IS NULL OR u.id=?)`).get(userId ?? null, userId ?? null) as Record<string, number>;
  const messages = db.prepare(`SELECT COUNT(*) AS attempted,
      SUM(CASE WHEN m.status IN ('sent','delivered','read','confirmed') THEN 1 ELSE 0 END) AS sent,
      SUM(CASE WHEN m.status IN ('delivered','read') THEN 1 ELSE 0 END) AS delivered,
      SUM(CASE WHEN m.status='failed' THEN 1 ELSE 0 END) AS failed,
      SUM(CASE WHEN m.status IN ('queued','pending','handoff','authorized','uncertain') THEN 1 ELSE 0 END) AS pending
    FROM messages m JOIN calls c ON c.id=m.call_id JOIN devices d ON d.id=c.device_id
    WHERE d.user_id IS NOT NULL AND (? IS NULL OR d.user_id=?) AND (? IS NULL OR d.id=?)
      AND (? IS NULL OR date(c.occurred_at)>=date(?)) AND (? IS NULL OR date(c.occurred_at)<=date(?))`)
    .get(...args) as Record<string, number>;
  const daily = db.prepare(`SELECT date(c.occurred_at) AS day,COUNT(*) AS total,
      SUM(CASE WHEN c.status='incoming' THEN 1 ELSE 0 END) AS incoming,
      SUM(CASE WHEN c.status='outgoing' THEN 1 ELSE 0 END) AS outgoing,
      SUM(CASE WHEN c.status='answered' THEN 1 ELSE 0 END) AS answered,
      SUM(CASE WHEN c.status='missed' THEN 1 ELSE 0 END) AS missed,
      COALESCE(SUM(CASE WHEN c.status='answered' AND c.ended_at IS NOT NULL AND c.ended_at>=c.occurred_at
        THEN MAX(0,CAST((julianday(c.ended_at)-julianday(c.occurred_at))*86400 AS INTEGER)) ELSE 0 END),0) AS talk_seconds
    FROM calls c JOIN devices d ON d.id=c.device_id WHERE ${where}
    GROUP BY date(c.occurred_at) ORDER BY day`).all(...args);
  const userStats = db.prepare(`SELECT u.id AS user_id,u.name,COUNT(c.id) AS total_calls,
      SUM(CASE WHEN c.status='incoming' THEN 1 ELSE 0 END) AS incoming_calls,
      SUM(CASE WHEN c.status='outgoing' THEN 1 ELSE 0 END) AS outgoing_calls,
      SUM(CASE WHEN c.status='answered' THEN 1 ELSE 0 END) AS answered_calls,
      SUM(CASE WHEN c.status='missed' THEN 1 ELSE 0 END) AS missed_calls
    FROM users u JOIN devices d ON d.user_id=u.id JOIN calls c ON c.device_id=d.id
    WHERE (? IS NULL OR u.id=?) AND (? IS NULL OR d.id=?)
      AND (? IS NULL OR date(c.occurred_at)>=date(?)) AND (? IS NULL OR date(c.occurred_at)<=date(?))
    GROUP BY u.id ORDER BY total_calls DESC LIMIT 100`)
    .all(userId ?? null, userId ?? null, deviceId ?? null, deviceId ?? null,
      from ?? null, from ?? null, to ?? null, to ?? null);
  let talkTimeByNumber: { rows: Array<{ phone_number: string; total_calls: number; answered_calls: number; talk_seconds: number }>; total: number; page: number; pageSize: number } = {
    rows: [], total: 0, page: numberPage, pageSize: numberPageSize
  };
  if (includeTalkTimeByNumber) {
    const search = numberSearch || null;
    const numberWhere = `${where} AND c.caller_number IS NOT NULL AND trim(c.caller_number)<>''
      AND (? IS NULL OR instr(c.caller_number,?)>0)`;
    const numberArgs = [...args, search, search];
    const count = db.prepare(`SELECT COUNT(DISTINCT c.caller_number) AS total
      FROM calls c JOIN devices d ON d.id=c.device_id WHERE ${numberWhere}`)
      .get(...numberArgs) as { total: number };
    const rows = db.prepare(`SELECT c.caller_number AS phone_number, COUNT(*) AS total_calls,
        SUM(CASE WHEN c.status='answered' THEN 1 ELSE 0 END) AS answered_calls,
        COALESCE(SUM(CASE WHEN c.status='answered' AND c.ended_at IS NOT NULL AND c.ended_at>=c.occurred_at
          THEN MAX(0,CAST((julianday(c.ended_at)-julianday(c.occurred_at))*86400 AS INTEGER)) ELSE 0 END),0) AS talk_seconds
      FROM calls c JOIN devices d ON d.id=c.device_id WHERE ${numberWhere}
      GROUP BY c.caller_number ORDER BY talk_seconds DESC,total_calls DESC,c.caller_number ASC LIMIT ? OFFSET ?`)
      .all(...numberArgs, numberPageSize, (numberPage - 1) * numberPageSize) as Array<{ phone_number: string; total_calls: number; answered_calls: number; talk_seconds: number }>;
    talkTimeByNumber = { rows, total: Number(count.total ?? 0), page: numberPage, pageSize: numberPageSize };
    db.prepare(`INSERT INTO admin_data_access_audit(id,admin_username,dataset,filters_json) VALUES(?,?,?,?)`)
      .run(randomUUID(), (req as AdminRequest).adminUsername ?? "unknown", "talk_time_by_number", JSON.stringify({
        from: from ?? null, to: to ?? null, userId: userId ?? null, deviceId: deviceId ?? null,
        searchUsed: Boolean(search), page: numberPage, pageSize: numberPageSize
      }));
  }
  const talkSeconds = Number(calls.talk_seconds ?? 0);
  const answered = Number(calls.answered_calls ?? 0);
  const attempted = Number(messages.attempted ?? 0);
  res.json({
    filters: { from: from ?? null, to: to ?? null, userId: userId ?? null, deviceId: deviceId ?? null },
    users,
    calls: { ...calls, answer_rate: null, missed_rate: null,
      talk_seconds: talkSeconds, average_talk_seconds: answered ? Math.round(talkSeconds / answered) : 0,
      average_calls_per_user: Number(calls.users_with_calls ?? 0) ? Math.round(Number(calls.total_calls ?? 0) * 10 / Number(calls.users_with_calls)) / 10 : 0 },
    messages: { ...messages, success_rate: attempted ? Math.round(Number(messages.sent ?? 0) * 1000 / attempted) / 10 : 0 },
    trends: { daily, users: userStats, talkTimeByNumber },
    revenue: { available: false, reason: "Verified payment transaction records are not stored by this backend yet." },
    dataNotes: { callDirection: "Incoming/outgoing counts only include events explicitly recorded with those statuses. Current Android sync sends final call outcomes, so direction counts may be incomplete.",
      answerRate: "Not calculated because the current synced event model does not reliably identify whether answered and missed events were incoming.",
      talkTime: "Calculated only for answered calls with both event and end timestamps.",
      talkTimeByNumber: "Grouped by the stored phone number and current filters; only answered calls with valid start and end timestamps add talk time." }
  });
});

adminRoutes.get("/accounts", (_req, res) => res.json(listAccounts()));

adminRoutes.post("/accounts", (req, res) => {
  const parsed = z.object({ name: z.string().trim().min(1).max(100) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_account", details: parsed.error.flatten() });
  res.status(201).json(createAccount(parsed.data.name));
});

adminRoutes.post("/accounts/:id/activate", (req, res) => {
  const parsed = z.object({ days: z.number().int().min(1).max(3650).default(30), reason: z.string().trim().min(3).max(500) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_activation", details: parsed.error.flatten() });
  const account = activateAccount(req.params.id, parsed.data.days, parsed.data.reason, (req as AdminRequest).adminUsername ?? "owner");
  if (!account) return res.status(404).json({ error: "account_not_found" });
  res.json(account);
});

adminRoutes.post("/accounts/:id/revoke", (req, res) => {
  const parsed = z.object({ reason: z.string().trim().min(3).max(500) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "reason_required", details: parsed.error.flatten() });
  const account = revokeAccount(req.params.id, parsed.data.reason, (req as AdminRequest).adminUsername ?? "owner");
  if (!account) return res.status(404).json({ error: "account_not_found" });
  res.json(account);
});

adminRoutes.post("/accounts/:id/free-quota", (req, res) => {
  const parsed = z.object({ delta: z.number().int().min(-500).max(5000), reason: z.string().trim().min(3).max(500) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_quota_adjustment", details: parsed.error.flatten() });
  try {
    const account = adjustFreeQuota(req.params.id, parsed.data.delta, parsed.data.reason, (req as AdminRequest).adminUsername ?? "owner");
    if (!account) return res.status(404).json({ error: "account_not_found" });
    res.json(account);
  } catch (error) {
    res.status(409).json({ error: error instanceof Error ? error.message : "quota_adjustment_failed" });
  }
});

adminRoutes.get("/audit", (req, res) => {
  const accountId = typeof req.query.accountId === "string" ? req.query.accountId : undefined;
  res.json(listAdminAudit(accountId));
});

adminRoutes.get("/data-access-audit", (_req, res) => {
  const rows = db.prepare(`SELECT id,admin_username,dataset,filters_json,created_at
    FROM admin_data_access_audit ORDER BY created_at DESC LIMIT 200`).all();
  res.json(rows);
});
