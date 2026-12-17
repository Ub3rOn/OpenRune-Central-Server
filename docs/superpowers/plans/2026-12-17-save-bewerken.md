# Save Viewing And Editing — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Owners edit inventory slots and skill XP of offline characters from the admin panel, safely: a `save_version` counter stops any older game-server save from overwriting an edit, and logout presence is cleared only after the final save (TD13).

**Architecture:** Two repos.
- **Central** (`Ub3rOn-Central-Server`):
  - A Flyway migration adds `save_version` to every `character_progress` table.
  - A new `SaveEditService` changes `inventory_objs`/`stats` in one locked transaction. It checks presence, the expected old value and the item catalog, bumps `save_version` and writes an audit row.
  - The catalog is a JSON file exported from the game cache and loaded at startup.
  - The panel polls the account every 5 s and greys out editing while the character is online.
- **Game server** (`open-dodian`):
  - It remembers each character's `save_version` at login.
  - It saves only while the database version still matches, and treats a mismatch as a new `StaleSave` failure that logs the player out without saving.
  - It finalizes the Central session after the final save instead of before.
  - A new `or-cache` task writes the catalog.

**Tech Stack:** Kotlin 2.1, Ktor 3.1.1, Flyway, PostgreSQL JDBC, zonky embedded-postgres, JUnit 5; React 19 + Vite + TypeScript; game server Kotlin/Gradle with `OpenRuneSql` SQL resources.

**Spec:** `docs/superpowers/specs/2026-12-17-save-bewerken-design.md`

## Global Constraints

- Build both repos with JDK 21: `JAVA_HOME=~/.jdks/temurin-21.0.9`.
- **Central:**
  - Run `:central-app:test` only; `central-common`'s RightsTest was already broken before this work.
  - All SQL lives in `.sql` files: Central admin SQL in `central-common/src/main/resources/sql/central/admin/`, read with `conn.statement/queryList/queryOne/update(name, ...)` (`AdminJdbc.kt`). No SQL strings in Kotlin.
- **Game server SQL:**
  - The game server reads SQL from the `dev.or2:central-common` jar on its classpath. It does not use this repo's sources.
  - New game-server SQL therefore goes in new files under `open-dodian/api/account/src/main/resources/sql/game/character/`.
  - Those files get names that do not exist in central-common, e.g. `character_progress_save_versioned_set_presence.sql`.
  - Never edit the existing `game/character/*.sql` files in Central for this feature.
- **Owner only:** editing and kicking need rank OWNER (`AdminAction.EditSave`, `AdminAction.KickPlayer`). Viewing stays `ViewAccounts` (MOD+).
- **Scope:** only schema `main` is shown and edited.
- **XP and levels:**
  - XP is stored as `fine_xp = xp * 10`.
  - Allowed XP is 0..200_000_000.
  - The level is the OSRS level for that XP, from 1 to 99.
  - Hitpoints gets no special minimum: 1154 XP gives level 10, as in game.
  - `vis_level` is set equal to `base_level`.
- **Slot rules:**
  - The obj must be in the catalog, and the count is 1..2_147_483_647.
  - A non-stackable obj has count 1 in every inv except `inv.bank`.
  - The same stackable obj is never in two slots of one inv.
  - The slot is below the inv size from the catalog.
- **`vars`:** a count-only change keeps `vars`; a different obj gets `vars = 0`.
- **Errors:** `409 "Player is online"`, `409 "Save changed, reload"`, `400` for rule violations, `503 "Item catalog not loaded"` when editing without a catalog.
- **Audit:**
  - `save.slot` with details `{characterId, inv, slot, before:{obj,count}|null, after:{obj,count}|null}`;
  - `save.xp` with details `{characterId, statId, beforeXp, afterXp, beforeLevel, afterLevel}`;
  - `account.kick` with details `{characterId}`.
- **Code and commits:** code, comments and commit messages are in English. Commit messages end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Push only with the owner's approval.
- **Never commit:** never commit `open-dodian/.data/gamevals/*.rscm`.

## Review Focus

