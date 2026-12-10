# Hosted staging

**Status: ready to deploy, not deployed.** The configuration below has been started and checked on a development machine, and CI repeats that check. No public server exists yet, because creating one needs the owner's own cloud account.

Staging is for trying LiveLight on real phones with made-up data. It is [not production](adr/0020-staging-is-not-production.md).

```mermaid
flowchart LR
  P[Phones, desks, projector] -->|HTTPS and WSS, 443| C[Caddy<br/>certificate]
  subgraph VM[One virtual machine, Docker Compose]
    C -->|X-Forwarded-For| N[nginx<br/>pages, headers, first rate limit]
    N -->|X-Real-IP| S[Spring Boot]
    S -->|private network| D[(PostgreSQL<br/>volume)]
    D --> B[backups/]
  end
  B -.->|you copy them| O[Somewhere else]
```

Only ports 80 and 443 are open. Nothing outside the machine can reach nginx, the server or the database directly.

## One replica or three

The same Compose file runs one server replica or several, on your own machine or the hosted one. Redis is always there; with one replica it is barely used.

```powershell
docker compose up --build --wait
```

```powershell
$env:SERVER_REPLICAS = 3; docker compose up --build --wait
```

In Git Bash or on Linux: `SERVER_REPLICAS=3 docker compose up --build --wait`. Or put `SERVER_REPLICAS=3` in `.env`. nginx finds the replicas by itself and spreads requests and live connections over them, with no sticky sessions ([ADR 24](adr/0024-no-sticky-sessions.md)).

**Watching it work.**
- `docker compose ps` lists `server-1` to `server-3`. Each replica names itself after its container id in its logs: `docker compose logs -f server`.
- The administrator console's overview lists every replica it hears, with its own count of live screens, and says whether this replica hears Redis.
- `/healthz` is answered by whichever replica nginx picks. To check each one: `docker compose ps` shows every replica's own health check.
- To see which replica each screen uses, start with `LIVELIGHT_DIAGNOSTICS=true` as well. Live messages then carry `"instance"`, visible in the browser's developer tools under Network, WS. For testing only.
- For dashboards of every replica, add `--profile monitoring` ([observability](observability.md)). Prometheus finds each replica through Docker's DNS, including one that was just replaced.

**Killing a replica on purpose.** With three running, stop one without warning and watch the others take over:

```powershell
docker kill livelight-server-2
```

