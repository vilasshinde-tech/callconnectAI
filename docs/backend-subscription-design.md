# CallConnect AI backend and subscription design

Status: Android account/quota/Play Billing client and Express account/quota/Play verification scaffolding are implemented. Production hosting, PostgreSQL, real Play Console product/service-account setup, RTDN push configuration, and verified email sender are still pending.

## Product rules assumed for v1

- A person signs in to a CallConnect account and may attach more than one Android phone.
- The account gets **500 lifetime WhatsApp send credits** across all its phones. They do not refill monthly and reinstalling the app must not reset them.
- After those credits are used, the app offers a recurring **₹279/month** subscription through its in-app purchase screen. The price must come from the Play product details configured in Play Console, so the displayed amount follows the actual store catalog.
- Once Play confirms payment and the backend verifies the purchase, the backend activates the account automatically. The user must not wait for an administrator to approve a normal purchase.
- Admin activation is reserved for internal testing and audited customer-support corrections. It is not the ordinary payment workflow.
- SMS is a separate, SIM-based channel and does not consume this WhatsApp quota.
- If a customer buys through the Play Store, Google Play collects payment in its billing flow inside CallConnect AI. Play handles recurring renewal/cancellation; the backend mirrors the verified entitlement state. During internal testing, an administrator may use an audited temporary grant.
- Since personal WhatsApp is driven by Android UI automation and has no supported server delivery callback, a quota unit is consumed when the backend authorizes a send attempt. The server cannot prove that WhatsApp actually delivered it. The app must say this plainly before sending.

If the intended free allowance is 500 per month, or if SMS should share the allowance, those are product-rule changes; the data model below supports both without making the quota device-local.

## Current repository state

The Android app has a local call database plus an account screen with email registration/verification, login, Google Play subscription/restore UI, encrypted bearer-session storage, device registration, and a server authorization check before its manual and automatic WhatsApp launch paths. The backend is a single Express/TypeScript process using SQLite and has email/password auth, quota/entitlement APIs, Play purchase verification, Pub/Sub OIDC RTDN refresh, and admin support controls. Its SQLite pilot schema and older operator APIs remain unsuitable for a public multi-instance service.

Before public multi-user use, these remaining behaviors must change:

- The default shared token is embedded as a development default and cannot identify a person or safely protect a public Android client. A token shipped in an APK can be extracted.
- Legacy calls, devices, contacts, messages, settings and call-sync routes still use a shared service token rather than user-scoped account authorization. Data routes have been closed with authentication, but must be redesigned per tenant before product use.
- Device IDs and sync data are not scoped to an authenticated account. Settings, templates, quotas, and consent records are global.
- The Cloud API sender runs on call sync and uses global configuration. If the target product is personal WhatsApp UI automation, keep this sender off by default and do not let a backend cloud-send run beside the phone UI sender.
- SQLite is fine for local development; use PostgreSQL and a shared rate-limit store for a public service with multiple app instances and transactional quota claims.

The current customer auth uses password + email OTP (Resend) rather than Firebase. Rate limits are process-local. Add account deletion/password recovery, privacy/retention controls, and a supported persistent backend before public launch.

## Target architecture

```mermaid
flowchart LR
  A[Android app] -->|Sign in / short-lived token| I[Identity provider]
  A -->|HTTPS: sync, entitlement, authorize send| B[CallConnect API]
  B --> P[(PostgreSQL)]
  O[Admin portal] -->|Admin API + MFA| B
  G[Google Play Billing] -->|Purchase token| B
  G -->|RTDN via Pub/Sub| B
  B -->|verify purchase token| G
  A -->|authorized attempt only| W[WhatsApp app on phone]
```

The backend owns identity, device ownership, free quota, paid entitlements, and the admin audit trail. The Android app continues to detect calls and hand messages to WhatsApp on that phone. In the personal-WhatsApp mode, message text should not be uploaded just to enforce quota; send authorization needs call ID, a recipient fingerprint, channel/type, and idempotency key. Store the real caller number only if the user explicitly enables call-history sync and receives a clear privacy explanation.

## Identity and authorization

