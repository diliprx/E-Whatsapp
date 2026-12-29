# External Accounts, Credentials and Setup Prerequisites

No credential is created, invented or stored by the codebase. Items below must be supplied by the shop owner; each maps to an env var documented in `.env.example` (Phase 1).

| # | Item | Needed by | Who / how | Cost? |
|---|---|---|---|---|
| 1 | JDK 21 LTS, Docker Desktop (WSL2) on dev machine | Phase 1 | Developer install (needs approval) | Free |
| 2 | Meta Business Manager account, verified business | Phase 5 | Owner; business documents | Free |
| 3 | WhatsApp Business Account + dedicated phone number (not on personal WhatsApp) | Phase 5 | Owner | Number cost; Meta conversation charges |
| 4 | Meta app, permanent System-User access token, App Secret, webhook verify token, phone-number-id | Phase 5 | Owner/dev via Meta dashboard | – |
| 5 | Approved message templates in 5 languages + English (order confirmation, status, payment received, support) | Phase 5 | Submit in WhatsApp Manager; approval is Meta's decision | – |
| 6 | Commerce catalogue linked to WABA (for catalogue messages) | Phase 5 | Meta Commerce Manager | Free |
| 7 | Shop UPI QR image/VPA, bank account display details | Phase 4 | Owner (official, own account only) | – |
| 8 | LLM + embedding provider API key (e.g. Anthropic/other) with DPA reviewed; or self-hosted multilingual embedding model | Phase 6 | Owner decision | Usage-based |
| 9 | India-region cloud account (VM, object storage, managed backups) + domain + TLS (Let's Encrypt) | Phase 10 | Owner | Monthly |
| 10 | SMTP/email for admin recovery & alerts | Phase 1/9 | Owner | – |
| 11 | FSSAI licence/registration no., GSTIN (if registered), shop legal name/address, grievance officer, CERT-In POC | Pre-launch | Owner; CA/lawyer | – |
| 12 | CA sign-off on GST per category and invoice format; lawyer review of policies | Pre-launch | Owner | Professional fees |
| 13 | Shop staff to validate regional product names (5 languages) and translations | Phase 2 | Owner/staff + native-speaker reviewers | – |
| 14 | Monitoring/alerting destination (email/WhatsApp/Slack) | Phase 10 | Owner | – |

---

## WhatsApp Cloud API (needed to try Phase 5 for real)
You provide (nothing is needed to run the tests):
1. A Meta developer account and an app with the WhatsApp product. Use Meta's **test phone number** first (no real shop number, no real customers).
2. Put these in your local, git-ignored `.env`: `WHATSAPP_VERIFY_TOKEN` (any long random string you choose), `WHATSAPP_APP_SECRET` (app dashboard), `WHATSAPP_ACCESS_TOKEN`, `WHATSAPP_PHONE_NUMBER_ID`, `WHATSAPP_API_VERSION` (as shown in your dashboard), `SHOP_UPI_ID`. **Do not paste them into chat or commit them.**
3. A public HTTPS URL for the callback `/webhooks/whatsapp` (e.g. a tunnel for development). This needs your approval each time: it exposes the local app to the internet.
4. Add your own personal number as a test recipient in Meta's dashboard.
Later (production): business verification, a dedicated number, approved message templates (needed for any message outside the 24 h window), and a permanent system-user token.