1. **Edit during logout:** an edit made while a final save is still queued. The save must be refused (version mismatch) and the edit kept. Covered by a game-server test in Task 6.
2. **World link drops:** Central clears presence while players are still online. Their next autosave must fail as `StaleSave` and log them out without saving. Task 6 test.
3. **Two owners edit the same slot:** the second edit gets `409 "Save changed, reload"` and changes nothing. Task 3 test.
4. **Stackable obj added to an inv that already holds it:** the count is added to the existing slot, capped at `Int.MAX_VALUE`, and no second slot is created. Task 3 tests.
5. **Inv with no `inventories` row yet** (for example the first item in a looting bag): the parent row is created. Task 3 test.

---

### Task 1: `save_version` column (Central)

**Files:**
- Create: `central-common/src/main/resources/db/migration/V32__save_version.sql`
- Test: `central-app/src/test/kotlin/dev/or2/central/admin/AdminMigrationTest.kt` (extend)

**Interfaces:**
- Produces: column `save_version BIGINT NOT NULL DEFAULT 0` on every `<schema>.character_progress` that exists at migration time (read V28 first to see which schemas are created; if schemas for other world types are made at runtime, also find where they are created and make sure they get the column).

- [ ] **Step 1:** Write test `saveVersionColumnExists` in `AdminMigrationTest`: after migration, `SELECT save_version FROM main.character_progress LIMIT 0` succeeds. Also insert a progress row without `save_version` and assert it reads `0`.
- [ ] **Step 2:** Run `./gradlew :central-app:test --tests "*AdminMigrationTest*"`. Expected: FAIL, column does not exist.
- [ ] **Step 3:** Write V32 as a `DO $$ ... $$` block. It loops over `information_schema.tables WHERE table_name = 'character_progress'` and runs `ALTER TABLE %I.character_progress ADD COLUMN IF NOT EXISTS save_version BIGINT NOT NULL DEFAULT 0` per schema.
- [ ] **Step 4:** Run the same test. Expected: PASS. Then run the full `:central-app:test`. Expected: all green.
- [ ] **Step 5:** Commit `Central: save_version on character progress`.

### Task 2: Item catalog (Central)

**Files:**
- Create: `central-app/src/main/kotlin/dev/or2/central/admin/SaveCatalog.kt`
- Modify: `CentralConfig.kt` (new key `admin.saveCatalogPath`, default `save-catalog.json`), `AdminRoutes.kt` (build the catalog once; new route)
- Test: `central-app/src/test/kotlin/dev/or2/central/admin/SaveCatalogTest.kt`

**Interfaces:**
- Produces:
  - `@Serializable data class CatalogObj(val name: String, val label: String, val stackable: Boolean)`
  - `@Serializable data class CatalogInv(val name: String, val size: Int, val stackAll: Boolean)`
  - `@Serializable data class CatalogStat(val id: Int, val name: String)`
  - `@Serializable data class SaveCatalogFile(val objs: List<CatalogObj>, val invs: List<CatalogInv>, val stats: List<CatalogStat>)`. This is the exact JSON Task 7 writes.
  - `class SaveCatalog(file: SaveCatalogFile)` with:
    - `fun obj(name: String): CatalogObj?`
    - `fun inv(name: String): CatalogInv?`
    - `fun stat(id: Int): CatalogStat?`
    - `fun search(query: String, limit: Int = 20): List<CatalogObj>`. It matches case-insensitively on `name` without the `obj.` prefix and on `label`; prefix matches come first.
  - `fun loadSaveCatalog(path: Path): SaveCatalog?`. It returns null and logs one warning when the file is missing or unreadable.
  - Route `GET /api/admin/save-catalog/objs?q=` (MOD+), which returns `List<CatalogObj>`.
  - Route `GET /api/admin/save-catalog/meta` (MOD+), which returns `{loaded: Boolean, invs, stats}`.

- [ ] **Step 1:** Write tests:
  - `searchFindsPrefixBeforeContains`: the catalog has `obj.rune_scimitar` and `obj.adamant_rune_thing`; query `rune` → the scimitar comes first.
  - `missingFileGivesNull`.
  - `parsesExportFormat`: a JSON string → `obj("obj.coins")!!.stackable == true`.
- [ ] **Step 2:** Run `./gradlew :central-app:test --tests "*SaveCatalogTest*"`. Expected: FAIL (does not compile).
- [ ] **Step 3:** Implement the catalog, the config key and both routes. The routes use the existing `staff(deps)` helper and answer `loaded=false` and an empty list when the catalog is null.
- [ ] **Step 4:** Run the test. Expected: PASS. Run the full suite. Expected: green.
- [ ] **Step 5:** Commit `Central: item catalog for save editing`.