- Use Firebase Authentication (phone OTP or Google sign-in) for the first implementation. Verify Firebase ID tokens on the API; do not create an authentication secret and bake it into the APK.
- The backend maps the verified identity subject to one `users` row. Every call, device, entitlement, message attempt, and settings query must carry that owner scope.
- Register each app installation with a random installation ID. The backend issues a revocable device record after sign-in. Enforce a configurable device limit and allow users to revoke a lost phone.
- Use short-lived access tokens from the identity provider. Do not persist a long-lived shared API bearer in Android resources or `BuildConfig`.
- Put admin endpoints behind a separate admin role, MFA, rate limits, and append-only audit events. Do not ship admin credentials in Android or Electron/desktop bundles.
- Require HTTPS, validate every request body, rate-limit OTP and send-authorization routes, and use request IDs. Never log raw access tokens, purchase tokens, full message bodies, or unnecessary caller numbers.

## Quota and subscription behavior

`POST /v1/send-authorizations` is the enforcement point immediately before the Android app starts an automatic or app-initiated WhatsApp send. In one PostgreSQL transaction it:

1. Verifies the account and that the registered device belongs to it.
2. Checks the account subscription/manual grant state and current usage.
3. Uses a caller supplied idempotency key plus `(account_id, call_id, channel)` unique key so WorkManager retries and duplicate calls cannot spend twice.
4. If an active subscription exists, writes a send-attempt ledger row against the subscription. Otherwise atomically claims one of the account's 500 free WhatsApp attempts.
5. Returns a one-time authorization ID and remaining free count. No authorization means the app must not open WhatsApp's send flow.

Because the backend cannot verify delivery by personal WhatsApp, authorization consumes a quota attempt even if the app is later killed, WhatsApp rejects the chat, or the user loses connectivity. A retry with the same idempotency key returns the original result without charging twice. Support can issue an audited quota adjustment for a clearly documented platform failure; automatic client-reported refunds would be easy to forge.

When a user's free count reaches zero, the API returns `402` with `code: "subscription_required"`, `freeRemaining: 0`, and available plan IDs. The Android UI shows the subscription screen and keeps the call record. SMS behavior remains controlled by the existing SMS setting and Android permission.

Entitlement states: `free`, `pending_purchase`, `active`, `grace_period`, `on_hold`, `expired`, `revoked`. Grant access only for an active subscription or a valid, unexpired admin grant. A Play purchase in pending state must not unlock access.

## Subscription and admin flows

### Normal customer flow: in-app subscription

1. User creates/signs into a CallConnect account. The account owns the 500 free credits across its linked devices.
2. The app shows remaining credits. At zero, a clear paywall shows the monthly plan and launches Google Play Billing.
3. Google Play completes or reports the purchase as pending. Pending purchases do not unlock sending.
4. For a completed purchase, Android sends the purchase token and product ID to the backend. The backend verifies the token with Google Play Developer API and automatically activates the account only after a verified `PURCHASED` state.
5. The backend records subscription expiry and acknowledges the purchase. The app refreshes `/v1/entitlement` and shows active status. Google Play renewals, grace period, cancellation, expiry, refunds, and revocations update the backend through RTDN.
6. The admin dashboard is for viewing accounts/usage and support actions. A support grant is an explicit audited override, not a step each paying customer waits for.

Google's current guidance recommends sending purchase tokens to a secure backend for verification, granting no access while a purchase is pending, and handling purchase lifecycle changes with RTDN. See [Billing integration](https://developer.android.com/google/play/billing/integrate), [backend integration](https://developer.android.com/google/play/billing/backend), and [subscription lifecycle](https://developer.android.com/google/play/billing/lifecycle/subscriptions).

The current app has no Play Billing integration, Play developer API credentials, Pub/Sub topic, or Firebase identity project in this workspace. The desktop admin screen exists, but account sign-in and automatic purchase activation are not wired yet. Implementation can proceed with the Android and backend scaffolding; real purchase verification requires Play Console product setup and credentials.

