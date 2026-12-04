import { randomUUID } from "node:crypto";
import { Router } from "express";
import { z } from "zod";
import { db } from "../../db.js";
import { requireAccount, type AccountRequest } from "../auth/routes.js";

export const dashboardRoutes = Router();
dashboardRoutes.use(requireAccount);

const dateFilter = z.object({
  from: z.string().date().optional(),
  to: z.string().date().optional()
}).refine((value) => !value.from || !value.to || value.from <= value.to, {
  message: "from must be on or before to"
});

function readDateFilter(query: unknown) {
  const parsed = dateFilter.safeParse(query);
  return parsed.success ? parsed.data : null;
}

dashboardRoutes.post("/sync", (req, res) => {
  const parsed = z.object({
    deviceId: z.string().uuid(),
    calls: z.array(z.object({
      id: z.string().min(1).max(200),
      callerNumber: z.string().max(100).nullable().optional(),
      status: z.enum(["incoming", "answered", "missed", "rejected", "unknown"]),
      occurredAt: z.string().datetime({ offset: true }),
      endedAt: z.string().datetime({ offset: true }).nullable().optional()
    })).max(500)
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_call_sync", details: parsed.error.flatten() });

  const userId = (req as AccountRequest).accountId!;
  const device = db.prepare("SELECT id FROM devices WHERE id=? AND user_id=? AND platform='android'")
    .get(parsed.data.deviceId, userId);
  if (!device) return res.status(403).json({ error: "device_not_registered_to_account" });

  const saveCall = db.prepare(`INSERT INTO calls(id,device_id,caller_number,status,occurred_at,ended_at,processing_status)
    VALUES(@id,@deviceId,@callerNumber,@status,@occurredAt,@endedAt,'pending')
    ON CONFLICT(id) DO UPDATE SET status=excluded.status,ended_at=excluded.ended_at
    WHERE calls.device_id=excluded.device_id`);
  const sync = db.transaction((items: typeof parsed.data.calls) => {
    let accepted = 0;
    for (const item of items) {
      saveCall.run({ ...item, deviceId: parsed.data.deviceId, callerNumber: item.callerNumber ?? null,
        endedAt: item.endedAt ?? null });
      const saved = db.prepare("SELECT 1 FROM calls WHERE id=? AND device_id=?").get(item.id, parsed.data.deviceId);
      if (!saved) throw new Error("call_event_conflict");
      accepted++;
    }
    db.prepare("UPDATE devices SET last_seen_at=CURRENT_TIMESTAMP WHERE id=? AND user_id=?")
      .run(parsed.data.deviceId, userId);
    db.prepare("INSERT INTO sync_logs(id,device_id,direction,status,details) VALUES(?,?,?,'ok',?)")
      .run(randomUUID(), parsed.data.deviceId, "android_to_backend", JSON.stringify({ accepted }));
    return accepted;
  });
  try {
    res.json({ accepted: sync.immediate(parsed.data.calls) });
  } catch (error) {
    if (error instanceof Error && error.message === "call_event_conflict") return res.status(409).json({ error: "call_event_id_conflict" });
    throw error;
  }
});

dashboardRoutes.get("/overview", (req, res) => {
  const filter = readDateFilter(req.query);
  if (!filter) return res.status(400).json({ error: "invalid_date_range" });

  const userId = (req as AccountRequest).accountId!;
  const calls = db.prepare(`
    SELECT COUNT(*) AS total_calls,
      SUM(CASE WHEN c.status='incoming' THEN 1 ELSE 0 END) AS incoming_calls,
      SUM(CASE WHEN c.status='outgoing' THEN 1 ELSE 0 END) AS outgoing_calls,
      SUM(CASE WHEN c.status='answered' THEN 1 ELSE 0 END) AS answered_calls,
      SUM(CASE WHEN c.status='missed' THEN 1 ELSE 0 END) AS missed_calls,
      SUM(CASE WHEN c.status='rejected' THEN 1 ELSE 0 END) AS rejected_calls,
      SUM(CASE WHEN c.status NOT IN ('incoming','outgoing','answered','missed','rejected') THEN 1 ELSE 0 END) AS other_calls,
      COALESCE(SUM(CASE WHEN c.status='answered' AND c.ended_at IS NOT NULL AND c.ended_at>=c.occurred_at
        THEN MAX(0,CAST((julianday(c.ended_at)-julianday(c.occurred_at))*86400 AS INTEGER)) ELSE 0 END),0) AS talk_seconds,
      COUNT(DISTINCT c.caller_number) AS unique_callers
    FROM calls c JOIN devices d ON d.id=c.device_id
    WHERE d.user_id=? AND (? IS NULL OR date(c.occurred_at)>=date(?)) AND (? IS NULL OR date(c.occurred_at)<=date(?))
  `).get(userId, filter.from ?? null, filter.from ?? null, filter.to ?? null, filter.to ?? null) as Record<string, number>;
  const messages = db.prepare(`
    SELECT COUNT(*) AS attempted,
      SUM(CASE WHEN m.status IN ('sent','delivered','read','confirmed') THEN 1 ELSE 0 END) AS sent,
      SUM(CASE WHEN m.status IN ('delivered','read') THEN 1 ELSE 0 END) AS delivered,
      SUM(CASE WHEN m.status='failed' THEN 1 ELSE 0 END) AS failed,
      SUM(CASE WHEN m.status IN ('queued','pending','handoff','authorized','uncertain') THEN 1 ELSE 0 END) AS pending
    FROM messages m JOIN calls c ON c.id=m.call_id JOIN devices d ON d.id=c.device_id
    WHERE d.user_id=? AND (? IS NULL OR date(m.created_at)>=date(?)) AND (? IS NULL OR date(m.created_at)<=date(?))
  `).get(userId, filter.from ?? null, filter.from ?? null, filter.to ?? null, filter.to ?? null) as Record<string, number>;
  const devices = db.prepare(`SELECT COUNT(*) AS connected_devices, MAX(last_seen_at) AS last_sync_at
    FROM devices WHERE user_id=?`).get(userId) as { connected_devices: number; last_sync_at: string | null };
  const entitlement = db.prepare(`SELECT e.state,e.plan_id,e.valid_until,q.free_quota,q.used
    FROM account_entitlements e LEFT JOIN free_quotas q ON q.user_id=e.user_id WHERE e.user_id=?`)
    .get(userId) as { state: string; plan_id: string | null; valid_until: string | null; free_quota: number | null; used: number | null } | undefined;

  const talkSeconds = Number(calls.talk_seconds ?? 0);
  const answered = Number(calls.answered_calls ?? 0);
  const attempted = Number(messages.attempted ?? 0);
  res.json({
    range: filter,
    calls: { ...calls, total_calls: Number(calls.total_calls ?? 0), talk_seconds: talkSeconds,
      average_talk_seconds: answered ? Math.round(talkSeconds / answered) : 0 },
    messages: { ...messages, attempted, success_rate: attempted ? Math.round(Number(messages.sent ?? 0) * 1000 / attempted) / 10 : 0 },
    devices,
    subscription: entitlement ? { ...entitlement, free_remaining: Math.max(0, (entitlement.free_quota ?? 500) - (entitlement.used ?? 0)) } : null
  });
});

dashboardRoutes.get("/calls", (req, res) => {
  const filter = readDateFilter(req.query);
  if (!filter) return res.status(400).json({ error: "invalid_date_range" });
  const parsed = z.object({
    type: z.enum(["incoming", "outgoing", "answered", "missed", "rejected"]).optional(),
    search: z.string().trim().max(100).optional(),
    page: z.coerce.number().int().min(1).default(1),
    pageSize: z.coerce.number().int().min(1).max(100).default(25)
  }).safeParse(req.query);
  if (!parsed.success) return res.status(400).json({ error: "invalid_call_filters", details: parsed.error.flatten() });

  const userId = (req as AccountRequest).accountId!;
  const { type, search, page, pageSize } = parsed.data;
  const pattern = search ? `%${search.replace(/[\\%_]/g, "\\$&")}%` : null;
  const where = `d.user_id=? AND (? IS NULL OR date(c.occurred_at)>=date(?)) AND (? IS NULL OR date(c.occurred_at)<=date(?))
    AND (? IS NULL OR c.status=?) AND (? IS NULL OR c.caller_number LIKE ? ESCAPE '\\')`;
  const args = [userId, filter.from ?? null, filter.from ?? null, filter.to ?? null, filter.to ?? null,
    type ?? null, type ?? null, pattern, pattern];
  const total = (db.prepare(`SELECT COUNT(*) AS total FROM calls c JOIN devices d ON d.id=c.device_id WHERE ${where}`)
    .get(...args) as { total: number }).total;
  const rows = db.prepare(`SELECT c.id,c.device_id,c.caller_number,c.status,c.occurred_at,c.ended_at,c.processing_status,
      m.status AS message_status,m.error AS message_error
    FROM calls c JOIN devices d ON d.id=c.device_id LEFT JOIN messages m ON m.call_id=c.id
    WHERE ${where} ORDER BY c.occurred_at DESC LIMIT ? OFFSET ?`)
    .all(...args, pageSize, (page - 1) * pageSize);
  res.json({ page, pageSize, total, calls: rows });
});