### Task 3: Save edit service (Central)

**Files:**
- Create: `central-app/src/main/kotlin/dev/or2/central/admin/SaveEditService.kt`, `central-app/src/main/kotlin/dev/or2/central/admin/XpTable.kt`
- Create SQL in `central/admin/`:
  - `save_lock_progress.sql`: `SELECT save_version, online_central_world_id FROM main.character_progress WHERE character_id = ? FOR UPDATE`
  - `save_session_exists.sql`: any row in `sessions` for the character, or for the account with `character_id IS NULL`
  - `save_slot_get.sql`
  - `save_slot_upsert.sql`
  - `save_slot_delete.sql`
  - `save_inv_ensure.sql`: `INSERT INTO main.inventories ... ON CONFLICT DO NOTHING`
  - `save_inv_find_obj.sql`
  - `save_stat_get.sql`
  - `save_stat_upsert.sql`
  - `save_version_bump.sql`
- Modify: `AdminPolicy.kt` (`EditSave`, `KickPlayer` → OWNER), `AdminPolicyTest.kt`
- Test: `central-app/src/test/kotlin/dev/or2/central/admin/SaveEditServiceTest.kt`, `XpTableTest.kt`

**Interfaces:**
- Consumes: `SaveCatalog` (Task 2), `save_version` (Task 1).
- Produces:
  - `object XpTable { fun levelForXp(xp: Int): Int }`
  - `@Serializable data class SlotValue(val obj: String, val count: Int)`
  - `@Serializable data class SlotEdit(val inv: String, val slot: Int?, val expected: SlotValue?, val value: SlotValue?)`.
    - `slot == null` means "add": the first free slot, or merge into an existing stack.
    - `value == null` means "clear the slot".
    - `expected` is what the panel showed; it is null for add and for an empty slot.
  - `@Serializable data class XpEdit(val statId: Int, val expectedXp: Int, val xp: Int)`
  - `class SaveEditService(dataSource: DataSource, catalog: () -> SaveCatalog?, audit: AdminAuditRepository)` with:
    - `fun editSlot(actor: AdminPrincipal, accountId: Long, characterId: Long, edit: SlotEdit): AdminResult<Unit>`
    - `fun setXp(actor: AdminPrincipal, accountId: Long, characterId: Long, edit: XpEdit): AdminResult<Unit>`

**Transaction order (both methods):**
1. Policy check.
2. `character_belongs_to_account`, else 404.
3. `save_lock_progress`; no row gives 404 "Character has no save".
4. Online (`online_central_world_id` not null, or a session exists) gives 409 "Player is online".
5. Read the current value and compare it with `expected`, else 409 "Save changed, reload".
6. Validate against the catalog.
7. Write.
8. `save_version_bump`.
9. Audit.

All of this runs in `inAdminTransaction`.

- [ ] **Step 1:** Write `XpTableTest`: `levelForXp(0) == 1`, `levelForXp(83) == 2`, `levelForXp(82) == 1`, `levelForXp(1154) == 10`, `levelForXp(13_034_431) == 99`, `levelForXp(200_000_000) == 99`.
- [ ] **Step 2:** Write `SaveEditServiceTest`. Use `AdminTestDb` as `SaveViewServiceTest` does, plus a catalog built in the test with:
  - objs: `obj.abyssal_whip` (not stackable), `obj.coins` (stackable);
  - invs: `inv.inv` (28), `inv.bank` (1410, stackAll), `inv.looting_bag` (28);
  - stat 0 Attack.

  Tests:
  - `ownerSetsSlotAndBumpsVersion`: the save_version goes from 0 to 1, the slot holds whip × 1, and the audit has `save.slot`.
  - `adminCannotEdit` → 403.
  - `onlineByPresenceIsRefused`: `online_central_world_id = 255` → 409 and no change.
  - `onlineBySessionIsRefused`: a `sessions` row for the account → 409.
  - `staleExpectedIsRefused`: expected whip but the slot is empty → 409 "Save changed, reload".
  - `unknownObjIs400`.
  - `nonStackableCountAboveOneIs400InInventory`.
  - `nonStackableCountAboveOneAllowedInBank`.
  - `slotOutOfRangeIs400`: slot 28 in `inv.inv`.
  - `addStackableMergesIntoExistingSlot`: coins 100 in slot 5, add coins 50 → slot 5 holds 150 and there is no other coins slot.
  - `addStackableCapsAtIntMax`: coins `Int.MAX_VALUE - 1`, add 5 → 400 "Stack would overflow" and no change.
  - `addUsesFirstFreeSlot`: slots 0 and 1 full → the item goes to slot 2.
  - `addToFullInvIs400`.
  - `addCreatesMissingInventoryRow`: looting bag without an `inventories` row.
  - `countOnlyChangeKeepsVars`: vars 7, count 1 → 2 for a stackable → vars stays 7.
  - `objChangeResetsVars`.
  - `clearSlotDeletesRow`.
  - `setXpWritesFineXpAndLevels`: 1154 XP → fine_xp 11540, base and vis 10, audit `save.xp`.
  - `xpAbove200mIs400`.
  - `characterWithoutProgressIs404`.

  Every item test also asserts that the total count of each obj across all slots of that character is exactly what the edit intends.
