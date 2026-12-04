import { Router, type Request, type Response, type NextFunction } from "express";
import { createHash, randomBytes, randomInt, scrypt as scryptCallback, timingSafeEqual } from "node:crypto";
import { promisify } from "node:util";
import { z } from "zod";
import { config } from "../../config.js";
import { db } from "../../db.js";
import { rateLimit } from "express-rate-limit";

const scrypt = promisify(scryptCallback);
export const authRoutes = Router();
const registerLimit = rateLimit({ windowMs: 60 * 60_000, limit: 5, standardHeaders: true, legacyHeaders: false });
const loginLimit = rateLimit({ windowMs: 15 * 60_000, limit: 10, standardHeaders: true, legacyHeaders: false });
const verifyLimit = rateLimit({ windowMs: 15 * 60_000, limit: 10, standardHeaders: true, legacyHeaders: false });
const resendLimit = rateLimit({ windowMs: 60 * 60_000, limit: 3, standardHeaders: true, legacyHeaders: false });
export type AccountRequest = Request & { accountId?: string };

const normalizeEmail = (value: string) => value.trim().toLowerCase();
const digest = (value: string) => createHash("sha256").update(value).digest("hex");
const passwordDigest = async (password: string, salt: string) =>
  (await scrypt(password, salt, 64)) as Buffer;

