import { Router, type Request, type Response, type NextFunction } from "express";
import { timingSafeEqual } from "node:crypto";
import { z } from "zod";
import { config } from "../../config.js";
import { db } from "../../db.js";
import { activateAccount, adjustFreeQuota, createAccount, listAccounts, listAdminAudit, revokeAccount } from "./admin.js";

export const adminRoutes = Router();

function requireAdmin(req: Request, res: Response, next: NextFunction) {
  if (!config.ADMIN_API_TOKEN) return res.status(503).json({ error: "Admin access is not configured. Set ADMIN_API_TOKEN in backend/.env." });
  const supplied = (req.header("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const a = Buffer.from(supplied);
  const b = Buffer.from(config.ADMIN_API_TOKEN);
  if (a.length !== b.length || !timingSafeEqual(a, b)) return res.status(401).json({ error: "admin_unauthorized" });
  next();
}

adminRoutes.use(requireAdmin);

adminRoutes.get("/summary", (_req, res) => {
  const counts = db.prepare(`
    SELECT COUNT(*) AS accounts,
      SUM(CASE WHEN e.state='active' AND e.valid_until>CURRENT_TIMESTAMP THEN 1 ELSE 0 END) AS active_subscriptions,
      SUM(CASE WHEN COALESCE(q.used,0)>=COALESCE(q.free_quota,500) AND COALESCE(e.state,'free')!='active' THEN 1 ELSE 0 END) AS accounts_at_limit
    FROM users u LEFT JOIN account_entitlements e ON e.user_id=u.id LEFT JOIN free_quotas q ON q.user_id=u.id
  `).get() as { accounts: number; active_subscriptions: number; accounts_at_limit: number };
  res.json(counts);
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
  const account = activateAccount(req.params.id, parsed.data.days, parsed.data.reason);
  if (!account) return res.status(404).json({ error: "account_not_found" });
  res.json(account);
});

adminRoutes.post("/accounts/:id/revoke", (req, res) => {
  const parsed = z.object({ reason: z.string().trim().min(3).max(500) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "reason_required", details: parsed.error.flatten() });
  const account = revokeAccount(req.params.id, parsed.data.reason);
  if (!account) return res.status(404).json({ error: "account_not_found" });
  res.json(account);
});

adminRoutes.post("/accounts/:id/free-quota", (req, res) => {
  const parsed = z.object({ delta: z.number().int().min(-500).max(5000), reason: z.string().trim().min(3).max(500) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_quota_adjustment", details: parsed.error.flatten() });
  try {
    const account = adjustFreeQuota(req.params.id, parsed.data.delta, parsed.data.reason);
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