- [ ] **Step 3:** Run `./gradlew :central-app:test --tests "*SaveEditServiceTest*" --tests "*XpTableTest*"`. Expected: FAIL (does not compile).
- [ ] **Step 4:** Implement `XpTable`. Use the OSRS formula: `points += floor(lvl + 300 * 2^(lvl/7))`, and `xpForLevel(l) = floor(points/4)`, cumulative for levels 1..99. Implement `SaveEditService` and the SQL files, and add the two policy actions with `AdminPolicyTest` cases.
- [ ] **Step 5:** Run the tests. Expected: PASS. Run the full suite. Expected: green.
- [ ] **Step 6:** Commit `Central: owner can edit inventory slots and XP of offline characters`.

### Task 4: Routes and kick (Central)

**Files:**
- Modify: `AccountRoutes.kt`, `AdminRoutes.kt` (wire `SaveEditService`), `AccountAdminService.kt` (`kick`)
- Create: `central/admin/kick_notify.sql` (`SELECT pg_notify('punishment_kick_events', json_build_object('account_id', ?, 'character_id', ?)::text)`)
- Test: `central-app/src/test/kotlin/dev/or2/central/admin/http/` (extend the existing route test that covers account routes)

**Interfaces:**
- Consumes: `SaveEditService` (Task 3).
- Produces:
  - `PUT /api/admin/accounts/{id}/characters/{cid}/save/slot` with body `SlotEdit`.
  - `PUT /api/admin/accounts/{id}/characters/{cid}/save/xp` with body `XpEdit`.
  - `POST /api/admin/accounts/{id}/characters/{cid}/kick`.
  - All three answer `{}` on success.
  - `fun kick(actor, accountId: Long, characterId: Long): AdminResult<Unit>`. It needs `KickPlayer` and writes the audit `account.kick`.

- [ ] **Step 1:** Write route tests:
  - `slotEditRouteRequiresOwner`: MOD gets 403.
  - `slotEditRouteSaves`: the owner gets 200 and the db changes.
  - `kickRouteAudits`: the owner gets 200 and an `account.kick` row exists.
  - `editWithoutCatalogIs503`.
- [ ] **Step 2:** Run them. Expected: FAIL.
- [ ] **Step 3:** Implement. Ids go through the existing `intIdParam`/long id helpers, and bodies through the existing JSON receive helper.
- [ ] **Step 4:** Run them. Expected: PASS, and the full suite green.
- [ ] **Step 5:** Commit `Central: save edit and kick routes`.

### Task 5: Panel UI (Central admin web)

**Files:**
- Modify: `openrune-central-admin-web/src/adminApi.ts`, `src/admin/SaveBlock.tsx`, `src/admin/AccountsTab.tsx`
- Create: `src/admin/ItemPicker.tsx`

**Interfaces:**
- Consumes: the routes from Tasks 2 and 4.
- Produces, in `adminApi`:
  - `editSlot(accountId, characterId, edit)`
  - `setXp(accountId, characterId, edit)`
  - `kick(accountId, characterId)`
  - `catalogMeta()`
  - `searchObjs(q)`