For a Play-distributed app in India, an alternative billing route is possible only through Google's applicable program requirements and enrollment; do not assume a simple external payment button is automatically compliant. See Google's [India billing requirements](https://support.google.com/googleplay/android-developer/answer/13306652?hl=en) and [user choice billing guidance](https://support.google.com/googleplay/android-developer/answer/13821247?hl=en-en).

## Proposed data model

| Table | Important fields and constraints |
|---|---|
| `users` | `id`, `identity_subject UNIQUE`, `created_at`, `status` |
| `devices` | `id`, `user_id`, `installation_id`, `name`, `platform`, `revoked_at`, `last_seen_at`; unique `(user_id, installation_id)` |
| `entitlements` | `user_id`, `state`, `source` (`free`, `play`, `admin`), `plan_id`, `valid_until`, `updated_at` |
| `subscriptions` | `id`, `user_id`, `store`, `product_id`, `purchase_token_hash UNIQUE`, `state`, `expiry_at`, `linked_token_hash`, `last_verified_at` |
| `quota_accounts` | `user_id PRIMARY KEY`, `free_granted` (default 500), `free_used`, `updated_at`; all mutations occur transactionally |
| `send_attempts` | `id`, `user_id`, `device_id`, `call_id`, `channel`, `recipient_hash`, `quota_source`, `status`, `idempotency_key`; unique `(user_id, call_id, channel)` and `(user_id, idempotency_key)` |
| `admin_audit` | `id`, `admin_id`, `user_id`, `action`, `reason`, `before_json`, `after_json`, `created_at` |
| `play_notifications` | `message_id UNIQUE`, `payload`, `received_at`, `processed_at` for RTDN idempotency and diagnostics |
| `call_events` | optional, user-scoped and retention-limited call metadata; not required for quota accounting if only send authorization IDs are retained |

Use integer minor units for any stored price; do not make the app send price or subscription expiry as authority. Store a hash of Play purchase tokens for indexed lookups and encrypt raw tokens only if they need to be retained for Google verification/recovery.

## Initial API contract

All routes use versioned JSON, HTTPS, per-user ownership, stable error codes, and `requestId` in responses.

| Route | Purpose |
|---|---|
| `POST /v1/devices/register` | Register/recover this installation under authenticated account |
| `GET /v1/entitlement` | Return state, plan, expiry, free used/granted/remaining, and device limit |
| `POST /v1/send-authorizations` | Atomically authorize one WhatsApp send attempt; requires `Idempotency-Key` |
| `POST /v1/send-authorizations/{id}/result` | Store client outcome for support diagnostics only; does not prove delivery or automatically refund quota |
| `POST /v1/billing/google-play/verify` | Verify purchase token and grant only verified entitlement |
| `POST /v1/billing/google-play/rtdn` | Receive authenticated Pub/Sub notifications, dedupe by `messageId`, refresh purchase state |
| `GET /v1/admin/accounts?query=...` | Admin-only account lookup and usage view |
| `POST /v1/admin/accounts/{id}/grants` | Admin-only time-limited pilot grant, reason and audit required |
| `POST /v1/admin/accounts/{id}/quota-adjustments` | Admin-only correction with reason and audit required |
| `DELETE /v1/me` | Start account/data deletion and device token revocation |

Remove or authenticate the existing global endpoints before internet exposure. `/api/calls`, `/api/devices`, `/api/contacts`, `/api/messages`, and `/api/messages/process/:callId` must become user scoped or be removed. `/api/settings` and templates must be scoped per user/device rather than shared app-wide.

## Rollout plan

1. **API specification + local schema:** settle free allowance and account policy; migrate SQLite development schema to user-owned records; add API request/response types and versioned route skeletons.
2. **Identity + device ownership:** add Firebase token verification, device registration/revocation, owner scoping, and lock down all existing routes.
3. **Entitlements + quota:** add transactional 500-attempt ledger, idempotency, entitlement endpoint, and send authorization. Change Android to sign in, fetch entitlement, and require authorization before every WhatsApp send path.
4. **Pilot admin portal:** MFA-protected account lookup, grants/revoke/quota adjustment, audit log, and usage dashboard. Use manually administered pilot grants only with an explicit process.
5. **Payments + production hardening:** Google Play Billing, purchase verification, RTDN, refund/revocation handling, Postgres deployment, backups, monitoring, privacy/retention controls, load/security review.

Do not enable the backend quota as a product promise until phase 3 is wired into **both** automatic and manual WhatsApp flows. The current on-device local-only send path can otherwise bypass a server allowance.

## Implemented pilot slice

The backend now creates the quota and entitlement tables, links devices to an optional user row, and exposes admin-only account listing/creation, 30-day activation, revocation, +100 free-attempt adjustments, summary counts, and audit history under `/api/admin/*`. The desktop app has a **Subscriptions** screen for these controls. Access requires a separate `ADMIN_API_TOKEN` in `backend/.env`; the admin token is held in screen memory and is not stored in the Android APK.

This slice is an operator control plane, not yet customer billing: new rows are created manually, and Android does not yet sign in, report WhatsApp authorization attempts, or obey the entitlement. The current backend still has legacy global endpoints that need account scoping before public exposure. Do not treat dashboard quota numbers as live usage until the Android authorization flow is implemented.

