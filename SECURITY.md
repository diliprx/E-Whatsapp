# Security Policy

## Reporting a vulnerability
Please **do not open a public issue**. Report privately to the shop owner / system administrator (contact to be set in
`docs/security/` before launch — placeholder until a real security contact exists). Include steps to reproduce, affected
endpoint/component and impact. Do not access, modify or exfiltrate real customer data while testing.

Targets (to be confirmed by the owner): acknowledge within 3 working days; triage within 7; fix critical/high before release.
Safe-harbour wording and the CERT-In incident contact will be added with the incident-response runbook (Phase 9).

## Scope notes
* Never run destructive scans against production. Use the staging environment and an authorised DAST tool.
* Secrets (`.env`, keys, tokens) must never be committed; CI runs gitleaks on every push.

## Supported versions
Pre-release: only the `main` branch is supported.