**Behaviour:**
- **Polling:** while an account is open, `AccountsTab` re-fetches the account detail every 5 s, which includes `onlineWorldId` per character.
- **Online status:** the character table shows a green dot with "Online on world N", or a grey "Offline".
- **SaveBlock:**
  - Gets an `editable` flag: true when the user is OWNER, the catalog is loaded and the character is offline.
  - When the character is online, it shows "Player is online on world N. Editing is possible after logout." and, for owners, a **Kick from game** button with a confirm dialog.
  - When the catalog is missing, it shows "Item catalog not loaded; editing is off."
  - Inventories are shown per inv with the label from the catalog (fallback: the raw name). Each slot shows `label × count`.
- **Editing (when editable):**
  - Per slot: **Edit** (an `ItemPicker` plus a count field) and **Clear**.
  - Per inv: **Add item**.
  - Per skill: an XP field with a **Set** button.
  - Every action sends the `expected` value it displayed, then reloads the save.
  - A `409` shows its message and reloads.
- **ItemPicker:** a debounced (250 ms) search box that calls `searchObjs` and lists up to 20 results as `label (obj.name)`.
- All text is in English and dates use `en-GB`, as in the rest of the panel.

- [ ] **Step 1:** Implement.
- [ ] **Step 2:** Run `npm run build` in `openrune-central-admin-web`. Expected: success, no type errors.
- [ ] **Step 3:** Commit `Admin web: live online status, kick and save editing`.

### Task 6: Versioned saves and StaleSave (game server, open-dodian)

**Files:**
- Create in `api/account/src/main/resources/sql/game/character/`:
  - `character_progress_select_save_version.sql`
  - `character_progress_save_versioned_set_presence.sql`
  - `character_progress_save_versioned_clear_presence.sql`

  The two save files are copies of the existing set/clear presence updates, plus `save_version = save_version + 1` and `AND save_version = ?`.
- Create: `api/account/src/main/kotlin/org/rsmod/api/account/saver/SaveVersions.kt`. It is a `@Singleton` with a `ConcurrentHashMap<Int, Long>` keyed by characterId, and the functions `remember(characterId, version)`, `expected(characterId): Long?` and `forget(characterId)`.
- Create: `StaleSaveException` in the same package.
- Modify:
  - `CharacterAccountRepository.kt`: `save` uses the versioned SQL. When 0 rows are updated, it throws `StaleSaveException`. The repository records the new version in `SaveVersions` only after the transaction commits. If a callback after commit is awkward, return the new version from `save` and record it in `AccountSavingService` after `withSchemaTransaction` returns.
  - The login load path (find where `characters_select_metadata_by_login` or progress is read for a character): read `save_version` with the new select and call `remember`.
  - `AccountSavingService.kt`: catch `StaleSaveException`, do not retry, and invoke the callback with the new `AccountSaveResponse.StaleSave(player)`.
  - `AccountSaveResponse.kt`: add `StaleSave : Failure()`.
  - `PlayerAutosaveOrchestrator.kt`: on `StaleSave`, log a warning, set `player.persistenceSuspended = true` and request a logout. Use the same mechanism a server kick uses.
  - `AccountRegistry.queueSaveResponse`: `StaleSave` proceeds to logout with no backup. On every logout response, call `SaveVersions.forget`.
  - `WorldTypeSwitchService.kt`: treat `StaleSave` like any other non-success.
- Test: `api/account/src/test/kotlin/org/rsmod/api/account/AccountSaveCoherenceTest.kt` (extend; it already records SQL per attempt) or a new `SaveVersionTest.kt` beside it.

**Interfaces:**
- Consumes: the column from Task 1. The game server's database must have run Central's V32 before this deploys.
- Produces:
  - `AccountSaveResponse.StaleSave`.
  - Saves never overwrite a newer `save_version`.

- [ ] **Step 1:** Write tests:
  - `saveIncrementsVersion`: a save with expected 3 → the db holds 4 and `SaveVersions.expected` is 4.
  - `staleSaveIsRefusedAndNotRetried`: the db holds 5 and expected is 4 → `StaleSave` callback, one attempt only, and progress, inventory and stats rows unchanged.
  - `staleAutosaveSuspendsPersistenceAndLogsOut`.
  - `loginRemembersVersion`.
- [ ] **Step 2:** Run `./gradlew :api:account:test`. Expected: the new tests FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run `./gradlew :api:account:test`. Expected: green. Also run `./gradlew :api:registry:test :api:game-process:test` (or the module names that exist) and check they are green.
- [ ] **Step 5:** Commit in open-dodian: `Game: versioned saves; a save older than an admin edit is refused`.

