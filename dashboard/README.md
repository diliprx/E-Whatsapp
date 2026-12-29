# FreshMart admin dashboard

React + TypeScript + Vite + Tailwind. Staff-only; there is no customer website (customers use WhatsApp).

## Run locally
```
cd dashboard
npm ci
npm run dev        # http://localhost:5173, proxies /api to the backend on http://localhost:8080
npm test           # Vitest + Testing Library (fake backend, no network)
npm run build      # type check + production bundle in dist/
```
The browser only ever talks to ONE origin. In development Vite proxies `/api`; in production Nginx must serve `dist/` and `/api` from the same origin
(the session cookie is `SameSite=Strict`, so a separate dashboard domain would not work and CORS is deliberately off).

## Security design
- Session = HttpOnly cookie set by the backend. Nothing is kept in localStorage/sessionStorage; no tokens are readable by scripts.
- CSRF: every write echoes the `XSRF-TOKEN` cookie in `X-XSRF-TOKEN`. The server clears/rotates that cookie after authentication changes, so the client always
  reads the CURRENT cookie and fetches a fresh token when it is missing (regression-tested; this was a real bug found against the real backend).
- Sensitive actions (verify payment, change price) retry once after a fresh MFA code; the server enforces the 10-minute MFA freshness, the UI only prompts.
- Menu items and buttons are hidden by permission as a convenience. The server re-checks every request; never treat hiding as a control.
- Customer-supplied text (chat messages, addresses) is rendered as plain text only; there is no `dangerouslySetInnerHTML` anywhere (tested with an injected `<img onerror>`).
- Money shown here is display only; amounts that matter are recalculated and enforced by the server.
- Production headers (CSP etc.) belong to the Nginx config (Phase 10); `index.html` has no inline scripts so a strict `script-src 'self'` works.
