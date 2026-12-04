# Architecture notes

The current pilot stack is an Android Kotlin app, an Express and TypeScript backend with SQLite, and an Electron/React operator dashboard. Existing account sessions, device registration, quota records and Google Play purchase-verification routes remain in place.

The first dashboard backend slice now adds authenticated `/api/dashboard/overview`, `/api/dashboard/calls` and `/api/dashboard/sync` routes. These derive account data through the signed-in account's registered Android devices. The admin-only `/api/admin/analytics` route performs SQL aggregation over registered-user records and returns daily trends and user-level totals without exposing caller numbers. Revenue stays explicitly unavailable until verified payment transaction records are stored.

The target architecture and rollout constraints are in [backend-subscription-design.md](backend-subscription-design.md). The current slice still uses SQLite and the existing single admin token. Before production multi-user scale, move to PostgreSQL, add scoped admin roles and audited PII access, persist explicit call direction and duration from Android call-log records, and add verified payment records and export/retention controls.