(`livelight` is the Compose project, the folder's name unless `COMPOSE_PROJECT_NAME` says otherwise; `docker compose ps` shows the names.)

Its phones reconnect to the others within a few seconds and see the room exactly as committed ([measured](performance-results.md#replica-loss)). Bring it back with `docker compose up -d --wait`.

**Kill one and watch the others carry on.** Use a separate project, so your own data stays out of it:

```powershell
$env:COMPOSE_PROJECT_NAME = "livelight-try"; $env:WEB_PORT = 18000; $env:DB_PORT = 15433; $env:SERVER_REPLICAS = 3
docker compose up --build --wait
```

Open http://localhost:18000, host an event and join from a few private windows. Then:

```powershell
docker kill livelight-try-server-2
```

Screens that were on server-2 show "Reconnecting", then come back through another replica as the same person, usually within a few seconds. Bring it back with `docker compose up -d --wait`. To try Redis failing, run `docker pause livelight-try-redis-1`: screens say updates may lag and everything still works. Then `docker unpause livelight-try-redis-1`. When finished, `docker compose down -v` removes that project and its database. Only use `-v` with this practice project.

**What three replicas on one machine are not.** They survive a crashed process, not a lost machine. PostgreSQL, Redis and nginx are single. Failure by failure: [architecture](architecture.md#failure-matrix).

**Database connections.** Each replica keeps a pool of `LIVELIGHT_DB_POOL` (10). PostgreSQL allows 100. Keep `SERVER_REPLICAS × LIVELIGHT_DB_POOL` well under that ([ADR 30](adr/0030-connection-budget.md)).

**Updating several replicas.** `docker compose up -d --build` replaces them all at once, so there is a short gap, not a rolling update; screens reconnect within seconds. Replicas started together migrate the database once. Going back to an older image does not undo a migration: see [Going back](#going-back).

## Where to host it

LiveLight needs a process that never sleeps, long WebSocket connections and a database that stays. Prices were read on 8 December 2026 and change often, so check them again.

| Option | Cost | Verdict |
|---|---|---|
| [Oracle Cloud Always Free](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm), ARM VM | $0: 2 cores, 12 GB memory, 200 GB disk, 10 TB outbound a month | **Suggested.** Sign-up asks for a card. ARM machines are sometimes out of stock. Oracle may reclaim a machine that stays nearly idle for 7 days |
| [Railway Hobby](https://railway.com/pricing) | $5 a month, including $5 of usage | The simplest paid choice. Would need a different setup from the one here |
| [Render free](https://render.com/docs/free) | $0 | No. Sleeps after 15 minutes, and its database expires after 30 days |
| [Google Cloud e2-micro](https://docs.cloud.google.com/free/docs/free-cloud-features) | $0 | No. US regions only, very little memory, 1 GB outbound a month |
| [Fly.io](https://fly.io/docs/about/pricing/), [Koyeb](https://www.koyeb.com/pricing) | No suitable free plan | Database costs extra |

Any Linux VM with 4 GB of memory and Docker works the same way, because nothing here belongs to one provider.

## Set it up

About 45 minutes. You do the sign-ups yourself, and nobody else needs your passwords or cards.

1. **Create the machine.** At [cloud.oracle.com](https://cloud.oracle.com): Compute, Instances, Create. Image **Ubuntu 24.04**, shape **VM.Standard.A1.Flex**, up to 2 cores and 12 GB, marked *Always Free-eligible*. Save the SSH key. Choose a home region near your players. It cannot be changed later.
2. **Open the ports.** In the machine's subnet security list, allow TCP 80 and 443 from `0.0.0.0/0`. Leave SSH (22) as it is, or limit it to your own address. Open nothing else.
3. **Get a free name.** At [duckdns.org](https://www.duckdns.org), create a subdomain and set its IPv4 address to the machine's public one. Leave IPv6 empty, or visitors using it would all appear to share one address. Your own domain works too, with an A record.
4. **Install Docker.** Connect with `ssh ubuntu@<address>`, then run these. Log out and in again afterwards.

   ```bash
   curl -fsSL https://get.docker.com | sudo sh
   sudo usermod -aG docker ubuntu
   ```

5. **Get LiveLight and fill in its settings.**

   ```bash
   git clone https://github.com/darshantalati23/LiveLight.git && cd LiveLight
   cp deploy/env.example .env && chmod 600 .env
   openssl rand -hex 24     # run twice: DB_PASSWORD, LIVELIGHT_ADMIN_SETUP_CODE
   nano .env
   ```

6. **Start, then check from outside.** The first build takes several minutes.

   ```bash
   sh deploy/update.sh
   sh deploy/check.sh https://your-name.duckdns.org
   ```

7. **Create the administrator** (next section), then turn on daily backups.

## The administrator

1. Open `https://<your site>/account/admin-setup`. Enter your email, a new password of your own and the setup code from `.env`.
2. Empty `LIVELIGHT_ADMIN_SETUP_CODE` in `.env` and run `sh deploy/update.sh`. The code already stopped working when the account was created.
3. The console is at `/admin`. It asks for your password again and then stays open for an hour.

| To | Do |
|---|---|
| Invite an organiser | Console, Accounts, create an invitation. Send the link yourself, because LiveLight sends no email. It works once |
| Change your password | `/account`. Signs out your other devices |
| Help someone who forgot theirs | Console, Accounts, create a reset link |
| Remove someone's access | Console, Accounts, disable. Takes effect at once |
| Recover a forgotten administrator password | On the machine, run the command below. Then set a setup code, run `update.sh` and repeat step 1 with **another** email |

```bash
docker compose exec db psql -U livelight -c "update accounts set admin = false where admin"
```

There is no default account or password anywhere in the code.

## Settings

| Variable | Hosted value | Meaning |
|---|---|---|
| `LIVELIGHT_DOMAIN` | required | Public name, without `https://` |
| `DB_PASSWORD` | required | Fixed when the database is first created |
| `LIVELIGHT_ADMIN_SETUP_CODE` | once, then empty | At least 20 characters |
| `LIVELIGHT_REGISTRATION` | `invite` | `open`, `invite` or `closed`. The console overrides it |
| `LIVELIGHT_GUEST_ROOMS` | `false` | Rooms without an account. The console overrides it |
| `LIVELIGHT_VERSION` | set by `update.sh` | Shown in the console |
| `SERVER_REPLICAS` | 1 | Server processes. Hosted staging on a two-core machine is best with 1. Each may use up to 2 GB there |
| `LIVELIGHT_DB_POOL` | 10 | Database connections per replica |

`deploy/compose.yaml` fixes the rest: secure cookies, no extra origins, 2 GB for the server, and logs limited to 50 MB per container. Compose refuses to start if a required value is missing.

**Changing the database password:** run `docker compose exec db psql -U livelight -c '\password'`, put the same value in `.env`, then run `sh deploy/update.sh`.

## Everyday work

Run these in the `LiveLight` folder.

| Task | Command |
|---|---|
| Update | `git pull --ff-only && sh deploy/update.sh` (backs up first; live screens reconnect within seconds) |
| Health | `curl https://<site>/healthz`. Point an uptime monitor here too |
| Dashboards | `docker compose --profile monitoring up -d`, then `ssh -L 3000:127.0.0.1:3000 <server>` and open http://127.0.0.1:3000 |
| Status and logs | `docker compose ps`, `docker compose logs --tail 100 server` |
| Stop, keeping data | `docker compose down`. **Never add `-v`: it deletes the database** |

nginx logs hold visitors' addresses and the paths they opened. Passwords, keys and invitation codes are never in a path.

## Backups

`sh deploy/backup.sh` writes one file to `backups/` and deletes files older than 14 days. To run it every night, use `crontab -e`:

```
15 3 * * * cd /home/ubuntu/LiveLight && sh deploy/backup.sh >> backups/log 2>&1
```

A backup on the same machine does not survive losing the machine. Copy it to your own computer now and then, and keep it private: it holds names, emails and password hashes.

```bash
scp "ubuntu@<address>:LiveLight/backups/*.dump" .
```

To restore, run `sh deploy/restore.sh backups/<file>.dump`. It loads the copy beside the current data and swaps only if that worked. Then it prints how to delete the replaced data. CI does a backup and restore on every push.

## Going back

1. `git checkout <the previous commit>`
2. If the update contained a new file in `db/migration`, first restore the backup that `update.sh` made. Anything played since then is lost.
3. `sh deploy/update.sh`, and later `git checkout main`.

## When something is wrong

| You see | Look at |
|---|---|
| Certificate warning, or no page | `docker compose logs caddy`. Usually the name points elsewhere, or port 80 or 443 is closed |
| `set it in .env` | A required value is empty |
| 502 | `docker compose logs server`. Often a wrong database password |
| Pages load but screens keep reconnecting | Something between the phone and the server blocks WebSocket. Try mobile data |
| "Too many tries" for everyone | `docker compose logs web` should show different visitor addresses. If all are the same, see the IPv6 note above |
| Nobody can create a room | Console, Settings: maintenance, guest rooms, room limit |
| Screens say "updates may lag" | Redis is unreachable: `docker compose ps redis`, `docker compose logs redis`. Nothing is lost meanwhile |

## Limits of this setup

- One machine. A restart interrupts everyone for a few seconds, and losing the machine means restoring a backup. Several replicas on it protect against a crashed process only.
- nginx keeps its standard limit of 1,024 connections per core, and each live screen uses two. That is about 1,000 screens on two cores.
- Load-tested only on one development machine ([results](performance-results.md)), not on the hosting hardware.
- The server signs in to PostgreSQL as its owner. The database answers only to the server.
- Security updates are yours to install: `sudo apt upgrade` for the machine, and `docker compose build --pull` before an update for the containers.
