package dev.or2.central.highscores

import dev.or2.central.account.AccountNameAuthPolicy
import dev.or2.central.admin.SaveSchema
import dev.or2.central.config.HighscoresConfig
import dev.or2.sql.OpenRuneSql
import java.sql.Connection
import java.time.Instant
import javax.sql.DataSource

data class Skill(val id: Int, val key: String, val name: String) {
    val isCombat: Boolean get() = id in Highscores.COMBAT_IDS
}

enum class Mode(val key: String) {
    NORMAL("normal"),
    SKILLER("skiller"),
}

data class Ranked(val rank: Int, val characterId: Int, val name: String, val level: Int, val xp: Long)

class Board(val rows: List<Ranked>) {
    private val byCharacter = rows.associateBy { it.characterId }

    fun of(characterId: Int): Ranked? = byCharacter[characterId]
}

data class Stat(val level: Int, val fineXp: Long)

class Player(
    val characterId: Int,
    val name: String,
    val createdAt: Long,
    private val stats: Map<Int, Stat>,
) {
    /** A skill the save has no row for is untrained. */
    fun stat(skillId: Int): Stat = stats[skillId] ?: Highscores.untrained(skillId)

    val skiller: Boolean = Highscores.COMBAT_IDS.all { stat(it).level == Highscores.untrained(it).level }
}

class RealmHighscores(
    val id: Int,
    val name: String,
    val players: List<Player>,
    private val boards: Map<Pair<Mode, String>, Board>,
) {
    fun board(mode: Mode, key: String): Board? = boards[mode to key]

    fun find(name: String): Player? {
        val canonical = AccountNameAuthPolicy.canonicalize(name.replace('_', ' ').trim())
        val key = AccountNameAuthPolicy.collisionKey(canonical)
        if (key.isEmpty()) return null
        return players.firstOrNull { it.name.equals(canonical, ignoreCase = true) }
            ?: players.firstOrNull { AccountNameAuthPolicy.collisionKey(it.name) == key }
    }
}

/** [realms] is in display order and only holds realms with at least one listed character. */
class Snapshot(val generatedAt: String, val realms: Map<Int, RealmHighscores>)

object Highscores {
    const val OVERALL = "overall"
    private const val HITPOINTS = 3
    private const val HITPOINTS_START_LEVEL = 10
    private const val HITPOINTS_START_FINE_XP = 11_540L
    val COMBAT_IDS = 0..6

    val SKILLS: List<Skill> =
        listOf(
            "attack", "defence", "strength", "hitpoints", "ranged", "prayer", "magic", "cooking",
            "woodcutting", "fletching", "fishing", "firemaking", "crafting", "smithing", "mining",
            "herblore", "agility", "thieving", "slayer", "farming", "runecrafting", "hunter",
            "construction", "sailing",
        ).mapIndexed { id, key ->
            val name = if (key == "runecrafting") "Runecraft" else key.replaceFirstChar { it.uppercase() }
            Skill(id, key, name)
        }

    fun untrained(skillId: Int): Stat =
        if (skillId == HITPOINTS) Stat(HITPOINTS_START_LEVEL, HITPOINTS_START_FINE_XP) else Stat(1, 0)
}

