# CallConnect AI for Android

CallConnect AI is an Android call follow-up app with a customer account and subscription backend. The phone detects calls and hands WhatsApp drafts to the installed WhatsApp app. Customer WhatsApp send attempts require a signed-in CallConnect account and backend authorization; the backend tracks 500 lifetime free WhatsApp attempts and verified Google Play premium entitlements. SMS remains a separate on-device/SIM channel and does not consume WhatsApp quota.

## Android app

The app uses Android's Call Screening role and asks for contacts, call-log, and notification permissions when needed. Calls continue to ring normally. Hidden caller IDs, OEM call-log behavior, and denied permissions can prevent a number or final outcome from being available; those calls stay unknown instead of being guessed.

The Android screen includes recent calls and local missed/answered message settings. SMS is sent through the phone's SIM and may incur carrier charges.

Automatic SMS is off by default. To enable it, grant the SMS permission, enable the channel, and save the message rules. For selected missed/answered outcomes, it uses the caller number from Android's call log; no per-number entry is needed. Call outcomes that remain unknown do not trigger a message. Android/Google Play restricts SMS and call-log permissions; publishing may require an eligible default phone/SMS role and Play review.

Build from `android/`:

```powershell
.\gradlew.bat :app:assembleDebug
```

The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`. A built APK is also in `outputs/CallConnectAI-debug.apk`.

Each recent call has its own editable WhatsApp message, a choice of the saved missed-call or answered-call template, and an optional image attachment. Draft text and selected image URIs are stored locally per call. A send attempt first asks the signed-in backend account to authorize the quota; if authorization fails or the free plan is exhausted, WhatsApp does not open. The app's email account panel supports registration/email verification, sign-in, a quota view, and Google Play subscription/restore UI. Production checkout still requires a Play Console subscription product and backend Google service account setup.

**Send message** opens that call's WhatsApp chat with the text. If an image is attached, the button changes to **Send message + image** and shares both together. WhatsApp asks the user to choose the caller's chat and review the content. With CallConnect's Accessibility service enabled, the app taps Send only after the target number, exact message, and image preview are visible, then waits for the sent message to appear before returning to CallConnect. If Accessibility is off, the user sends in WhatsApp and returns with Back. The phone must be unlocked for Accessibility sending.

WhatsApp does not provide a supported public intent for preselecting a specific recipient chat together with an image, so the user must choose and verify the caller before sending. Images are not sent automatically after a call.

The Accessibility button opens Android's supported Accessibility settings page. Android restricts the direct per-app service-settings screen to system-privileged apps, so on the Redmi enable it under **Downloaded apps → CallConnect WhatsApp automation**. Without that switch, WhatsApp can still open and prefill the draft, but CallConnect cannot tap Send or return to the app. The service is configured to tap the WhatsApp Send control and use a gesture fallback if the accessibility click is rejected. Automatic background sending remains optional and off until enabled in WhatsApp message rules; it uses the on-device Accessibility service and may be restricted by WhatsApp. No WhatsApp Business API is used.

## Backend

The backend is in `backend/`, uses SQLite for the current single-process pilot, and exposes email auth, account entitlement, device linking, WhatsApp send authorization, Google Play purchase verification, Play RTDN, and admin support APIs. Start it locally from `backend/` with `npm run dev`; `.env.example` documents the required variables. Set the backend HTTPS URL in the Android account panel. Never put Google service account JSON, Resend API keys, admin tokens, or Meta tokens in the Android app.

The app source is not production-live until an HTTPS API is deployed with durable storage, the real monthly subscription is configured in Play Console at ₹279, a Play service account and RTDN Pub/Sub push identity are configured, and a verified email sender is set up. SQLite and in-memory rate limits are pilot-only; production must use a managed database and shared rate-limit storage, backups, monitoring, privacy-policy publication, and store review. A locally built debug APK cannot complete Play subscription checkout.

For a release build, pass `-PCALLCONNECT_API_URL=https://your-api-domain` to Gradle. Configure the upload key through environment variables `CALLCONNECT_UPLOAD_STORE_FILE`, `CALLCONNECT_UPLOAD_STORE_PASSWORD`, `CALLCONNECT_UPLOAD_KEY_ALIAS`, and `CALLCONNECT_UPLOAD_KEY_PASSWORD`; keep the keystore and values outside source control. Increment `versionCode` for each Play upload and use Play App Signing.

## Device verification

The updated debug APK was installed on the connected Redmi (model `2406ERN9CI`). A user-initiated test call produced the saved WhatsApp reply in the correct chat; the send tap worked. The first confirmation check waited for its timeout before returning, so the check was adjusted to treat WhatsApp's `Message` composer hint as empty once the exact outgoing text is visible. A fresh test is still needed with the Accessibility service re-enabled after the APK update.