### Task 7: Finalize the Central session after the final save (TD13, open-dodian)

**Files:**
- Modify:
  - `api/net/src/main/kotlin/org/rsmod/api/net/rsprot/NetworkScript.kt`: move `notifyCentralLogout`, the `clearOnlineSession` call and `notifyLogout`, from the `SessionStateEvent.Logout` handler to a new event published after the final save.
  - `api/registry/.../AccountRegistry.kt`: in `handleLogout`, before `playerRegistry.del`, publish the new event. It runs for every save response.
  - The `SessionStateEvent` file: add `LogoutSaved(player)`.
- Modify: `docs/agent-tasks/BUGS_TODO.md` (TD13 ✅)
- Test: a test in `api/registry` (or wherever `AccountRegistry` has tests) that `LogoutSaved` is published only after the save callback, and only once.

**Interfaces:**
- Consumes: `AccountSaveResponse` from Task 6.
- Produces: event `SessionStateEvent.LogoutSaved`. Central's session and `online_central_world_id` are cleared only after the final save is committed.

- [ ] **Step 1:** Write the test `logoutSavedFiresAfterSaveCallback`.
- [ ] **Step 2:** Run it. Expected: FAIL.
- [ ] **Step 3:** Implement. Keep `SessionStateEvent.Logout` for its other listeners.
- [ ] **Step 4:** Run the module tests. Expected: green.
- [ ] **Step 5:** Commit `Game: tell Central about a logout only after the final save (TD13)`.

### Task 8: Catalog export (open-dodian or-cache)

**Files:**
- Modify: `or-cache/build.gradle.kts`, which registers `exportSaveCatalog` like `dumpSeqs`, with args `EXPORT_SAVE_CATALOG <outputPath>` and a default of `build/reports/save-catalog.json`.
- Modify: `or-cache/src/main/kotlin/dev/openrune/CacheTools.kt` (dispatch).
- Create: `or-cache/src/main/kotlin/dev/openrune/tools/SaveCatalogExport.kt`.

**Interfaces:**
- Produces: JSON exactly in the shape of `SaveCatalogFile` (Task 2), built as follows.
  - `objs`: every obj with a gameval name: `name = "obj.<gameval>"`, `label` = the cache name, `stackable` = the cache stackable flag (noted variants count as stackable).
  - `invs`: every inv whose scope is persistent, with its cache size; `stackAll` is true for `inv.bank`.
  - `stats`: every stat id with its display name.

- [ ] **Step 1:** Implement the export.
- [ ] **Step 2:** Close the game client, then run `./gradlew :or-cache:exportSaveCatalog`. Expected: the file exists. Then check it:
  - `obj.coins` has `"stackable":true` and `obj.abyssal_whip` has `false`;
  - `inv.inv` has size 28 and `inv.bank` has `stackAll` true;
  - stat 0 is Attack.
- [ ] **Step 3:** Commit `Tools: export the save catalog for Central`.

## Deploy And Verify

Order matters: Central V32 first, then the game server, then the catalog.

- [ ] **Central:**
  1. Run `:central-app:shadowJar` and `npm run build`.
  2. Copy the jar to `/mnt/user/appdata/dodian-central/openrune-central-server.jar`.
  3. Tar the web `src` into `/mnt/user/appdata/dodian-admin-web`.
  4. Run `docker compose up -d --build dodian-admin-web` and `docker restart dodian-central`.
  5. Expected: the log shows `Flyway applied 1 migration(s)` and `online`.
- [ ] **Game server:** restart it (stop only the process you started). Expected: `Server ready`. Log in once and check in the DB that `save_version` rises after an autosave.
- [ ] **Catalog:** copy `save-catalog.json` next to the Central jar, set `admin.saveCatalogPath` in `central-config.yaml` to the container path, and restart Central. Expected: `GET /api/admin/save-catalog/meta` gives `loaded: true`.
- [ ] **Browser walk-through as owner:**
  1. Confirm the character shows Online and editing is greyed out.
  2. Kick yourself.
  3. Within 5 s the character is offline and editing turns on.
  4. Add coins, change the count, clear it, and set Attack XP.
  5. Log in and see the items and level in game.
  6. Check that the audit log has the rows.
- [ ] **Stale-save check:** with the player online, set `save_version` higher in the DB and wait for an autosave. The player is logged out, and the edit is still in the DB.
