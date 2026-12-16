# Admin Panel With Own Logins — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Central gets an `/api/admin` API with its own logins (game accounts, MOD+), a first-setup flow that creates the owner, and the admin web switches from the SQL `pg-bridge` to that API.

**Architecture:** A new package `dev.or2.central.admin` in `central-app` holds a pure rank/policy core, repositories that read SQL from `central-common/src/main/resources/sql/central/admin/`, services (setup, login, sessions, accounts, worlds, realms, audit) and Ktor routes installed next to `centralHttpRoutes`. Sessions live in a new table `admin_sessions`; every write goes to `admin_audit_log` in the same transaction. The React admin web calls the API through `adminApi.ts`; nginx proxies `/api/` to Central.

**Tech Stack:** Kotlin 2.1, Ktor 3.1.1 (Netty, kotlinx-json), Koin 4, Flyway 11, PostgreSQL JDBC, zonky embedded-postgres (tests), JUnit 5; React 19 + Vite + TypeScript; nginx.

**Spec:** `docs/superpowers/specs/2026-12-16-beheerpaneel-design.md`

## Global Constraints

- Build with JDK 21: `JAVA_HOME=~/.jdks/temurin-21.0.9` (the default JDK 25 breaks Gradle).
- Owner is stored as `ADMINISTRATOR,OWNER`. `Rights` in `central-common` gets no new value.
- Rank change keeps other tokens (e.g. `DEV`), except when the new rank is player (column becomes `''`).
- Migration file: `central-common/src/main/resources/db/migration/V30__admin_panel.sql`.
- Sessions: 32-byte random token, only its SHA-256 (hex) stored; idle timeout 60 min, absolute max 12 h.
- Cookie `or_admin`: `HttpOnly`, `SameSite=Strict`, `Path=/api/admin`, `Secure` only when `http.trustProxy` is on and the request scheme is https.
- Writes require `Content-Type: application/json` and header `X-OpenRune-Admin: 1`, else `403`.
- Login throttle: 5 failures per name or per IP within 5 min → blocked 1 min (in memory).
- Wrong name, wrong password and too-low rank all return the same `401 {"error":"Onjuiste naam of wachtwoord"}`.
- Active `ban`/`temp_ban`/`locked` on the account blocks panel login.
- Errors are `{ "error": "..." }` with 400/401/403/404/409. Lists take `page` (from 1) and `pageSize` (default 25, max 100).
- Setup code format `XXXX-XXXX` (A–Z, 2–9 without ambiguous chars), logged at startup as `Admin setup code: XXXX-XXXX` while no owner exists.
- All SQL lives in `.sql` files read with `OpenRuneSql.text("central/admin/<name>.sql")`; no SQL strings in Kotlin.
- Commit messages in English, ending with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Push only with the owner's approval.

## Review Focus

1. Two setup requests at the same moment → exactly one owner; the second gets `409`. (Task 5 test.)
2. A moderator calling `PUT accounts/{id}/rank` directly (bypassing the UI) → `403`, and nothing changes. (Task 7 route test.)
3. An admin demoted or banned while logged in → the very next request is `401`/`403`, not served with the old rank. (Task 4 + 7 tests.)
4. The only owner demoting themselves → `409 "Er moet minstens één eigenaar blijven"`. (Task 2 policy test + Task 7 service test.)
5. A write request without `X-OpenRune-Admin: 1` (cross-site form post) → `403`. (Task 6 route test.)

---

### Task 1: Rank model and rights column

**Files:**
- Create: `central-app/src/main/kotlin/dev/or2/central/admin/AdminRank.kt`
- Test: `central-app/src/test/kotlin/dev/or2/central/admin/AdminRankTest.kt`

**Interfaces:**
- Produces:
  - `enum class AdminRank(val level: Int) { PLAYER(0), MOD(1), ADMIN(2), OWNER(3) }`
  - `fun AdminRank.Companion.fromRightsColumn(raw: String?): AdminRank` — an `OWNER` token anywhere means OWNER; otherwise `Rights.fromRightsColumn` (`ADMINISTRATOR`→ADMIN, `MOD`→MOD, else PLAYER).
  - `fun rightsColumnFor(rank: AdminRank, current: String?): String` — rebuilds the column keeping unknown tokens.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun parsesOwner() = assertEquals(AdminRank.OWNER, AdminRank.fromRightsColumn("ADMINISTRATOR,OWNER"))
