# OpenRune Central Server

Kotlin/Ktor service for accounts, world-link auth, sessions, activity logs, and HTTP APIs used by OpenRune game worlds.

## Quick start

1. Copy [`central-config.example.yaml`](central-config.example.yaml) → `central-config.yaml` (next to the JAR or set `OPENRUNE_CONFIG`).
2. Configure Postgres (see [Database](#database) below).
3. Build and run:

```bash
./gradlew :openrune-central:shadowJar
java -jar openrune-central/build/libs/openrune-central-server.jar
```

Docker: see [Docker](#docker). Pterodactyl: see [Pterodactyl](#pterodactyl).

## Configuration

Central uses **two layers** merged into one effective config:

| Layer | Source | Role |
| --- | --- | --- |
| 1 (base) | `central-config.yaml` | Values set in the file |
| 2 (override) | Environment variables | Panel, Docker, shell — typical place for secrets; a set variable wins over the file |

Blank or empty variables are ignored, so the file value or default applies.

**Config file lookup:**

1. `OPENRUNE_CONFIG` — path to your YAML file. If set, the file **must** exist; startup fails otherwise.
2. Otherwise `./central-config.yaml`, relative to the process working directory.

If no file exists at the default path, only environment variables (and built-in defaults for optional settings) apply. Note that if `OPENRUNE_DB_HOST` is not set either, `database.host` is blank, which starts an **embedded** PostgreSQL rather than connecting to your database — so if Central comes up with an empty database, check that your config file is actually being found.

Every key is defined in [`CentralConfig.kt`](central-app/src/main/kotlin/dev/or2/central/config/CentralConfig.kt) (YAML path + `@ConfigAlias` env var name). Copy [`central-config.example.yaml`](central-config.example.yaml) as a starting point.

Optional HTTP port before engine start: `OPENRUNE_HTTP_PORT` or `openrune.http.port` (otherwise see `openrune-central/src/main/resources/application.yaml`).

### Migrating an old config file

Earlier builds used a flatter YAML schema. Keys that no longer match are **silently ignored** by Hoplite, so a stale file looks fine and then fails at runtime — an old `db:` block leaves `database.host` empty, for example.

On Pterodactyl, [`modules/config/start.sh`](deploy/pterodactyl/modules/config/start.sh) rewrites the file in place on startup before the generator runs, so hand-managed files (`OPENRUNE_WRITE_CONFIG=0`) are fixed too. It backs the original up as `central-config.yaml.old-schema.<timestamp>` and prints `[Config] Migrated …`. It is a no-op once the file is current, and can be turned off with `OPENRUNE_MIGRATE_CONFIG=0`.

| Old | New |
| --- | --- |
| `openrune.db` | `openrune.database` |
| `openrune.db.requireCredentials` | removed — Hikari always sends user/password |
| `openrune.sessionsTtlMs` | `openrune.session.ttlMs` |
| `openrune.worldsLinkPort` | `openrune.worldLink.port` |
| `openrune.worldsLinkSoBacklog` | `openrune.worldLink.soBacklog` |
| `openrune.worldsLinkReadTimeoutSeconds` | `openrune.worldLink.readTimeoutSeconds` |
| `openrune.onlineSampleIntervalSeconds` | `openrune.analytics.onlineSampleIntervalSeconds` |
| `openrune.badWordsRemoteUrl` | `openrune.badWords.remoteUrl` |
| `openrune.badWordsRefreshMinutes` | `openrune.badWords.refreshMinutes` |
| `javConfig.configProps: \|` block text | `javConfig.configProps` map |
| `configProps.param.17: <url>` | `configProps.param=17: <url>` |
| `openrune.cloudflared` | removed — `CLOUDFLARED_*` env only |

Where a file has both forms (`sessionsTtlMs` *and* `session:`), the nested block wins and the flat key is dropped.

### Database

Central **always** needs a reachable Postgres database. It does **not** invent a localhost database for you.

You can connect in two ways:

#### A. Host + database name + credentials (typical)

```yaml
openrune:
  database:
    host: db.example.com
    port: 5432
    name: openrune_central
    user: openrune
    password: your-secret
```

Env: `OPENRUNE_DB_HOST`, `OPENRUNE_DB_NAME`, `OPENRUNE_DB_USER`, `OPENRUNE_DB_PASSWORD` (optional `OPENRUNE_DB_PORT`).

#### B. Full JDBC URL + separate user/password

```yaml
openrune:
  jdbc:
    url: jdbc:postgresql://db.example.com:5432/openrune_central
  database:
    user: openrune
    password: your-secret
```

Env: `OPENRUNE_JDBC_URL` plus `OPENRUNE_DB_USER` / `OPENRUNE_DB_PASSWORD`.

`openrune.jdbc.url` wins over `openrune.database.host` / `.port` / `.name` when both are set. User and password may also be set under `jdbc:` directly, which then takes priority over `database:`. Hikari always sends a username and password; the defaults are `postgres` and an empty string, so for trust/peer authentication set `user` to the trusted role and leave `password` empty.

| Key | Env | Notes |
| --- | --- | --- |
| `openrune.jdbc.url` | `OPENRUNE_JDBC_URL` | Full JDBC URL |
| `openrune.database.host` | `OPENRUNE_DB_HOST` | Required if JDBC URL omitted |
| `openrune.database.port` | `OPENRUNE_DB_PORT` | Default `5432` |
| `openrune.database.name` | `OPENRUNE_DB_NAME` | Required if JDBC URL omitted |
| `openrune.database.user` | `OPENRUNE_DB_USER` | Default `postgres` |
| `openrune.database.password` | `OPENRUNE_DB_PASSWORD` | Default empty |
| `openrune.database.poolSize` | `OPENRUNE_DB_POOL_SIZE` | Hikari pool size (1–128, default `10`) |

### Deployment examples

**Dedicated Central database (production):**

```yaml
openrune:
  jdbc:
    url: jdbc:postgresql://central-db.internal:5432/openrune_central
  database:
    user: openrune
    password: your-secret
  worldLink:
    port: 9091
```

**Shared Postgres with the game (local dev):**

```yaml
openrune:
  jdbc:
    url: jdbc:postgresql://127.0.0.1:5432/openrune
  database:
    user: openrune
    password: openrune
  worldLink:
    port: 9091
```

Point game worlds at this Central host for world-link auth. Central does not start Postgres; it only connects.

### Other settings

| YAML path | Environment variable | Purpose |
| --- | --- | --- |
| `openrune.serverName` | `OPENRUNE_SERVER_NAME` | Realm name in the login welcome message |
| `openrune.auth.passwordHasher` | `OPENRUNE_AUTH_PASSWORD_HASHER` | `bcrypt` or `argon2` |
| `openrune.auth.bcryptCost` | `OPENRUNE_AUTH_BCRYPT_COST` | bcrypt cost (default `12`) |
| `openrune.auth.argon2Iterations` | `OPENRUNE_AUTH_ARGON2_ITERATIONS` | Argon2 time cost for new hashes |
| `openrune.auth.argon2MemoryKib` | `OPENRUNE_AUTH_ARGON2_MEMORY_KIB` | Argon2 memory cost for new hashes |
| `openrune.session.ttlMs` | `OPENRUNE_SESSIONS_TTL_MS` | Session sweep TTL (ms) |
| `openrune.worldLink.port` | `OPENRUNE_WORLDS_LINK_PORT` | World-link TCP port |
| `openrune.worldLink.soBacklog` | `OPENRUNE_WORLDS_LINK_SO_BACKLOG` | TCP listen backlog |
| `openrune.worldLink.readTimeoutSeconds` | `OPENRUNE_WORLDS_LINK_READ_TIMEOUT_SEC` | World connection read timeout |
| `openrune.analytics.onlineSampleIntervalSeconds` | `OPENRUNE_ONLINE_SAMPLE_INTERVAL_SEC` | `online_samples` interval |
| `openrune.http.port` | `OPENRUNE_HTTP_PORT` | HTTP port |
| `openrune.http.trustProxy` | `OPENRUNE_HTTP_TRUST_PROXY` | Trust `X-Forwarded-*` from proxy/tunnel |
| `openrune.javConfig.revision` | `OPENRUNE_JAV_CONFIG_REVISION` | Remote jav revision |
| `openrune.javConfig.remoteUrlTemplate` | `OPENRUNE_JAV_CONFIG_URL_TEMPLATE` | Download URL (`%d` = revision) |
| `openrune.javConfig.configProps` | — | Jav config overrides (YAML map); `OPENRUNE_JAV_CONFIG_PROPS` is read only by the Pterodactyl config script |
| `openrune.javConfig.refreshMinutes` | `OPENRUNE_JAV_CONFIG_REFRESH_MINUTES` | Jav cache refresh |
| `openrune.javConfig.httpTimeoutSeconds` | `OPENRUNE_JAV_CONFIG_HTTP_TIMEOUT_SEC` | Jav fetch timeout |
| `openrune.badWords.remoteUrl` | `OPENRUNE_BAD_WORDS_URL` | Remote bad-word list URL |
| `openrune.badWords.refreshMinutes` | `OPENRUNE_BAD_WORDS_REFRESH_MINUTES` | Bad-word refresh |
| `openrune.devWorld.autoCreate` | `OPENRUNE_DEV_WORLD_AUTO_CREATE` | Insert dev realm/world 255 on startup |
| `openrune.diagnostics.loginTimingLogs` | `OPENRUNE_LOGIN_TIMING_LOGS` | Per-phase login timing lines |
| `openrune.diagnostics.socialPmTraceLogs` | `OPENRUNE_SOCIAL_PM_TRACE_LOGS` | PM delivery trace lines |

Cloudflare Tunnel is **not** a `CentralConfig` key: `CLOUDFLARED_STATUS` and `CLOUDFLARED_TOKEN` are read from the environment by [`deploy/pterodactyl/modules/cloudflared/start.sh`](deploy/pterodactyl/modules/cloudflared/start.sh) only.

`javConfig.configProps` is a `Map<String, String>` merged into the remote `jav_config.ws` as `key=value`. `param` and `msg` lines are indexed by their second segment, so keep that index in the key — `param=17: https://host/worldslist.ws` replaces the remote `param=17=…` line and leaves `param=25`, `msg=ok`, etc. untouched. Any number of `param`/`msg` entries can be set this way. The legacy form `param: '17=<url>'` is still accepted, but only one such entry fits in the map.

## Without Pterodactyl

- Copy `central-config.example.yaml` → `central-config.yaml`, or set variables in the environment only.
- **HTTPS / Cloudflare:** `CLOUDFLARED_*` environment variables — see [deploy/cloudflare/README.md](deploy/cloudflare/README.md).
- **Trust proxy:** `openrune.http.trustProxy: true` behind nginx, tunnel, etc.
- **Jav overrides:** per-key entries under `openrune.javConfig.configProps`.

## HTTPS (Cloudflare Tunnel / reverse proxy)

Central serves **plain HTTP** locally. Public HTTPS is handled by Cloudflare or another reverse proxy. Set `openrune.http.trustProxy: true` (or `OPENRUNE_HTTP_TRUST_PROXY=true`) when behind a tunnel or proxy so `X-Forwarded-*` is honoured — it is **off** by default and is not enabled automatically by the tunnel module. World-link TCP (`openrune.worldLink.port`) is separate from HTTP tunneling.

## HTTP API

Examples (adjust port to your deployment):

- `GET /worldslist.ws`, `GET /worlds.js` — world list payloads
- `GET /jav_config.ws` — proxied jav config with optional `javConfig.configProps` overrides

## Forum registration (`/api/registration`)

The forum creates and manages game accounts through this API. Requests are JSON, signed with HMAC-SHA256 over method, path, timestamp, nonce and body hash.

```yaml
openrune:
  http:
    trustProxy: true        # required behind the tunnel, else every request counts as http
  registration:
    secret: ''              # 32 random bytes, the same text as in the forum; env OPENRUNE_REGISTRATION_SECRET
    forumUrl: https://forum.example.com   # shown in game to unknown names; env OPENRUNE_REGISTRATION_FORUM_URL
    allowHttp: false        # true only for local testing; env OPENRUNE_REGISTRATION_ALLOW_HTTP
    allowedIps: []          # empty = any address
    rateLimits:
      requestsPerMinute: 120
      accountsPerHour: 30
      failedSignaturesPerMinute: 10
      blockMinutes: 15
```

An empty `secret` turns the API off (404). The secret does not have to be in the file: set `OPENRUNE_REGISTRATION_SECRET` instead (a set variable wins over the file). Unknown names are only refused at login for realms with "require registration" on; accounts with a pending registration are refused everywhere. Pending accounts that never got a forum user are removed after 24 hours.

### Forum ranks and Discord roles

The forum decides the rank and Discord roles of its accounts. Three more signed routes under `/api/registration`:

- `GET /discord/roles`: the roles of the Discord server, with `assignable` false for those the bot cannot give. `{"available": false, "roles": []}` when the bot is off or unreachable.
- `POST /accounts/by-forum/{forumUserId}/roles`: `{"rank": "NONE|MOD|ADMIN", "discordRoles": [...], "managedDiscordRoles": [...]}`. Sets the rank and roles of one account and answers `{"rank": ..., "discord": ...}`, where `discord` is `applied`, `not_linked`, `not_in_guild`, `bot_offline`, `failed` or `queued`.
- `POST /roles/batch`: `{"managedDiscordRoles": [...], "accounts": [{"forumUserId": 1, "rank": "NONE", "discordRoles": []}]}`, at most 100 accounts. Unknown forum users are skipped; Discord changes are queued.

The forum also links Discord accounts (one per game account), signed like the others:

- `PUT /accounts/by-forum/{forumUserId}/discord`: `{"discordUserId": "..."}`. 204, or 409 `discord_in_use` when another account has that Discord user.
- `DELETE /accounts/by-forum/{forumUserId}/discord`: 204, also when nothing was linked.

`OWNER` and `DEV` are never added or removed, and roles outside `managedDiscordRoles` stay. A role dropped from the mapping is taken away once. A lower rank kicks an online player.

In Discord the bot needs the "Manage Roles" and "Manage Nicknames" permissions, and its own role must be above every role it gives.

The bot keeps the server nickname of each linked member equal to their game name; it cannot rename the server owner or members above its own role.

## Highscores (`/api/highscores`)

Public, read-only and unsigned: `/realms`, `/skills`, `/table/{skill}`, `/table/{skill}/rank`, `/player/{name}`. The lists are rebuilt in memory every `refreshSeconds`. Banned and locked accounts and the ranks in `excludeRights` are left out.

```yaml
openrune:
  highscores:
    enabled: true
    refreshSeconds: 60
    defaultRealm: 255
    excludeRights: [ADMINISTRATOR, OWNER]
    # skills: [attack, defence, ...]   # default: all 24, in OSRS highscore order
```

## Exposing Central to the internet

Only `/api/registration/*` and `/api/highscores/*` may be reachable from outside, over HTTPS. Never expose `/api/admin`, the panel or the world-link port. With a Cloudflare Tunnel, forward just those two paths and answer 404 for the rest:

```yaml
ingress:
  - hostname: api.example.com
    path: ^/api/(registration|highscores)/
    service: http://dodian-central:8080
  - service: http_status:404
```

## Admin website (`/admin`)

The admin panel ([`openrune-central-admin-web`](openrune-central-admin-web)) talks only to Central's admin API under `/api/admin`; it never connects to Postgres. Staff log in with their game account. Central enforces what each rank may do:

| Rank | Stored in `accounts.rights` | Panel |
|---|---|---|
| Owner | `ADMINISTRATOR,OWNER` | everything; at least one owner always remains |
| Administrator | `ADMINISTRATOR` | ranks player/moderator, passwords, display names, worlds, realms, audit log |
| Moderator | `MOD` | view accounts and saves, give and lift mutes, kicks, bans and locks |

Acting on another account needs a strictly higher rank (owners excepted). The game sees an owner as an administrator. The rank of a forum account is managed on the forum; in the panel it can only be changed to or from owner.

**First start.** While no account has the `OWNER` token, Central logs `Admin setup code: XXXX-XXXX` at startup. The panel then shows "Create owner": enter that code with a new account name, or with an existing game account and its correct password, and that account becomes the owner.

Sessions are a cookie (`or_admin`, HttpOnly, SameSite=Strict) that expires after 60 minutes idle and 12 hours at most. Five failed logins per name or IP within five minutes block that name or IP for a minute; five wrong setup codes block setup for a minute. Every change is written to `admin_audit_log` and shown in the "Audit log" tab.

**World keys.** Administrators generate or clear a world's key on the Worlds tab. Central stores the SHA-256 that the world link checks, and since V31 also the key itself in `worlds.world_key_plain`, so an owner can show it again later ("Show key"). A key set before V31 exists only as its hash; generate a new one to see it. Every view is logged.

For development, run Central and `npm run dev` in `openrune-central-admin-web`; Vite proxies `/api` to `CENTRAL_URL` (default `http://127.0.0.1:8080`).

### Admin website in Docker

[`openrune-central-admin-web/Dockerfile`](openrune-central-admin-web/Dockerfile) builds an nginx image that serves the SPA on `/admin/` and proxies `/api/` to Central at `CENTRAL_URL` (default `http://dodian-central:8080`).

```bash
cd openrune-central-admin-web
docker build -t openrune-central-admin-web .
docker run -d --name central-admin-web --network <central-network> -p 8071:80 \
  -e CENTRAL_URL=http://<central-container>:8080 openrune-central-admin-web
```

Set `http.trustProxy: true` in Central's config so it sees the client's IP (for the login throttle) and the scheme (for the `Secure` cookie flag behind https).

## Building

```bash
./gradlew :openrune-central:build
```

Java 21+. Some tests use embedded Postgres.

## Docker

Runtime-only image — build the JAR first:

```bash
./gradlew :openrune-central:shadowJar
cp openrune-central/build/libs/openrune-central-server.jar .
docker build -t openrune-central .
docker run --rm -p 8080:8080 -p 9091:9091 \
  -e OPENRUNE_JDBC_URL=jdbc:postgresql://host.docker.internal:5432/openrune_central \
  -e OPENRUNE_DB_USER=openrune \
  -e OPENRUNE_DB_PASSWORD=openrune \
  openrune-central
```

Trust-auth example (no separate user/password):

```bash
docker run --rm -p 8080:8080 \
  -e OPENRUNE_JDBC_URL=jdbc:postgresql://host.docker.internal:5432/openrune_central \
  openrune-central
```

Custom JAR name: `docker build --build-arg JAR_FILE=my.jar -t openrune-central .`  
JVM tuning: `-e JAVA_OPTS=-Xmx512m`

## Pterodactyl

Import [`deploy/pterodactyl/egg-openrune-central.json`](deploy/pterodactyl/egg-openrune-central.json). Details: **[deploy/pterodactyl/README.md](deploy/pterodactyl/README.md)**.

Startup: **autoupdate → config → logcleaner → cloudflared → Java**. Panel console: `!help`, `stop`, `refresh …`. Ready when you see **`OpenRune Central is online`**.

With `OPENRUNE_WRITE_CONFIG=1` (default), the egg writes `central-config.yaml` from panel variables. Set `OPENRUNE_WRITE_CONFIG=0` to manage YAML yourself.

**JAR from GitHub Releases:** the egg **Central update** setting (Disabled / Automatic / Notification required). See **[deploy/pterodactyl/README.md](deploy/pterodactyl/README.md)**. Tag a release with `git tag v1.0.0 && git push origin v1.0.0` to publish the JAR via GitHub Actions.
