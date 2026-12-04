import Database from "better-sqlite3";
import { mkdirSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { config } from "./config.js";

mkdirSync(dirname(resolve(config.DATABASE_PATH)), { recursive: true });
export const db = new Database(config.DATABASE_PATH);
db.pragma("journal_mode = WAL");
db.pragma("foreign_keys = ON");
db.exec(`
CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE IF NOT EXISTS free_quotas (user_id TEXT PRIMARY KEY, free_quota INTEGER NOT NULL DEFAULT 500 CHECK(free_quota >= 0), used INTEGER NOT NULL DEFAULT 0 CHECK(used >= 0), updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE IF NOT EXISTS anonymous_quotas (installation_id TEXT PRIMARY KEY, free_quota INTEGER NOT NULL DEFAULT 500 CHECK(free_quota >= 0), used INTEGER NOT NULL DEFAULT 0 CHECK(used >= 0), linked_user_id TEXT REFERENCES users(id) ON DELETE SET NULL, updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE IF NOT EXISTS account_entitlements (user_id TEXT PRIMARY KEY, state TEXT NOT NULL DEFAULT 'free' CHECK(state IN ('free','active','expired','revoked')), plan_id TEXT, source TEXT NOT NULL DEFAULT 'free' CHECK(source IN ('free','admin','google_play')), valid_until TEXT, updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE IF NOT EXISTS admin_audit (id TEXT PRIMARY KEY, admin_id TEXT NOT NULL, user_id TEXT NOT NULL, action TEXT NOT NULL, reason TEXT NOT NULL, before_json TEXT, after_json TEXT, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(user_id) REFERENCES users(id));
CREATE TABLE IF NOT EXISTS admin_data_access_audit (id TEXT PRIMARY KEY, admin_username TEXT NOT NULL, dataset TEXT NOT NULL, filters_json TEXT NOT NULL, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP);
CREATE INDEX IF NOT EXISTS admin_data_access_audit_created_idx ON admin_data_access_audit(created_at DESC);
CREATE TABLE IF NOT EXISTS auth_sessions (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, token_hash TEXT NOT NULL UNIQUE, expires_at TEXT NOT NULL, revoked_at TEXT, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE IF NOT EXISTS admin_sessions (id TEXT PRIMARY KEY, username TEXT NOT NULL, token_hash TEXT NOT NULL UNIQUE, expires_at TEXT NOT NULL, revoked_at TEXT, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP);
CREATE INDEX IF NOT EXISTS admin_sessions_expiry_idx ON admin_sessions(expires_at);
CREATE TABLE IF NOT EXISTS email_challenges (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, purpose TEXT NOT NULL, code_hash TEXT NOT NULL, expires_at TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE IF NOT EXISTS play_subscriptions (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, product_id TEXT NOT NULL, purchase_token_hash TEXT NOT NULL UNIQUE, state TEXT NOT NULL, expiry_at TEXT, latest_order_id TEXT, acknowledged INTEGER NOT NULL DEFAULT 0, last_verified_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE IF NOT EXISTS anonymous_play_subscriptions (id TEXT PRIMARY KEY, installation_id TEXT NOT NULL, linked_user_id TEXT REFERENCES users(id) ON DELETE SET NULL, product_id TEXT NOT NULL, purchase_token_hash TEXT NOT NULL, state TEXT NOT NULL, expiry_at TEXT, latest_order_id TEXT, acknowledged INTEGER NOT NULL DEFAULT 0, last_verified_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(installation_id) REFERENCES anonymous_quotas(installation_id) ON DELETE CASCADE, UNIQUE(installation_id,purchase_token_hash));
CREATE INDEX IF NOT EXISTS anonymous_play_token_idx ON anonymous_play_subscriptions(purchase_token_hash);
CREATE TABLE IF NOT EXISTS whatsapp_send_authorizations (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, device_id TEXT NOT NULL, anonymous_quota_id TEXT, call_id TEXT NOT NULL, channel TEXT NOT NULL DEFAULT 'whatsapp', recipient_hash TEXT, quota_source TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'authorized', idempotency_key TEXT NOT NULL, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, finished_at TEXT, UNIQUE(user_id,call_id,channel), UNIQUE(user_id,idempotency_key), FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE, FOREIGN KEY(device_id) REFERENCES devices(id));
CREATE TABLE IF NOT EXISTS anonymous_send_authorizations (id TEXT PRIMARY KEY, installation_id TEXT NOT NULL, call_id TEXT NOT NULL, recipient_hash TEXT NOT NULL, automatic INTEGER NOT NULL DEFAULT 1, quota_source TEXT NOT NULL DEFAULT 'free', status TEXT NOT NULL DEFAULT 'authorized', idempotency_key TEXT NOT NULL, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, finished_at TEXT, UNIQUE(installation_id,call_id), UNIQUE(installation_id,idempotency_key), FOREIGN KEY(installation_id) REFERENCES anonymous_quotas(installation_id) ON DELETE CASCADE);
CREATE INDEX IF NOT EXISTS anonymous_send_recipient_idx ON anonymous_send_authorizations(installation_id,recipient_hash,status);
CREATE TABLE IF NOT EXISTS play_rtdn_messages (message_id TEXT PRIMARY KEY, received_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, processed_at TEXT);
CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, platform TEXT NOT NULL, last_seen_at TEXT, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, user_id TEXT REFERENCES users(id) ON DELETE CASCADE, anonymous_quota_id TEXT);
CREATE TABLE IF NOT EXISTS contacts (id TEXT PRIMARY KEY, phone TEXT NOT NULL UNIQUE, display_name TEXT, excluded INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS calls (id TEXT PRIMARY KEY, device_id TEXT, caller_number TEXT, status TEXT NOT NULL, occurred_at TEXT NOT NULL, ended_at TEXT, processing_status TEXT NOT NULL DEFAULT 'pending', created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(device_id) REFERENCES devices(id));
CREATE INDEX IF NOT EXISTS calls_occurred_at_idx ON calls(occurred_at DESC);
CREATE INDEX IF NOT EXISTS calls_number_idx ON calls(caller_number);
CREATE TABLE IF NOT EXISTS messages (id TEXT PRIMARY KEY, call_id TEXT NOT NULL UNIQUE, recipient TEXT, body TEXT NOT NULL, provider TEXT NOT NULL, status TEXT NOT NULL, provider_message_id TEXT, error TEXT, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(call_id) REFERENCES calls(id));
CREATE TABLE IF NOT EXISTS message_templates (id TEXT PRIMARY KEY, name TEXT NOT NULL, call_status TEXT NOT NULL, body TEXT NOT NULL, provider_template_name TEXT, enabled INTEGER NOT NULL DEFAULT 1);
CREATE TABLE IF NOT EXISTS consent_records (id TEXT PRIMARY KEY, phone TEXT NOT NULL, consented INTEGER NOT NULL, source TEXT NOT NULL, recorded_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP, UNIQUE(phone));
CREATE TABLE IF NOT EXISTS app_settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS sync_logs (id TEXT PRIMARY KEY, device_id TEXT, direction TEXT NOT NULL, status TEXT NOT NULL, details TEXT, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP);
INSERT OR IGNORE INTO users (id,name) VALUES ('local-user','Local user');
INSERT OR IGNORE INTO free_quotas(user_id,free_quota,used) SELECT id,500,0 FROM users;
INSERT OR IGNORE INTO account_entitlements(user_id,state,source) SELECT id,'free','free' FROM users;
INSERT OR IGNORE INTO devices (id,name,platform) VALUES ('android-primary','Android phone','android');
INSERT OR IGNORE INTO message_templates (id,name,call_status,body,provider_template_name) VALUES
('missed','Missed call','missed','Hello! I noticed your call. I may not be available right now. I will contact you soon. Thank you.','callconnect_missed'),
('answered','Answered call','answered','Hello! Thank you for calling. I will follow up soon.','callconnect_answered');
INSERT OR IGNORE INTO app_settings (key,value) VALUES
('messaging_enabled','false'),('answered_enabled','false'),('provider','personal'),('daily_limit','20'),('cooldown_hours','24');
`);
const userColumns = db.pragma("table_info(users)") as Array<{ name: string }>;
if (!userColumns.some((column) => column.name === "email")) db.exec("ALTER TABLE users ADD COLUMN email TEXT");
if (!userColumns.some((column) => column.name === "password_hash")) db.exec("ALTER TABLE users ADD COLUMN password_hash TEXT");
if (!userColumns.some((column) => column.name === "email_verified_at")) db.exec("ALTER TABLE users ADD COLUMN email_verified_at TEXT");
db.exec("CREATE UNIQUE INDEX IF NOT EXISTS users_email_unique_idx ON users(email) WHERE email IS NOT NULL");
const deviceColumns = db.pragma("table_info(devices)") as Array<{ name: string }>;
if (!deviceColumns.some((column) => column.name === "user_id")) {
  db.exec("ALTER TABLE devices ADD COLUMN user_id TEXT REFERENCES users(id) ON DELETE CASCADE");
}
if (!deviceColumns.some((column) => column.name === "anonymous_quota_id")) db.exec("ALTER TABLE devices ADD COLUMN anonymous_quota_id TEXT");
const authorizationColumns = db.pragma("table_info(whatsapp_send_authorizations)") as Array<{ name: string }>;
if (!authorizationColumns.some((column) => column.name === "anonymous_quota_id")) db.exec("ALTER TABLE whatsapp_send_authorizations ADD COLUMN anonymous_quota_id TEXT");
const anonymousQuotaColumns = db.pragma("table_info(anonymous_quotas)") as Array<{ name: string }>;
if (!anonymousQuotaColumns.some((column) => column.name === "linked_user_id")) db.exec("ALTER TABLE anonymous_quotas ADD COLUMN linked_user_id TEXT REFERENCES users(id) ON DELETE SET NULL");
db.prepare("UPDATE devices SET user_id='local-user' WHERE id='android-primary' AND user_id IS NULL").run();