@Test fun parsesDevAdmin() = assertEquals(AdminRank.ADMIN, AdminRank.fromRightsColumn("ADMINISTRATOR,DEV"))
@Test fun parsesMod() = assertEquals(AdminRank.MOD, AdminRank.fromRightsColumn("MOD"))
@Test fun parsesEmptyAndNull() { assertEquals(AdminRank.PLAYER, AdminRank.fromRightsColumn("")); assertEquals(AdminRank.PLAYER, AdminRank.fromRightsColumn(null)) }
@Test fun buildOwner() = assertEquals("ADMINISTRATOR,OWNER", rightsColumnFor(AdminRank.OWNER, ""))
@Test fun buildKeepsDev() = assertEquals("MOD,DEV", rightsColumnFor(AdminRank.MOD, "ADMINISTRATOR,DEV"))
@Test fun buildAdminDropsOwner() = assertEquals("ADMINISTRATOR,DEV", rightsColumnFor(AdminRank.ADMIN, "ADMINISTRATOR,OWNER,DEV"))
@Test fun playerClearsAll() = assertEquals("", rightsColumnFor(AdminRank.PLAYER, "ADMINISTRATOR,DEV"))
@Test fun gameStillSeesAdministratorForOwner() = assertEquals(Rights.ADMINISTRATOR, Rights.fromRightsColumn(rightsColumnFor(AdminRank.OWNER, "")))
```

- [ ] **Step 2: Run, expect FAIL** — `./gradlew :central-app:test --tests '*AdminRankTest'` → unresolved reference `AdminRank`.
- [ ] **Step 3: Implement** in `AdminRank.kt`. Tokens: split on `,`, trim, uppercase, drop blanks. Rank tokens are `ADMINISTRATOR`, `MOD`, `OWNER` (plus legacy names `Rights.parse` accepts); `rightsColumnFor` writes the rank tokens first (`OWNER` → `ADMINISTRATOR,OWNER`), then the kept non-rank tokens in original order, comma-joined.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `git commit -m "Admin: rank model with the OWNER token"`.

### Task 2: AdminPolicy

**Files:**
- Create: `central-app/src/main/kotlin/dev/or2/central/admin/AdminPolicy.kt`
- Test: `central-app/src/test/kotlin/dev/or2/central/admin/AdminPolicyTest.kt`

**Interfaces:**
- Consumes: `AdminRank`.
- Produces:
  - `sealed interface AdminAction` with `data object ViewAccounts`, `Punish`, `ChangeDisplayName`, `ResetPassword`, `ViewWorlds`, `EditWorlds`, `ViewAudit`, and `data class ChangeRank(val to: AdminRank)`.
  - `sealed interface PolicyResult { data object Allowed; data class Denied(val status: Int, val message: String) }`
  - `object AdminPolicy { fun check(actor: AdminRank, action: AdminAction, target: AdminRank? = null, ownerCount: Int = 1): PolicyResult }`

Rules (from the spec matrix): actor PLAYER → always Denied 403. View*/ViewWorlds → MOD+. ViewAudit, EditWorlds, ChangeDisplayName → ADMIN+. Punish → MOD+. ResetPassword → ADMIN+. ChangeRank: MOD → denied; ADMIN only `to in {PLAYER, MOD}`; OWNER anything. Any action with a `target`: actor must be strictly higher than target, except actor OWNER (owner may act on owners). Owner demoting an owner when `ownerCount <= 1` → Denied 409 "Er moet minstens één eigenaar blijven". Punish on an OWNER target is always denied.

- [ ] **Step 1: Write the failing tests** — a parameterized table test over every `(actor, action, target)` with expected allowed/denied, plus these named ones:

```kotlin
@Test fun modCannotChangeRank() = assertIs<Denied>(AdminPolicy.check(MOD, ChangeRank(MOD), PLAYER))
@Test fun modCanBanPlayer() = assertEquals(Allowed, AdminPolicy.check(MOD, Punish, PLAYER))
@Test fun modCannotBanMod() = assertIs<Denied>(AdminPolicy.check(MOD, Punish, MOD))
@Test fun adminCanPromoteToMod() = assertEquals(Allowed, AdminPolicy.check(ADMIN, ChangeRank(MOD), PLAYER))
@Test fun adminCannotPromoteToAdmin() = assertIs<Denied>(AdminPolicy.check(ADMIN, ChangeRank(ADMIN), PLAYER))
@Test fun adminCannotResetOtherAdmin() = assertIs<Denied>(AdminPolicy.check(ADMIN, ResetPassword, ADMIN))
@Test fun ownerCanPromoteToOwner() = assertEquals(Allowed, AdminPolicy.check(OWNER, ChangeRank(OWNER), ADMIN))
@Test fun lastOwnerStays() = assertEquals(Denied(409, "Er moet minstens één eigenaar blijven"), AdminPolicy.check(OWNER, ChangeRank(ADMIN), OWNER, ownerCount = 1))
@Test fun secondOwnerMayBeDemoted() = assertEquals(Allowed, AdminPolicy.check(OWNER, ChangeRank(ADMIN), OWNER, ownerCount = 2))
@Test fun nobodyPunishesOwner() = assertIs<Denied>(AdminPolicy.check(OWNER, Punish, OWNER))
@Test fun modCannotEditWorlds() = assertIs<Denied>(AdminPolicy.check(MOD, EditWorlds))
@Test fun modCannotSeeAudit() = assertIs<Denied>(AdminPolicy.check(MOD, ViewAudit))
```

- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement `AdminPolicy.check`.** Denied messages are Dutch, short (e.g. "Dat mag jouw rang niet").
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `"Admin: permission policy"`.

### Task 3: Migration, test database and admin SQL foundation

**Files:**
- Create: `central-common/src/main/resources/db/migration/V30__admin_panel.sql`
- Create: `central-common/src/main/resources/sql/central/admin/` — `owner_count.sql`, `account_by_id.sql`, `account_lock_owner_setup.sql` (`SELECT pg_advisory_xact_lock(hashtext('openrune_admin_setup'))`), `account_update_rights.sql`, `audit_insert.sql`, `audit_page.sql`, `audit_count.sql`, `session_insert.sql`, `session_select.sql`, `session_touch.sql`, `session_delete.sql`, `session_delete_for_account.sql`, `session_delete_expired.sql`, `active_block_punishment.sql`
- Create: `central-app/src/main/kotlin/dev/or2/central/admin/AdminAuditRepository.kt`
- Test: `central-app/src/test/kotlin/dev/or2/central/admin/AdminTestDb.kt`, `AdminMigrationTest.kt`
- Modify: `central-app/build.gradle.kts` — `testImplementation("io.ktor:ktor-server-test-host")`, `testImplementation("io.ktor:ktor-client-content-negotiation")`

V30 creates:
```sql
CREATE TABLE IF NOT EXISTS admin_sessions (
    token_sha256 TEXT PRIMARY KEY,
    account_id INTEGER NOT NULL REFERENCES accounts (id) ON DELETE CASCADE,
    created_at TIMESTAMP NOT NULL, last_seen_at TIMESTAMP NOT NULL, expires_at TIMESTAMP NOT NULL,
    ip TEXT NULL, user_agent TEXT NULL);
