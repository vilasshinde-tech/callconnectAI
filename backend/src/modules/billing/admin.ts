import { randomUUID } from "node:crypto";
import { db } from "../../db.js";

export type AccountRow = {
  id: string;
  name: string;
  created_at: string;
  free_quota: number;
  free_used: number;
  entitlement_state: string;
  entitlement_source: string;
  plan_id: string | null;
  valid_until: string | null;
  device_count: number;
};

export function listAccounts(): AccountRow[] {
  return db.prepare(`
    SELECT u.id,u.name,u.created_at,
      COALESCE(q.free_quota,500) AS free_quota,
      COALESCE(q.used,0) AS free_used,
      COALESCE(e.state,'free') AS entitlement_state,
      COALESCE(e.source,'free') AS entitlement_source,
      e.plan_id,e.valid_until,
      (SELECT COUNT(*) FROM devices d WHERE d.user_id=u.id) AS device_count
    FROM users u
    LEFT JOIN free_quotas q ON q.user_id=u.id
    LEFT JOIN account_entitlements e ON e.user_id=u.id
    ORDER BY u.created_at DESC
  `).all() as AccountRow[];
}

export function createAccount(name: string) {
  const id = randomUUID();
  const create = db.transaction(() => {
    db.prepare("INSERT INTO users(id,name) VALUES(?,?)").run(id, name.trim());
    db.prepare("INSERT INTO free_quotas(user_id,free_quota,used) VALUES(?,500,0)").run(id);
    db.prepare("INSERT INTO account_entitlements(user_id,state,source) VALUES(?,'free','free')").run(id);
  });
  create();
  return listAccounts().find((account) => account.id === id)!;
}

export function activateAccount(userId: string, days: number, reason: string, adminId = "owner") {
  const before = db.prepare("SELECT * FROM account_entitlements WHERE user_id=?").get(userId) as Record<string, unknown> | undefined;
  if (!before) return null;
  const now = Date.now();
  const currentExpiry = typeof before.valid_until === "string" ? Date.parse(before.valid_until) : 0;
  const startsAt = Math.max(now, Number.isFinite(currentExpiry) ? currentExpiry : 0);
  const validUntil = new Date(startsAt + days * 24 * 60 * 60 * 1000).toISOString();
  const after = { state: "active", source: "admin", plan_id: "monthly", valid_until: validUntil };
  const activate = db.transaction(() => {
    db.prepare(`UPDATE account_entitlements SET state=?,source=?,plan_id=?,valid_until=?,updated_at=CURRENT_TIMESTAMP WHERE user_id=?`)
      .run(after.state, after.source, after.plan_id, after.valid_until, userId);
    db.prepare(`INSERT INTO admin_audit(id,admin_id,user_id,action,reason,before_json,after_json) VALUES(?,?,?,?,?,?,?)`)
      .run(randomUUID(), adminId, userId, "activate_subscription", reason, JSON.stringify(before), JSON.stringify(after));
  });
  activate();
  return listAccounts().find((account) => account.id === userId) ?? null;
}

export function revokeAccount(userId: string, reason: string, adminId = "owner") {
  const before = db.prepare("SELECT * FROM account_entitlements WHERE user_id=?").get(userId) as Record<string, unknown> | undefined;
  if (!before) return null;
  const quota = db.prepare("SELECT free_quota,used FROM free_quotas WHERE user_id=?").get(userId) as { free_quota: number; used: number } | undefined;
  const nextState = quota && quota.used < quota.free_quota ? "free" : "revoked";
  const after = { state: nextState, source: "free", plan_id: null, valid_until: null };
  const revoke = db.transaction(() => {
    db.prepare("UPDATE account_entitlements SET state=?,source=?,plan_id=NULL,valid_until=NULL,updated_at=CURRENT_TIMESTAMP WHERE user_id=?")
      .run(nextState, "free", userId);
    db.prepare(`INSERT INTO admin_audit(id,admin_id,user_id,action,reason,before_json,after_json) VALUES(?,?,?,?,?,?,?)`)
      .run(randomUUID(), adminId, userId, "revoke_subscription", reason, JSON.stringify(before), JSON.stringify(after));
  });
  revoke();
  return listAccounts().find((account) => account.id === userId) ?? null;
}

export function adjustFreeQuota(userId: string, delta: number, reason: string, adminId = "owner") {
  const before = db.prepare("SELECT free_quota,used FROM free_quotas WHERE user_id=?").get(userId) as { free_quota: number; used: number } | undefined;
  if (!before) return null;
  const nextQuota = before.free_quota + delta;
  if (nextQuota < before.used || nextQuota > 100_000) throw new RangeError("New free quota must be at least current usage and no more than 100,000");
  const after = { ...before, free_quota: nextQuota };
  const adjust = db.transaction(() => {
    db.prepare("UPDATE free_quotas SET free_quota=?,updated_at=CURRENT_TIMESTAMP WHERE user_id=?").run(nextQuota, userId);
    db.prepare(`INSERT INTO admin_audit(id,admin_id,user_id,action,reason,before_json,after_json) VALUES(?,?,?,?,?,?,?)`)
      .run(randomUUID(), adminId, userId, "adjust_free_quota", reason, JSON.stringify(before), JSON.stringify(after));
  });
  adjust();
  return listAccounts().find((account) => account.id === userId) ?? null;
}

export function listAdminAudit(userId?: string) {
  if (userId) return db.prepare("SELECT * FROM admin_audit WHERE user_id=? ORDER BY created_at DESC LIMIT 500").all(userId);
  return db.prepare("SELECT * FROM admin_audit ORDER BY created_at DESC LIMIT 500").all();
}
