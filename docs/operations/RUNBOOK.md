# FreshMart runbook (draft - nothing here has been run in production)

This is a working draft for the person who will run the shop's server. Nothing has been deployed; every step marked **(you)** needs a decision, an account or a purchase only the owner can make.

## 1. What runs where
`docker-compose.prod.yml`: **web** (nginx: TLS, the dashboard files, rate limits) -> **backend** (Spring Boot) -> **postgres** and **redis** on a private network with no route to the internet. Only **web** publishes ports (80 redirects to 443). The backend alone may call out (to Meta's WhatsApp API).

## 2. Before first start (you)
1. A server (any Linux machine with Docker) and a **domain name** pointing at it.
2. A **TLS certificate** for the domain (for example from Let's Encrypt). Put `fullchain.pem` and `privkey.pem` in a folder outside the repo and set `TLS_DIR` to it. The repo contains no certificates.
3. An env file **outside git** (copy `.env.example`, replace EVERY value with fresh random secrets: `openssl rand -base64 32` for the two keys and `openssl rand -hex 24` for passwords). Set `FRESHMART_ENV_FILE=/path/to/that/file`. Keep a copy of `APP_ENCRYPTION_KEY` and `APP_HMAC_KEY` somewhere safe and separate: **without them the encrypted data (phones, names, addresses, chats) cannot be read, even from a good backup.**
4. `BOOTSTRAP_OWNER_EMAIL` / `BOOTSTRAP_OWNER_PASSWORD` for the first owner, then **empty them** after the first start (the app refuses to keep creating owners).
5. Meta WhatsApp values, `SHOP_UPI_ID`, `DELIVERY_SHOP_LAT/LON` (the shop's real location).

## 3. Start / update / stop
```
docker compose -f docker-compose.prod.yml up -d --build      # start or update
docker compose -f docker-compose.prod.yml ps                  # all should be healthy
docker compose -f docker-compose.prod.yml logs -f backend     # logs (no secrets or customer data are logged)
docker compose -f docker-compose.prod.yml down                # stop (data stays in the pgdata volume)
```
Database changes are applied automatically at start by Flyway. Applied migrations are never edited.

## 4. Backups (you decide where they go and how often)
```
BACKUP_PASSPHRASE_FILE=/secure/passphrase ./scripts/backup.sh /backups        # encrypted dump + checksum
BACKUP_PASSPHRASE_FILE=/secure/passphrase ./scripts/restore-check.sh /backups/<file>.enc   # proves it restores, in a throwaway container
```
Run a backup at least daily (cron) and copy the files **off the server**. **Do a restore check every month** - an untested backup is a hope, not a backup. Backups contain encrypted personal data; the app keys are NOT in them (see 2.3). Not yet built: automatic scheduling, off-site copy, retention of old backups.

## 5. Monitoring (not built yet)
`/actuator/health` is internal only (nginx returns 404 for `/actuator`). Minimum viable monitoring: an uptime check on the public site, disk-space alert on the server, and an alert if `docker compose ps` shows an unhealthy service. Nothing is wired up.

## 6. Recovery situations
- **Staff forgets the password:** an owner uses Staff -> Reset password (the person must change it at first sign-in).
- **Staff loses the authenticator phone:** use a recovery code, or an owner uses Staff -> Reset authenticator.
- **The only owner loses password AND authenticator AND recovery codes:** no screen can fix it by design. Someone with server access must run, in the database, a reset of that owner's authenticator row and set a new temporary password. Do this only after confirming identity in person. Write down who did it and when. (A scripted, audited version of this is not built yet.)
- **Meta secret/token leaked:** reset the app secret and generate a new token in Meta's dashboard, update the env file, `docker compose ... up -d backend`.
- **Suspected break-in:** `docker compose down`, keep the logs and the database volume, change all secrets, and tell a technical adviser. If personal data may have been exposed, the law may require reporting to CERT-In (6 hours) and the Data Protection Board - get advice quickly.

## 7. Not covered here
Hosting choice, DNS, certificate renewal automation, a web-application firewall, DDoS protection, log shipping, a staging environment, and load testing. None of these exist yet.