CREATE INDEX IF NOT EXISTS idx_admin_sessions_account ON admin_sessions (account_id);
CREATE TABLE IF NOT EXISTS admin_audit_log (
    id BIGSERIAL PRIMARY KEY, at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actor_account_id INTEGER NULL REFERENCES accounts (id) ON DELETE SET NULL, actor_name TEXT NOT NULL,
    action TEXT NOT NULL, target_account_id INTEGER NULL REFERENCES accounts (id) ON DELETE SET NULL,
    details JSONB NOT NULL DEFAULT '{}'::jsonb);
CREATE INDEX IF NOT EXISTS idx_admin_audit_at ON admin_audit_log (at DESC);
```
`owner_count.sql` counts accounts whose `rights` tokens contain `OWNER` (`'OWNER' = ANY(string_to_array(upper(replace(rights,' ','')), ','))`). `active_block_punishment.sql` returns a row when the account has an active `ban`/`temp_ban`/`locked` (scope account, `expires_at` null or in the future).

**Interfaces:**
- Produces:
  - `object AdminTestDb { val dataSource: DataSource }` — one zonky `EmbeddedPostgres` per test JVM, `FlywayMigrator.migrate(ds)` once; `fun reset()` truncates `accounts`, `admin_sessions`, `admin_audit_log`, `punishments` `RESTART IDENTITY CASCADE`; `fun insertAccount(username: String, passwordHash: String, rights: String): Long`.
  - `class AdminAuditRepository(ds) { fun insert(conn: Connection, actorId: Long?, actorName: String, action: String, targetId: Long?, details: JsonObject); fun page(page: Int, pageSize: Int): Page<AuditEntry> }`
  - `@Serializable data class Page<T>(val items: List<T>, val total: Long, val page: Int, val pageSize: Int)` in `admin/AdminDtos.kt` (all later DTOs go in this file).

- [ ] **Step 1: Write the failing test** `AdminMigrationTest.migratesAndCountsOwners`: insert accounts with rights `"ADMINISTRATOR,OWNER"`, `"ADMINISTRATOR"`, `""`; assert `owner_count.sql` returns 1; assert `admin_sessions` and `admin_audit_log` exist.
- [ ] **Step 2: Run, expect FAIL** (missing migration).
- [ ] **Step 3: Add V30, the SQL files, `AdminTestDb`, `AdminAuditRepository`, `Page`.**
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `"Admin: migration V30 and admin SQL"`.

### Task 4: Sessions and login throttle

**Files:**
- Create: `central-app/src/main/kotlin/dev/or2/central/admin/AdminSessionService.kt`, `LoginThrottle.kt`
- Test: `AdminSessionServiceTest.kt`, `LoginThrottleTest.kt`

**Interfaces:**
- Consumes: `AdminRank`, `AdminTestDb`, session SQL from Task 3.
- Produces:
  - `data class AdminPrincipal(val accountId: Long, val username: String, val rank: AdminRank, val tokenSha256: String)`
  - `class AdminSessionService(ds: DataSource, clock: () -> Long = System::currentTimeMillis)`:
    - `fun create(accountId: Long, ip: String?, userAgent: String?, conn: Connection? = null): String` (returns the raw token, base64url, 32 bytes `SecureRandom`)
    - `fun resolve(rawToken: String): AdminPrincipal?` — null when unknown, idle > 60 min, or past `expires_at` (created + 12 h); reloads `rights` from `accounts` every call; returns null and deletes the session if the rank is now PLAYER or an active block punishment exists; otherwise touches `last_seen_at`.
    - `fun delete(rawToken: String)`, `fun deleteForAccount(accountId: Long, conn: Connection? = null)`, `fun purgeExpired()`
  - `class LoginThrottle(clock: () -> Long) { fun isBlocked(name: String, ip: String): Boolean; fun recordFailure(name: String, ip: String); fun recordSuccess(name: String, ip: String) }`

- [ ] **Step 1: Write the failing tests:** `resolvesFreshSession`; `idleSessionExpiresAfter60Minutes` (clock +60 min +1 ms → null); `touchKeepsSessionAlive` (resolve at +59 min, again at +118 min → non-null); `hardLimitAt12Hours` (touches every 30 min, at +12 h +1 ms → null); `demotedToPlayerLosesSession`; `bannedLosesSession`; `rankReloadedEachRequest` (ADMIN → MOD in DB, resolve returns MOD); `storesOnlyHash` (raw token not present in `admin_sessions`). Throttle: `fiveFailuresBlockName`, `fiveFailuresBlockIp`, `blockLiftsAfterOneMinute`, `failuresOlderThanFiveMinutesDontCount`, `successResetsName`.
- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement both classes.** Throttle keys are the canonical name and the IP; keep a deque of failure times per key, block-until per key.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `"Admin: sessions and login throttle"`.

### Task 5: Setup and login

**Files:**
- Create: `central-app/src/main/kotlin/dev/or2/central/admin/AdminAuthService.kt`, `SetupCode.kt`
- Test: `AdminAuthServiceTest.kt`

**Interfaces:**
- Consumes: `AccountRepository` (findByUsername, collisionKeyTaken, insertIfAbsent), `PasswordHasher`, `AccountNameAuthPolicy.canonicalize/collisionKey/validateCanonical`, `AdminSessionService`, `LoginThrottle`, `AdminAuditRepository`, `rightsColumnFor`.
- Produces:
  - `class SetupCode { val value: String; fun matches(input: String): Boolean }` — constant-time, case-insensitive, ignores a missing dash.
  - `sealed interface AuthResult { data class Ok(val principal: AdminPrincipal, val rawToken: String); data class Fail(val status: Int, val message: String) }`
  - `class AdminAuthService(...)`:
    - `fun needsOwner(): Boolean`
    - `fun setup(code: String, username: String, password: String, ip: String?, ua: String?): AuthResult` — one transaction holding `account_lock_owner_setup.sql`; re-checks `owner_count` inside it (→ `Fail(409, "Er is al een eigenaar")`); wrong code → `Fail(403, "Onjuiste setup-code")`; new name → validate like the game (`validateCanonical`, collision key), password min 6 chars, insert with `rightsColumnFor(OWNER, "")`; existing name → password must verify (else `Fail(401, "Onjuiste naam of wachtwoord")`), then update rights to `rightsColumnFor(OWNER, current)`; audit `setup.owner`; creates a session in the same transaction.
    - `fun login(username: String, password: String, ip: String, ua: String?): AuthResult` — throttle → `Fail(429, "Te veel pogingen, probeer het over een minuut opnieuw")`; unknown/bad password/below MOD → `Fail(401, "Onjuiste naam of wachtwoord")` and `recordFailure`; block punishment → `Fail(403, "Dit account is geblokkeerd")`; upgrade hash when `shouldUpgrade`; audit `login`.
  - `fun logSetupCodeIfNeeded(log: Logger)` on `AdminAuthService`, called at startup.

- [ ] **Step 1: Write the failing tests:** `setupCreatesNewOwner`; `setupPromotesExistingAccountWithRightPassword` (keeps `DEV` token); `setupRejectsExistingAccountWithWrongPassword` (rights unchanged); `setupRejectsWrongCode`; `setupAfterOwnerIs409`; `concurrentSetupMakesOneOwner` (two threads behind a `CountDownLatch`, different names → exactly one `Ok`, one `Fail(409)`, `owner_count = 1`); `loginOkForMod`; `loginSameErrorForPlayerUnknownAndWrongPassword` (all three equal `Fail(401, "Onjuiste naam of wachtwoord")`); `loginBlockedWhenBanned`; `loginThrottledAfterFiveFailures`.
- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `"Admin: first-start setup and login"`.

### Task 6: Ktor plumbing and session routes

**Files:**
- Create: `central-app/src/main/kotlin/dev/or2/central/admin/http/AdminRoutes.kt` (installs everything under `/api/admin`), `AdminHttpSupport.kt` (cookie, CSRF check, principal lookup, error helpers)
- Modify: `CentralApplication.kt` — Koin singles for the admin classes; `routing { centralHttpRoutes(...); adminRoutes(get(), ...) }`; call `logSetupCodeIfNeeded` on `ApplicationStarted`; schedule `AdminSessionService.purgeExpired()` every 10 min on the existing scheduler.
- Test: `central-app/src/test/kotlin/dev/or2/central/admin/http/AdminSessionRoutesTest.kt`

**Interfaces:**
- Consumes: Task 4–5 services.
- Produces (for Tasks 7–9):
  - `suspend fun ApplicationCall.requirePrincipal(): AdminPrincipal?` — responds `401 {"error":"Niet ingelogd"}` and returns null when the cookie is missing/invalid.
  - `suspend fun ApplicationCall.requireWrite(): Boolean` — responds `403 {"error":"Ongeldig verzoek"}` and returns false unless content type is JSON and `X-OpenRune-Admin: 1`.
  - `suspend fun ApplicationCall.respondPolicy(result: PolicyResult): Boolean` — responds the Denied status and returns false; true on Allowed.
  - `fun Route.adminRoute(...)` sub-builders added per later task in their own files (`AccountRoutes.kt`, `WorldRoutes.kt`, `RealmRoutes.kt`, `AuditRoutes.kt`).
- Routes: `GET setup` → `{needsOwner}`; `POST setup` `{setupCode, username, password}`; `POST login` `{username, password}`; `POST logout`; `GET me` → `{accountId, username, rank}`. Successful setup/login set the cookie (Global Constraints) with `Max-Age` 12 h.

- [ ] **Step 1: Write the failing `testApplication` tests:** `setupThenMe` (setup with the code from the service → cookie set with `HttpOnly`, `SameSite=Strict`, `Path=/api/admin`; `GET me` returns rank `OWNER`); `meWithoutCookieIs401`; `writeWithoutHeaderIs403` (POST login without `X-OpenRune-Admin`); `logoutKillsSession`; `noSecureFlagOnPlainHttp`.
- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement.** Client IP from `call.request.origin.remoteHost` (already proxy-aware via `XForwardedHeaders` when `trustProxy`).
- [ ] **Step 4: Run all central-app tests, expect PASS.**
- [ ] **Step 5: Commit** — `"Admin: HTTP routes for setup, login and sessions"`.

### Task 7: Account endpoints

**Files:**
- Create: `admin/AccountAdminService.kt`, `admin/http/AccountRoutes.kt`
- Create SQL (port from `openrune-central-admin-web/src/admin/queries.ts`, same semantics): `accounts_page.sql`, `accounts_search_page.sql`, `accounts_count.sql`, `accounts_count_search.sql`, `account_sessions.sql`, `account_characters.sql`, `character_display_name_context.sql`, `display_name_taken_by_other_character.sql`, `display_name_taken_as_other_login.sql`, `character_display_name_apply.sql`, `punishments_for_account.sql`, `punishment_insert.sql`, `punishment_update_status.sql`, `punishment_target_account.sql`
- Test: `AccountAdminServiceTest.kt`, `http/AccountRoutesTest.kt`

**Interfaces:**
- Consumes: `AdminPolicy`, `AdminSessionService.deleteForAccount`, `AdminAuditRepository.insert`, `PasswordHasher`, `DisplayNamePolicy.validateStaffPanelFormat` + `BadWordIndex`.
- Produces: `sealed interface AdminResult<out T> { data class Ok<T>(val value: T); data class Fail(val status: Int, val message: String) }` (in `AdminDtos.kt`, reused by Tasks 8–9), and `AccountAdminService` methods, each taking `actor: AdminPrincipal` first:
  - `list(actor, query: String?, page, pageSize): AdminResult<Page<AccountSummary>>`
  - `detail(actor, accountId): AdminResult<AccountDetail>` (account, characters, sessions, punishments)
  - `changeRank(actor, accountId, to: AdminRank)` — policy with `ownerCount` from `owner_count.sql` read inside a transaction with `FOR UPDATE` on the target account; demotion to PLAYER deletes target sessions; audit `account.rank` `{from,to}`.
  - `resetPassword(actor, accountId, newPassword)` — min 6 chars; deletes target sessions; audit `account.password` (no password in details).
  - `changeDisplayName(actor, accountId, characterId, displayName)` — same checks as the current tab; audit `character.display_name`.
  - `punish(actor, accountId, PunishRequest)` — `scope` account/character (character must belong to account), `kind` in the six kinds, `temp_*` require `expiresAt` in the future, `issued_by` = actor username; ban/locked also deletes target admin sessions; audit `punishment.add`.
  - `setPunishmentStatus(actor, punishmentId, status)` — status in `active/inactive/squashed`; policy against the punished account's rank; audit `punishment.status`.
- Routes per spec API list. `PUT accounts/{id}/rank` body `{rank: "PLAYER"|"MOD"|"ADMIN"|"OWNER"}`.

- [ ] **Step 1: Write the failing tests:** service — `modRankChangeDenied` (403, rights unchanged, no audit row); `adminPromotesPlayerToMod` (rights `MOD`, audit row); `lastOwnerCannotDemoteSelf` (409); `demoteKillsSessions`; `resetPasswordThenOldFails`; `adminCannotResetAdmin`; `modBansPlayerAndRowIsActive`; `modCannotBanMod`; `tempBanNeedsFutureExpiry` (400); `characterOfOtherAccountRejected` (400). Routes — `modPutRankIs403` (through HTTP with a MOD cookie); `searchFindsByName`.
- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `"Admin: account management API"`.

### Task 8: Save view

**Files:**
- Create: `admin/SaveViewService.kt`; SQL `save_character.sql` (x, z, level as plane, run_energy, last_login from `account_characters` where id and account_id match), `save_stats.sql`, `save_inventories.sql` (inv, slot, obj, count from `inventory_objs`)
- Modify: `admin/http/AccountRoutes.kt`
- Test: `SaveViewServiceTest.kt`

**Interfaces:**
- Produces: `SaveViewService.view(actor, accountId, characterId): AdminResult<SaveView>`; `@Serializable data class SaveView(val x: Int, val z: Int, val plane: Int, val runEnergy: Int, val stats: List<StatRow>, val inventories: Map<String, List<SlotRow>>)`; `StatRow(statId, level, xp)` with xp = `fine_xp / 10`; `SlotRow(slot, obj, count)`.
- The save tables live in schema `main`; queries use `main.stats`, `main.inventory_objs`, `main.account_characters`... — first check with `\dt main.*` on the dodian DB which tables moved to `main` and qualify exactly those.

- [ ] **Step 1: Failing test** `readsStatsAndInventory` (insert a character, two stats, one inventory slot; assert values; wrong account id → 404).
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement.** **Step 4: PASS.**
- [ ] **Step 5: Commit** — `"Admin: read-only save view"`.

### Task 9: Worlds, realms and audit endpoints

**Files:**
- Create: `admin/WorldAdminService.kt`, `admin/RealmAdminService.kt`, `admin/http/WorldRoutes.kt`, `RealmRoutes.kt`, `AuditRoutes.kt`
- Create SQL: one file per `WORLD_*`, `REALM*`, `WORLD_REBOOT_*`, `WORLD_BROADCAST_INSERT` constant in `queries.ts`, named in snake case (`world_rename_copy.sql`, ...), plus whatever INSERT/UPDATE the WorldsTab builds inline (read `WorldsTab.tsx`'s `query(` calls and port each).
- Test: `WorldAdminServiceTest.kt`, `RealmAdminServiceTest.kt`

**Interfaces:**
- Every write checks `AdminPolicy.check(actor.rank, EditWorlds)`; reads check `ViewWorlds`; audit read checks `ViewAudit`. Audit actions `world.create|update|delete|rename|whitelist|key|reboot|reboot_cancel|broadcast`, `realm.create|update|delete|rename`.
- Rename (world and realm) runs all `*_RENAME_*` statements in one transaction, in the order the tab runs them today. World key: body `{key: string|null}`, stored as SHA-256 hex like `worldKey.ts`.
- Routes: `GET/POST worlds`, `PUT/DELETE worlds/{id}`, `POST worlds/{id}/rename {newId}`, `GET/POST/DELETE worlds/{id}/whitelist[/{name}]`, `PUT worlds/{id}/key`, `GET/POST worlds/{id}/reboots`, `DELETE reboots/{id}`, `POST worlds/{id}/broadcast {message}`; `GET/POST realms`, `PUT/DELETE realms/{id}`, `POST realms/{id}/rename {newId}`; `GET audit`.

- [ ] **Step 1: Failing tests:** `modCannotCreateWorld` (403); `adminRenamesWorldMovesCharacters`; `deleteRealmWithWorldsIs409`; `worldKeyStoredAsHash`; `auditPageNewestFirst`.
- [ ] **Step 2: FAIL.** **Step 3: Implement.** **Step 4: PASS** (whole `:central-app:test`).
- [ ] **Step 5: Commit** — `"Admin: worlds, realms and audit API"`.

### Task 10: Admin web on the API

**Files:**
- Create: `openrune-central-admin-web/src/adminApi.ts`, `src/auth/SetupScreen.tsx`, `src/auth/LoginScreen.tsx`, `src/admin/AuditTab.tsx`, `src/admin/SaveBlock.tsx`
- Modify: `src/App.tsx`, `src/admin/AdminShell.tsx`, `AccountsTab.tsx`, `WorldsTab.tsx`, `RealmsTab.tsx`, `vite.config.ts` (dev proxy `/api` → `http://127.0.0.1:8080`)
- Delete: `src/bridgeClient.ts`, `src/admin/queries.ts`, `scripts/pg-bridge.mjs`; drop `pg`, `ws`, `concurrently` and the `pg-bridge` script from `package.json`; `dev` script becomes `vite`.

**Interfaces:**
- `adminApi.ts`: `api<T>(method, path, body?)` — `credentials: "same-origin"`, on writes sets `Content-Type: application/json` and `X-OpenRune-Admin: 1`, throws `ApiError(status, message)`; typed wrappers mirroring Tasks 6–9 routes; `type Rank = "PLAYER"|"MOD"|"ADMIN"|"OWNER"`.
- `App.tsx` flow: `GET setup` → `SetupScreen` (code, name, password twice) when `needsOwner`; else `GET me` → `LoginScreen` on 401; else the tabs with name, rank and "Uitloggen" top right. Any 401 later returns to the login screen.
- Tabs keep layout; buttons the rank cannot use are hidden (rank, password, display name: ADMIN+; world/realm edits: ADMIN+; Logboek tab: ADMIN+).
- Account detail shows `SaveBlock` per character (position, stats table, inventory/equipment/bank lists).

- [ ] **Step 1:** `npm run build` passes with `tsc` strict, no reference to `bridge`/`pg` left (`grep -ri "bridge\|from \"pg\"" src` is empty).
- [ ] **Step 2:** Local smoke: run Central from the IDE build against embedded Postgres (`devWorld.autoCreate`), `npm run vite`, walk setup → login → each tab in Chrome.
- [ ] **Step 3: Commit** — `"Admin web: use the Central admin API instead of the pg-bridge"`.

### Task 11: Docker image

**Files:**
- Modify: `openrune-central-admin-web/Dockerfile` (runtime: nginx only, no node, no scripts), `docker/nginx.conf` (`location = /` → 302 `/admin/`; `/api/` → `proxy_pass ${CENTRAL_URL}` with `X-Forwarded-For`/`-Proto` headers; drop `/bridge`), `docker/entrypoint.sh` (`envsubst '$CENTRAL_URL'` into the conf, default `http://dodian-central:8080`, then `exec nginx`), README section "Admin website in Docker".

- [ ] **Step 1:** `docker build` on 10.0.0.46 from `git archive` succeeds; `curl -I http://10.0.0.46:8071/` → 302 `/admin/`; `curl http://10.0.0.46:8071/api/admin/setup` → JSON.
- [ ] **Step 2: Commit** — `"Admin web: nginx proxies /api to Central, bridge removed"`.

### Task 12: Deploy and acceptance on dodian

- [ ] Build the jar (`:central-app:shadowJar`, JDK 21), `scp` to `/mnt/user/appdata/dodian-central/`, `docker compose up -d --force-recreate dodian-central dodian-admin-web`; Central log shows `Flyway applied 1 migration(s)` and `Admin setup code: ...`.
- [ ] Central's `http.trustProxy: true` in `central-config.yaml` so client IPs come from nginx.
- [ ] Manual test plan (spec): setup with the code making `claudetest` owner (existing account, right password) → game login still works and the account is administrator in game; make `claudetest2` moderator; log in as `claudetest2`: rank buttons hidden and `curl` PUT rank → 403; as owner, ban `claudetest2` while it is logged in to the game → kicked, then lift the ban; Logboek shows every action.
- [ ] Game server still starts against the DB with V30 present (older central-common lib ignores the future migration).

### Task 13: Docs

- [ ] Fork `README.md`: admin panel section (first start, setup code, ranks); remove pg-bridge instructions. Commit `"Docs: admin panel with Central logins"`.
- [ ] open-dodian `docs/dodian-roadmap.md` chapter 5: admin panel via Central, setup done, bridge gone; plus the separate open item for the multi-world logout/save race (`PlayerLogoutProcessor` notifies Central before the save). Commit `"Docs: admin panel and multi-world logout race"`.
