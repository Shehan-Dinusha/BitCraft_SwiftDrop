# SwiftDrop operations runbook

How to release `dev` to production, keep the live AKS cluster healthy, and recover when something goes wrong. It is written for whoever is on duty, human or AI agent.

This page holds the procedures and the decisions behind them. Setup from scratch, every command's details and the full troubleshooting table are in the [AKS Helm deployment guide](AKS-HELM-DEPLOYMENT.md). The scripts it calls have usage notes at the top of each file.

## The environment at a glance

| Thing | Value |
|---|---|
| Azure subscription | Azure for Students (about 4 vCPU per region, limited credit) |
| Resource group / region | `rg-swiftdrop-prod` / `indiasouthcentral` |
| Cluster | AKS `swiftdrop-aks`, one `Standard_B4ms` node, student profile (`values-student.yaml`) |
| Image registry | ACR, name in the GitHub variable `ACR_NAME` |
| Helm release | `swiftdrop` in namespace `default`; workloads in `swiftdrop-apps`, `swiftdrop-data`, `swiftdrop-messaging` |
| Public URLs | https://swiftdrop.bitcraft.biz (app) · https://api.swiftdrop.bitcraft.biz (gateway, Swagger at `/swagger-ui.html`) |
| Add-ons | Traefik (ingress), cert-manager (Let's Encrypt), local-path (node-disk volumes) |
| Deploys | GitHub Actions [`cd-aks-deploy.yml`](../../.github/workflows/cd-aks-deploy.yml) on push to `main`, with approval on the `production` environment |

The scripts default to these names. Override them with `AKS_RESOURCE_GROUP` and `AKS_CLUSTER` if they ever change.

## Five rules that prevent most incidents

1. **The databases live on the node's own disk.** They survive restarts, deploys and `helm uninstall`, but not a node replacement. `az aks start` after a stop has replaced the node before (19 Nov 2026), and so can an upgrade, a node-pool scale or an Azure repair. There are no automatic backups.
2. **Back up before anything risky.** That means before a release, a pause, a cluster upgrade and every demo: `bash scripts/db/backup-aks.sh`.
3. **Flyway migrations only go forward.** `helm rollback` restores the old pods, not the old schema. If a release drops or rewrites data, the backup from rule 2 is the only way back.
4. **Know which cluster `kubectl` points at.** Your laptop can hold both `swiftdrop-aks` and `docker-desktop`. Check with `kubectl config current-context` before any command that changes something. Local-cluster commands in the docs always pass `--context docker-desktop`.
5. **Never use plain `az aks stop`.** Use `scripts/aks/pause.sh`, which backs up first. Its partner `scripts/aks/resume.sh` repairs the volumes and restores the data.

## Everyday flow: feature work into `dev`

1. Branch from `dev` (for example `fix/...`, `feat/...`, `docs/...`). Never commit to `dev` or `main` directly.
2. Open a pull request into `dev`. CI must pass: backend build and tests (`mvn verify`, including the Testcontainers integration tests), frontend lint, tests and build, Helm lint for all three profiles, CodeQL and Trivy.
3. Merge with **Squash and merge**. `dev` requires linear history (ruleset "Basic Rules").
4. Merging into `dev` deploys nothing.

## Releasing `dev` to `main`

A release is a pull request from `dev` into `main`. Pushing to `main` starts CD, but only when the release changes `backend/**`, `frontend/**`, `infra/helm/**` or the CD workflow itself. A docs-only release deploys nothing.

### 1. Check what is going out

```bash
git fetch origin
git log --oneline origin/main..origin/dev                                   # commits in the release
git diff --stat origin/main..origin/dev -- '*/db/migration/*'               # database migrations in it?
```

If any migration drops a table or column, or rewrites data, say so in the PR and treat step 3 as mandatory.

### 2. Make sure the cluster is running

CD fails if the cluster is paused.

```bash
az aks show -g rg-swiftdrop-prod -n swiftdrop-aks --query powerState.code -o tsv   # Running / Stopped
bash scripts/aks/resume.sh          # only if it says Stopped (see "Pause and resume")
```

### 3. Back up

```bash
az aks get-credentials -g rg-swiftdrop-prod -n swiftdrop-aks --overwrite-existing
bash scripts/db/backup-aks.sh       # → backups/<UTC timestamp>/, checksum-verified
```

Keep the printed folder name: it is your restore point for this release.

### 4. Open and merge the release PR

Open a PR with base `main` and compare `dev`. When CI is green, merge with **Create a merge commit**, never squash.

`main` (ruleset "Main rules") does not require linear history, so a merge commit keeps `dev` and `main` sharing history. A squash makes the next release PR conflict on every file, and `dev` then needs a "sync" PR (`git merge -s ours origin/main`) to recover. That happened four times before the rulesets were split on 19 Nov 2026.

### 5. Approve and watch the deploy

1. GitHub → **Actions → CD – AKS Deploy**. The run waits for approval on the `production` environment. Approve it.
2. Watch it: `gh run watch` (or follow the run in the browser). It builds only the components that changed, pushes them to ACR, then runs `helm upgrade --install --wait --timeout 20m`. Ten JVMs cold-starting on one node take 5–10 minutes.

### 6. Verify

```bash
kubectl get pods -n swiftdrop-apps            # every pod Running 1/1
kubectl get pods -n swiftdrop-data            # 9 × *-postgres-0 Running
kubectl get certificate -n swiftdrop-apps     # swiftdrop-tls READY=True
curl -I https://swiftdrop.bitcraft.biz
curl https://api.swiftdrop.bitcraft.biz/api/v1/auth/.well-known/jwks.json
```

Then sign in on https://swiftdrop.bitcraft.biz and open Swagger at https://api.swiftdrop.bitcraft.biz/swagger-ui.html.

### 7. If the deploy failed or the site misbehaves

The deploy does not roll back on its own (`--wait` without `--atomic`).

```bash
helm history swiftdrop -n default                       # find the last good revision
helm rollback swiftdrop <revision> -n default --wait
```

If the bad release ran a migration that damaged data, rolling back the pods is not enough. Restore the backup from step 3 as well (see "Backup and restore"), then roll back.

### Manual deploys

**Actions → CD – AKS Deploy → Run workflow** on `main` with `target_service`:

| Value | Use it when |
|---|---|
| `all` | First deploy, or ACR lost its images |
| `<component>` (e.g. `frontend`) | Rebuild one component |
| `none` | Only Helm values or secrets changed |
| blank | Same change detection as a push |

## Pause and resume (saving credit)

```bash
bash scripts/aks/pause.sh                       # back up all 9 databases, then stop the cluster
bash scripts/aks/resume.sh                      # start, repair volumes, restore the newest backup
bash scripts/aks/resume.sh backups/<stamp>      # ... restore a specific backup
bash scripts/aks/resume.sh --no-restore         # ... leave the databases empty (then reseed)
```

`pause.sh` refuses to run unless `kubectl` points at `swiftdrop-aks`, and it aborts without stopping anything if the backup fails. `resume.sh` asks you to type `restore` before it replaces any data. If the node survived the stop, it changes nothing and needs no restore.

Pause outside demo times; the student credit does not cover running 24/7 for long. Resume an hour before a demo, so there is time to fix anything that goes wrong.

## Backup and restore

```bash
bash scripts/db/backup-aks.sh                         # all 9 databases
bash scripts/db/backup-aks.sh iam order               # only some
bash scripts/db/restore-aks.sh backups/<stamp>        # all databases in that folder
bash scripts/db/restore-aks.sh backups/<stamp> iam    # only some
```

- Backups land in `backups/<UTC timestamp>/` on your laptop as compressed `pg_dump` files, with a SHA-256 manifest. Each dump is verified and retried up to 3 times.
- `backups/` is git-ignored because it holds real user data. Copy important backups somewhere safe; your laptop is the only copy.
- Restore all databases from the **same** folder. The services reference each other's ids, so mixing points in time leaves orphaned records.
- Restore is destructive. It asks you to type `restore`, scales each owning service to 0, replaces the database in one transaction (a failure leaves it unchanged), then scales the service back up.
- Backups are safe while the app is live; `pg_dump` reads a consistent snapshot.
- A webhook database backup is only useful with the webhook keyring from the same period (next section).

## Webhook secret keyring

webhook-resiliency-service encrypts each merchant's webhook signing secret with AES-256-GCM. The keys come from one value, `secrets.webhook.secretKeyring` in `values-secrets.yaml` (`WEBHOOK_SECRET_KEYRING` in a local `.env`):

```json
{"activeKeyId":"v1","keys":{"v1":"<standard Base64 of 32 random bytes>"}}
```

- New secrets are encrypted with `activeKeyId`. Every stored secret records the id of the key that encrypted it, so older keys stay in the keyring until nothing uses them.
- Key ids match `^[a-z0-9-]{1,32}$` (`v1`, `v2`, ...). Never reuse an id for a different key.
- `helm upgrade` refuses a malformed keyring: bad JSON, a key that is not 32 bytes, a bad id, or an `activeKeyId` that is not one of the keys. The service checks the same rules at startup and refuses to start without a valid keyring, or when a stored secret uses a key id the keyring does not have. There is no generated or fallback key, and the keyring never appears in logs (only key ids do).
- Each secret is stored as its key id, a random 12-byte nonce and the AES-256-GCM ciphertext with its tag, bound to its endpoint (associated data `endpointId:keyId`). The merchant's signing secret itself never changes: this only protects it at rest.
- **Losing the keyring makes every stored signing secret unreadable.** There is no way to recover them, and merchants cannot rotate a secret themselves yet: each affected merchant would have to register a new endpoint. Keep `values-secrets.yaml` in a password manager, apart from the database backups.

**Backups and restore.** A webhook database backup is only usable with a keyring that holds every key id used in it: the keyring that was live when the backup was taken, or a later one that still lists those ids. So keep each keyring version for as long as backups made while it was live are kept, and restore the database and the keyring together:

1. Put the matching keyring in `values-secrets.yaml` (and `HELM_SECRETS_VALUES`) and deploy with `none`, if it differs from the live one.
2. Restore the database (`scripts/db/restore-aks.sh <folder> webhook`).
3. Check the pod starts. If it refuses with "Stored webhook signing secrets use key id(s) [...] that are not in WEBHOOK_SECRET_KEYRING", the keyring lacks a key the backup needs: add that key back; never "fix" it by editing the database.

Backups taken **before** the release that ships encryption contain plaintext signing secrets: protect them like the keyring, or delete them when they are no longer needed. Restoring one is safe: the service encrypts its plaintext secrets again on start.

**The release that ships encryption.** Add the keyring first (below). On its first start the service encrypts every existing plaintext secret with the active key and clears the plaintext, before it serves requests or sends webhooks; the log says `Webhook signing secrets at startup: N plaintext encrypted, ...`.

**First setup on an existing cluster.** `scripts/generate-helm-secrets.sh` adds a keyring to new files only (it never overwrites). For the existing file, add one by hand:

```bash
bash scripts/generate-webhook-keyring.sh     # prints {"activeKeyId":"v1","keys":{"v1":"..."}}
```

Put it under `secrets:` in `values-secrets.yaml` as `webhook: { secretKeyring: '<output>' }` (single quotes), then `gh secret set HELM_SECRETS_VALUES --env production < infra/helm/swiftdrop/values-secrets.yaml` and deploy with `target_service` = `none`. The chart now **requires** it while webhook-resiliency-service is enabled (`helm template` fails with "secrets.webhook.secretKeyring is required ...", and the pod's `WEBHOOK_SECRET_KEYRING` is no longer optional), so every deploy, of any component, fails until the live `HELM_SECRETS_VALUES` has a keyring. Always generate a fresh one for AKS; never reuse a keyring from a local `.env`.

**Rotating the key.** Every step is an edit to `values-secrets.yaml`, then `gh secret set HELM_SECRETS_VALUES ...` and a deploy with `none`. A change to any secret restarts the pods.

1. Add the new key without making it active: `bash scripts/generate-webhook-keyring.sh --key` prints one key; add it to `keys` as `v2`. Deploy.
2. Set `activeKeyId` to `v2`. Deploy. New secrets now use `v2`.
3. Re-encryption is automatic: at every start, and every 10 minutes (`webhook.secrets.reencrypt-interval`), the service moves each secret still under an older key to the active key. The plaintext secret never changes, and each row is swapped on its own, so a restart half-way is harmless. Check that nothing still uses `v1`: the startup log line ends with `0 still under other keys`, or run `SELECT secret_key_id, count(*) FROM webhook_endpoints GROUP BY 1;` against the webhook database. A row the service cannot decrypt is logged as `Webhook signing secret of endpoint <id> (key v1) cannot be decrypted` and left as it is: investigate it before step 4.
   Run the SQL check **after step 2's rollout has finished and at least one re-encryption interval later** (or after `kubectl rollout restart deploy/webhook-resiliency-service -n swiftdrop-apps`), not from the first startup log line: during the rollout an old pod, whose active key is still `v1`, can move secrets back to `v1`. The secret stays readable and the next pass moves it again; if one is still on `v1` when you do step 4, the new pods refuse to start and the old ones keep serving, so put `v1` back, wait, and check again.
4. Remove `v1` from `keys`. Deploy.

Steps 1 and 2 are separate deploys so that during a rolling update an old pod never meets a secret encrypted with a key it does not have. The service refuses to start if a stored secret uses a key id that is not in the keyring, so removing a key too early fails the deploy instead of breaking webhooks.

## Webhook delivery metrics

webhook-resiliency-service exposes `/actuator/metrics` inside the cluster only (the gateway routes `/api/v1/webhooks/**` alone, the ingress has no `/actuator` path, and the NetworkPolicy admits only the gateway). Read it through a port-forward:

```bash
kubectl port-forward -n swiftdrop-apps deploy/webhook-resiliency-service 18087:8080 &
curl -s localhost:18087/actuator/metrics/webhook.delivery.dead            # deliveries that failed for good
curl -s localhost:18087/actuator/metrics/webhook.delivery.due             # eligible now, whole cluster
curl -s localhost:18087/actuator/metrics/webhook.delivery.due.oldest.age  # seconds the oldest has waited
curl -s "localhost:18087/actuator/metrics/webhook.delivery.attempts?tag=outcome:retry"
```

- A port-forward reaches **one** pod. Counters (`webhook.delivery.attempts`, `webhook.delivery.latency`) are in-memory operational metrics of that pod since it started: they reset on restart and can miss an attempt if the pod dies between a database commit and the counter update. They are not an audit record; `webhook_delivery_attempts` is. The gauges (`due`, `due.oldest.age`, `webhook.inbound.awaiting.merchant`, `dead`) come from the database, so every pod reports the same values (refreshed every 15 s). `due` is the whole cluster's backlog of deliveries eligible under the claim rules; it ignores how many worker slots are free, so it can stay above zero while every slot is busy.
- A `due.oldest.age` that keeps growing means the worker is not keeping up or is stuck (check the pod logs for `Delivery poll failed`); a rising `dead` means merchants' endpoints are failing (they see and replay them under Failed events); a growing `awaiting.merchant` means status events arrive whose `order.created` never came.

## When something goes wrong

Start with two commands. They answer most questions:

```bash
az aks show -g rg-swiftdrop-prod -n swiftdrop-aks --query powerState.code -o tsv
kubectl get pods -A | grep -v Running
```

| What you see | Likely cause | What to do |
|---|---|---|
| Site does not load at all | Cluster is paused or stopped | `bash scripts/aks/resume.sh` |
| `az` says the subscription is disabled | Student credit ran out | Nothing can start until the subscription is renewed or upgraded. Your laptop backups are the only copy of the data |
| Pods `Pending` after a start, PVCs bound to an old node | AKS gave a new node; volumes still point at the old one | `bash scripts/aks/resume.sh`. It deletes the stale volumes, creates fresh ones and restores |
| Pods run but the data is empty | Node was replaced without a resume (upgrade, Azure repair) | Restore the newest backup with `restore-aks.sh`. With no backup, reseed (see below) |
| Service stuck in `Init:0/1` | Its database or RabbitMQ is not ready yet | `kubectl logs -n swiftdrop-apps <pod> -c wait-for-dependencies`, then check `swiftdrop-data` and `swiftdrop-messaging` |
| `CrashLoopBackOff` right after a release | Bad config or a failed migration | `kubectl logs -n swiftdrop-apps deploy/<service> --previous`, then roll back (release step 7) |
| Services log "password authentication failed" | `values-secrets.yaml` was regenerated after the databases were created | Put the original secrets back (`gh secret set HELM_SECRETS_VALUES --env production < values-secrets.yaml`, then deploy with `none`) |
| `ImagePullBackOff` | Image missing in ACR or ACR not attached | Deploy that component manually, or `az aks update -g rg-swiftdrop-prod -n swiftdrop-aks --attach-acr <acr>` |
| Browser shows a certificate error | cert-manager could not renew | `kubectl describe certificate -n swiftdrop-apps swiftdrop-tls`, then `kubectl describe challenge -A` |
| CD fails at "get credentials" or Helm cannot connect | Cluster paused during the release | Resume, then re-run the workflow |
| Azure portal shows no resources | Azure Resource Graph had not indexed them | Open the resource by its direct URL, or use `az` |
| A command meant for the local cluster ran against AKS | `kubectl` context was `swiftdrop-aks` | Stop. Check `helm history swiftdrop -n default` and the pods. If anything was deleted or uninstalled, re-deploy (`none`) and restore from the latest backup |

More symptoms are in the [deployment guide's troubleshooting table](AKS-HELM-DEPLOYMENT.md#12-troubleshooting).

## Reseeding demo data

If the data is gone and there is no backup, rebuild a month of realistic demo data through the public APIs. Follow [scripts/seed/README.md → A cluster that runs everything (AKS)](../../scripts/seed/README.md). It switches e-mail to mock while seeding so nobody receives real mail. Take a backup straight after it finishes.

The seed must run **on a working day morning (Sri Lanka time)**: dispatch checks the real clock, so shifts start only on a working day from check-in time and pickups are given out only until the pickup cut-off (standard: Monday to Saturday, from 07:30, pickups until 15:00). Check `/ops/working-days` that the day is not a holiday and that the hours are the standard ones (**Restore standard** if someone changed them for testing). It takes under an hour; `timeshift.mjs` then spreads the history over the past month.

### Starting over with fresh demo data

To replace old demo data (for example after the product rules changed), empty the cluster first:

```bash
kubectl config current-context        # must be swiftdrop-aks
bash scripts/db/wipe-aks.sh           # backs up all 9 databases, asks you to type "wipe", empties them
```

It deletes **everything**, including real people's accounts; the backup it prints is the only way back (`restore-aks.sh`). Services restart on empty databases, Flyway rebuilds the schemas, and auth-iam-service recreates the bootstrap admin. Then seed as above.

## Before a demo

1. Resume the cluster about an hour early (`resume.sh`).
2. Run the checks in release step 6 and sign in with one account per role ([demo accounts](DEMO-ACCOUNTS.md)).
3. Take a fresh backup.
4. Afterwards, pause (`pause.sh`).

### A demo outside courier working hours

Dispatch and order booking check the real Sri Lanka clock, and the working day must close by 20:00. For an evening or Sunday demo, move their clock back and turn off the night shift clean-up (it closes every open shift hourly from 20:00). Only these two services change; every other service keeps real timestamps.

1. Pick an offset that puts the demo in the morning: demo time + offset should land around 08:30–09:00 (before the 11:00 Same day cut-off). For a 20:15 demo, `-PT11H30M` gives 08:45.
2. If the demo day is not a working day (Sunday, a holiday), add it on `/ops/working-days` first, and undo it afterwards.
3. About 30 minutes before the demo:

   ```bash
   kubectl config current-context        # must be swiftdrop-aks
   kubectl -n swiftdrop-apps set env deployment/dispatch-assignment-service \
     SWIFTDROP_DEMO_CLOCK_OFFSET=-PT11H30M SWIFTDROP_SHIFTS_NIGHT_CLOSE_CRON=-
   kubectl -n swiftdrop-apps set env deployment/customer-order-service SWIFTDROP_DEMO_CLOCK_OFFSET=-PT11H30M
   kubectl -n swiftdrop-apps rollout status deployment/dispatch-assignment-service
   kubectl -n swiftdrop-apps rollout status deployment/customer-order-service
   kubectl -n swiftdrop-apps logs deployment/dispatch-assignment-service | grep "DEMO CLOCK"
   ```

   Couriers then check in as if it were morning. Shift and break times show the demo clock; deliveries, cash and proofs keep the real time.
4. Afterwards, remove the settings (the `-` suffix deletes a variable). The next Helm deploy also drops them:

   ```bash
   kubectl -n swiftdrop-apps set env deployment/dispatch-assignment-service \
     SWIFTDROP_DEMO_CLOCK_OFFSET- SWIFTDROP_SHIFTS_NIGHT_CLOSE_CRON-
   kubectl -n swiftdrop-apps set env deployment/customer-order-service SWIFTDROP_DEMO_CLOCK_OFFSET-
   ```

   Courier shifts still open are closed by the night clean-up at the next full hour (it runs again from 20:00).