/** Ranks every realm in memory; requests are answered from the last [refresh]. */
class HighscoreService(
    private val dataSource: DataSource,
    private val config: HighscoresConfig,
) {
    val skills: List<Skill> =
        config.skills.map { key ->
            requireNotNull(Highscores.SKILLS.firstOrNull { it.key == key }) { "Unknown skill in highscores.skills: $key" }
        }
    val defaultRealm: Int get() = config.defaultRealm

    private val excludedRights = config.excludeRights.map { it.trim().uppercase() }.toSet()

    @Volatile
    private var current: Snapshot? = null

    fun snapshot(): Snapshot = current ?: synchronized(this) { current ?: refresh() }

    @Synchronized
    fun refresh(): Snapshot =
        dataSource.connection.use { conn -> build(conn) }.also { current = it }

    private data class RealmRow(val id: Int, val name: String, val schema: String)

    private class PlayerBuilder(val characterId: Int, val name: String, val createdAt: Long) {
        val stats = HashMap<Int, Stat>()
    }

    private fun build(conn: Connection): Snapshot {
        val realms =
            conn.prepareStatement(OpenRuneSql.text("central/highscores/realms.sql")).use { ps ->
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            val schema = SaveSchema.of(rs.getString("save_prefix"), "main").name
                            add(RealmRow(rs.getInt("realm_id"), rs.getString("name"), schema))
                        }
                    }
                }
            }
        val players = HashMap<String, HashMap<Int, PlayerBuilder>>()
        conn.prepareStatement(OpenRuneSql.text("central/highscores/stats.sql")).use { ps ->
            ps.setArray(1, conn.createArrayOf("text", realms.map { it.schema }.toTypedArray()))
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    if (isExcluded(rs.getString("rights"))) continue
                    val characterId = rs.getInt("character_id")
                    val player =
                        players.getOrPut(rs.getString("world_type")) { HashMap() }.getOrPut(characterId) {
                            PlayerBuilder(characterId, rs.getString("display_name"), rs.getTimestamp("created_at")?.time ?: 0L)
                        }
                    player.stats[rs.getInt("stat_id")] = Stat(rs.getInt("base_level"), rs.getLong("fine_xp"))
                }
            }
        }
        val ranked =
            realms
                .sortedWith(compareBy({ it.id != config.defaultRealm }, { it.id }))
                .mapNotNull { realm ->
                    val listed = players[realm.schema] ?: return@mapNotNull null
                    realmHighscores(realm, listed.values.map { Player(it.characterId, it.name, it.createdAt, it.stats) })
                }
        return Snapshot(Instant.now().toString(), ranked.associateBy { it.id })
    }

    private fun isExcluded(rights: String?): Boolean =
        rights.orEmpty().split(',').any { it.trim().uppercase() in excludedRights }

    private fun realmHighscores(realm: RealmRow, players: List<Player>): RealmHighscores {
        val boards = HashMap<Pair<Mode, String>, Board>()
        for (mode in Mode.entries) {
            val eligible = if (mode == Mode.SKILLER) players.filter { it.skiller } else players
            boards[mode to Highscores.OVERALL] = overall(eligible)
            for (skill in skills) {
                if (mode == Mode.SKILLER && skill.isCombat) continue
                boards[mode to skill.key] = skillBoard(eligible, skill)
            }
        }
        return RealmHighscores(realm.id, realm.name, players, boards)
    }

    private fun overall(players: List<Player>): Board {
        data class Total(val player: Player, val level: Int, val fineXp: Long)
        val totals =
            players.map { player ->
                val stats = skills.map { player.stat(it.id) }
                Total(player, stats.sumOf { it.level }, stats.sumOf { it.fineXp })
            }
        val order =
            compareByDescending<Total> { it.level }
                .thenByDescending { it.fineXp }
                .thenBy { it.player.createdAt }
                .thenBy { it.player.characterId }
        return Board(
            totals.sortedWith(order).mapIndexed { index, total ->
                Ranked(index + 1, total.player.characterId, total.player.name, total.level, total.fineXp / 10)
            },
        )
    }

    private fun skillBoard(players: List<Player>, skill: Skill): Board {
        val start = Highscores.untrained(skill.id).fineXp
        val order =
            compareByDescending<Player> { it.stat(skill.id).fineXp }
                .thenBy { it.createdAt }
                .thenBy { it.characterId }
        return Board(
            players.filter { it.stat(skill.id).fineXp > start }.sortedWith(order).mapIndexed { index, player ->
                val stat = player.stat(skill.id)
                Ranked(index + 1, player.characterId, player.name, stat.level, stat.fineXp / 10)
            },
        )
    }
}