async function sendVerificationCode(email: string, code: string) {
  if (!config.RESEND_API_KEY || !config.EMAIL_FROM) {
    if (config.NODE_ENV !== "production") return;
    throw new Error("email_delivery_not_configured");
  }
  const response = await fetch("https://api.resend.com/emails", {
    method: "POST",
    headers: { Authorization: `Bearer ${config.RESEND_API_KEY}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      from: config.EMAIL_FROM,
      to: [email],
      subject: "Verify your CallConnect AI account",
      text: `Your CallConnect AI verification code is ${code}. It expires in 10 minutes. If you did not request it, ignore this email.`
    })
  });
  if (!response.ok) throw new Error(`email_delivery_failed_${response.status}`);
}

async function issueChallenge(userId: string, email: string) {
  const code = String(randomInt(0, 1_000_000)).padStart(6, "0");
  const id = randomBytes(16).toString("hex");
  const expiresAt = new Date(Date.now() + 10 * 60_000).toISOString();
  db.prepare("DELETE FROM email_challenges WHERE user_id=? AND purpose='verify_email'").run(userId);
  db.prepare("INSERT INTO email_challenges(id,user_id,purpose,code_hash,expires_at) VALUES(?,?,'verify_email',?,?)")
    .run(id, userId, digest(`${id}:${code}`), expiresAt);
  try {
    await sendVerificationCode(email, code);
  } catch (error) {
    db.prepare("DELETE FROM email_challenges WHERE id=?").run(id);
    throw error;
  }
  return config.NODE_ENV === "production" ? undefined : code;
}

function createSession(userId: string) {
  const token = randomBytes(32).toString("base64url");
  const expiresAt = new Date(Date.now() + 30 * 24 * 60 * 60_000).toISOString();
  db.prepare("INSERT INTO auth_sessions(id,user_id,token_hash,expires_at) VALUES(?,?,?,?)")
    .run(randomBytes(16).toString("hex"), userId, digest(token), expiresAt);
  const user = db.prepare("SELECT id,name,email FROM users WHERE id=?").get(userId);
  return { accessToken: token, expiresAt, user };
}

authRoutes.post("/register", registerLimit, async (req, res) => {
  const parsed = z.object({
    name: z.string().trim().min(1).max(100),
    email: z.string().trim().email().max(254),
    password: z.string().min(10).max(128)
  }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_registration", details: parsed.error.flatten() });
  const email = normalizeEmail(parsed.data.email);
  if (db.prepare("SELECT id FROM users WHERE email=?").get(email)) return res.status(409).json({ error: "email_already_registered" });
  const userId = randomBytes(16).toString("hex");
  const salt = randomBytes(16).toString("hex");
  const hash = await passwordDigest(parsed.data.password, salt);
  const create = db.transaction(() => {
    db.prepare("INSERT INTO users(id,name,email,password_hash) VALUES(?,?,?,?)").run(userId, parsed.data.name.trim(), email, `${salt}:${hash.toString("hex")}`);
    db.prepare("INSERT INTO free_quotas(user_id,free_quota,used) VALUES(?,500,0)").run(userId);
    db.prepare("INSERT INTO account_entitlements(user_id,state,source) VALUES(?,'free','free')").run(userId);
  });
  try {
    create();
    const developmentCode = await issueChallenge(userId, email);
    res.status(201).json({ ok: true, verificationRequired: true, ...(developmentCode ? { developmentCode } : {}) });
  } catch (error) {
    db.prepare("DELETE FROM users WHERE id=?").run(userId);
    const message = String(error);
    if (message.includes("email_delivery_not_configured")) return res.status(503).json({ error: "email_verification_unavailable" });
    console.error(JSON.stringify({ event: "verification_email_failed", error: message }));
    res.status(502).json({ error: "verification_email_failed" });
  }
});

authRoutes.post("/verify-email", verifyLimit, (req, res) => {
  const parsed = z.object({ email: z.string().email().max(254), code: z.string().regex(/^\d{6}$/) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_verification_code" });
  const email = normalizeEmail(parsed.data.email);
  const user = db.prepare("SELECT id,email_verified_at FROM users WHERE email=?").get(email) as { id: string; email_verified_at: string | null } | undefined;
  if (!user) return res.status(400).json({ error: "invalid_verification_code" });
  if (user.email_verified_at) return res.status(409).json({ error: "email_already_verified" });
  const challenge = db.prepare("SELECT id,code_hash,expires_at,attempts FROM email_challenges WHERE user_id=? AND purpose='verify_email' ORDER BY created_at DESC LIMIT 1").get(user.id) as { id: string; code_hash: string; expires_at: string; attempts: number } | undefined;
  if (!challenge || Date.parse(challenge.expires_at) <= Date.now() || challenge.attempts >= 5) return res.status(400).json({ error: "verification_expired_request_new_code" });
  db.prepare("UPDATE email_challenges SET attempts=attempts+1 WHERE id=?").run(challenge.id);
  const expected = Buffer.from(challenge.code_hash, "hex");
  const supplied = Buffer.from(digest(`${challenge.id}:${parsed.data.code}`), "hex");
  if (expected.length !== supplied.length || !timingSafeEqual(expected, supplied)) return res.status(400).json({ error: "invalid_verification_code" });
  db.prepare("UPDATE users SET email_verified_at=CURRENT_TIMESTAMP WHERE id=?").run(user.id);
  db.prepare("DELETE FROM email_challenges WHERE user_id=? AND purpose='verify_email'").run(user.id);
  res.json(createSession(user.id));
});

authRoutes.post("/resend-verification", resendLimit, async (req, res) => {
  const parsed = z.object({ email: z.string().email().max(254) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_email" });
  const user = db.prepare("SELECT id,email,email_verified_at FROM users WHERE email=?").get(normalizeEmail(parsed.data.email)) as { id: string; email: string; email_verified_at: string | null } | undefined;
  if (!user || user.email_verified_at) return res.json({ ok: true });
  try {
    const developmentCode = await issueChallenge(user.id, user.email);
    res.json({ ok: true, ...(developmentCode ? { developmentCode } : {}) });
  } catch {
    res.status(503).json({ error: "verification_email_unavailable" });
  }
});

authRoutes.post("/login", loginLimit, async (req, res) => {
  const parsed = z.object({ email: z.string().email().max(254), password: z.string().min(1).max(128) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "invalid_credentials" });
  const user = db.prepare("SELECT id,password_hash,email_verified_at FROM users WHERE email=?").get(normalizeEmail(parsed.data.email)) as { id: string; password_hash: string | null; email_verified_at: string | null } | undefined;
  if (!user?.password_hash) return res.status(401).json({ error: "invalid_credentials" });
  const [salt, storedHex] = user.password_hash.split(":");
  const supplied = await passwordDigest(parsed.data.password, salt);
  const stored = Buffer.from(storedHex, "hex");
  if (supplied.length !== stored.length || !timingSafeEqual(supplied, stored)) return res.status(401).json({ error: "invalid_credentials" });
  if (!user.email_verified_at) return res.status(403).json({ error: "email_verification_required" });
  res.json(createSession(user.id));
});

authRoutes.get("/me", requireAccount, (req, res) => {
  const user = db.prepare("SELECT id,name,email FROM users WHERE id=?").get((req as AccountRequest).accountId);
  const quota = db.prepare("SELECT free_quota,used FROM free_quotas WHERE user_id=?").get((req as AccountRequest).accountId);
  const entitlement = db.prepare("SELECT state,source,plan_id,valid_until FROM account_entitlements WHERE user_id=?").get((req as AccountRequest).accountId);
  res.json({ user, quota, entitlement });
});

authRoutes.post("/logout", requireAccount, (req, res) => {
  const token = (req.header("authorization") ?? "").replace(/^Bearer\s+/i, "");
  db.prepare("UPDATE auth_sessions SET revoked_at=CURRENT_TIMESTAMP WHERE token_hash=?").run(digest(token));
  res.json({ ok: true });
});

authRoutes.delete("/me", requireAccount, async (req, res) => {
  const parsed = z.object({ password: z.string().min(1).max(128) }).safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "password_required_to_delete_account" });
  const userId = (req as AccountRequest).accountId!;
  const user = db.prepare("SELECT password_hash FROM users WHERE id=?").get(userId) as { password_hash: string | null } | undefined;
  if (!user?.password_hash) return res.status(401).json({ error: "invalid_credentials" });
  const [salt, storedHex] = user.password_hash.split(":");
  const supplied = await passwordDigest(parsed.data.password, salt);
  const stored = Buffer.from(storedHex, "hex");
  if (supplied.length !== stored.length || !timingSafeEqual(supplied, stored)) return res.status(401).json({ error: "invalid_credentials" });
  db.transaction(() => {
    const devices = db.prepare("SELECT id FROM devices WHERE user_id=?").all(userId) as Array<{ id: string }>;
    for (const device of devices) {
      db.prepare("DELETE FROM whatsapp_send_authorizations WHERE device_id=?").run(device.id);
      db.prepare("DELETE FROM messages WHERE call_id IN (SELECT id FROM calls WHERE device_id=?)").run(device.id);
      db.prepare("DELETE FROM calls WHERE device_id=?").run(device.id);
      db.prepare("DELETE FROM devices WHERE id=?").run(device.id);
    }
    db.prepare("DELETE FROM admin_audit WHERE user_id=?").run(userId);
    db.prepare("DELETE FROM users WHERE id=?").run(userId);
  })();
  res.json({ ok: true });
});

export function requireAccount(req: Request, res: Response, next: NextFunction) {
  const token = (req.header("authorization") ?? "").replace(/^Bearer\s+/i, "");
  if (token.length < 32) return res.status(401).json({ error: "account_auth_required" });
  const row = db.prepare("SELECT user_id,expires_at FROM auth_sessions WHERE token_hash=? AND revoked_at IS NULL")
    .get(digest(token)) as { user_id: string; expires_at: string } | undefined;
  if (!row || Date.parse(row.expires_at) <= Date.now()) return res.status(401).json({ error: "account_session_expired" });
  (req as AccountRequest).accountId = row.user_id;
  next();
}
