# CallConnect AI production launch checklist

## Implemented in the workspace

- Android customer registration, email-code verification, sign-in, session encryption with Android Keystore, quota display, account deletion, and Google Play subscribe/restore UI.
- Backend account auth, device ownership, transactional free WhatsApp attempt quota, pre-send authorization, failure-before-send credit refund, Play purchase-token verification/acknowledgement, Pub/Sub OIDC RTDN state refresh, admin support controls, and rate limits on auth endpoints.
- Android automatic and manual WhatsApp launch paths both require backend authorization. SMS is separate and does not use WhatsApp credits.
- Debug APK output: `outputs/CallConnectAI-debug.apk`.

This is an integration-ready pilot build, **not a production service yet**. Backend source still uses SQLite and process-local rate limits, so only run one durable backend instance until it is migrated to PostgreSQL/shared rate limiting. No real hosting, Play account, email sender, product, or signing key is connected in this workspace.

## Owner setup required

1. **Free pilot hosting**: `render.yaml` currently deploys a Render Free web service for early connectivity checks. It stores SQLite under `/tmp`, so any restart, sleep, or redeploy can reset accounts, quotas, consent records, and message history. Free services also sleep after inactivity and the first request can be delayed. Use fake/test accounts only; do not sell subscriptions or rely on its records. For customer production, migrate to PostgreSQL with durable storage/backups and a non-sleeping backend.
2. **Production API**: after the pilot, deploy `backend/` with durable storage. Until PostgreSQL migration, use a single instance and persistent disk. Set `HOST=0.0.0.0`, `NODE_ENV=production`, and a durable `DATABASE_PATH`.
3. **Backend secrets**: create new strong `DEVICE_API_TOKEN` and `ADMIN_API_TOKEN` values. Set `RESEND_API_KEY` and `EMAIL_FROM` after verifying the sender domain in Resend. Set the Play service-account JSON in `PLAY_SERVICE_ACCOUNT_JSON`. Do not copy any of these into Android.
4. **Play product**: in Play Console create active subscription product `callconnectai_premium_monthly`, with a monthly base plan priced at ₹279 in India. The Android client uses the base-plan offer and displays the actual Google Play price. Configure `PLAY_PACKAGE_NAME=com.callconnectai.app` and matching `PLAY_SUBSCRIPTION_PRODUCT_ID`.
5. **Play verification**: enable the Google Play Android Developer API in Cloud, create a service account with Play Console order/subscription permissions, and grant it access to this app. Add its credentials as `PLAY_SERVICE_ACCOUNT_JSON` on the server only.
6. **Renewal/cancellation updates**: create a Pub/Sub topic, configure Play Real-time Developer Notifications, and add an authenticated push subscription to `https://<api-domain>/api/billing/google-play/rtdn`. Set `PUBSUB_OIDC_AUDIENCE` to the exact push audience and `PUBSUB_OIDC_EMAIL` to the push-auth service account email.
7. **Release app**: build with `CALLCONNECT_API_URL=https://<api-domain>` and configure a private upload keystore through `CALLCONNECT_UPLOAD_STORE_FILE`, `CALLCONNECT_UPLOAD_STORE_PASSWORD`, `CALLCONNECT_UPLOAD_KEY_ALIAS`, and `CALLCONNECT_UPLOAD_KEY_PASSWORD`. Keep the keystore/values outside the repository. Increment `versionCode`, enable Play App Signing, and upload to an internal test track.
8. **Store/privacy**: publish the privacy policy and contact/support details; document call-log, SMS, and Accessibility usage for Google Play review. Test account deletion and subscription cancellation from Play internal testing before public rollout.

## Release gate

Do not tell customers that checkout or automatic entitlement is live until a Play-installed internal-test build completes a real test purchase, backend verification returns active, an RTDN cancellation/expiry updates the entitlement, and the next WhatsApp authorization is denied after expiration. A debug APK or a manually pasted admin token cannot verify Play Billing.
