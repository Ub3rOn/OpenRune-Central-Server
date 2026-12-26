package dev.or2.central.highscores.http

import dev.or2.central.highscores.HighscoreService
import dev.or2.central.highscores.Highscores
import dev.or2.central.highscores.Mode
import dev.or2.central.highscores.RealmHighscores
import dev.or2.central.highscores.Snapshot
import dev.or2.central.http.RateLimiter
import dev.or2.central.http.publicClientIp
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private const val REQUESTS_PER_MINUTE = 120
private const val DEFAULT_SIZE = 25
private const val MAX_SIZE = 50

@Serializable
data class HighscoreError(val error: String, val code: String)

@Serializable
data class RealmEntry(val id: Int, val name: String, @SerialName("default") val isDefault: Boolean)

@Serializable
data class SkillEntry(val id: Int, val key: String, val name: String)

@Serializable
data class TableRow(val rank: Int, val name: String, val level: Int, val xp: Long)

@Serializable
data class TablePage(
    val realm: Int,
    val skill: String,
    val mode: String,
    val page: Int,
    val size: Int,
    val total: Int,
    val generatedAt: String,
    val rows: List<TableRow>,
)

@Serializable
data class RankResult(val rank: Int, val page: Int)

@Serializable
data class PlayerSkill(val key: String, val rank: Int?, val level: Int, val xp: Long)

@Serializable
data class PlayerPage(
    val realm: Int,
    val name: String,
    val mode: String,
    val skiller: Boolean,
    val generatedAt: String,
    val skills: List<PlayerSkill>,
)

private class Refused(val code: String, override val message: String) : RuntimeException(message)

private class Selection(val snapshot: Snapshot, val realm: RealmHighscores, val mode: Mode)

fun Route.highscoreRoutes(
    service: HighscoreService,
    trustProxy: Boolean,
    limiter: RateLimiter = RateLimiter(REQUESTS_PER_MINUTE, 60_000L),
) {
    val throttle =
        createRouteScopedPlugin("HighscoreRateLimit") {
            onCall { call ->
                if (limiter.tryAcquire(call.publicClientIp(trustProxy))) {
                    call.response.headers.append(HttpHeaders.CacheControl, "public, max-age=60")
                } else {
                    call.respond(HttpStatusCode.TooManyRequests, HighscoreError("Too many requests", "rate_limited"))
                }
            }
        }
    route("/api/highscores") {
        install(throttle)
        get("/realms") {
            val realms = service.snapshot().realms.values
            call.respond(realms.map { RealmEntry(it.id, it.name, it.id == service.defaultRealm) })
        }
        get("/skills") {
            val overall = SkillEntry(-1, Highscores.OVERALL, "Overall")
            call.respond(listOf(overall) + service.skills.map { SkillEntry(it.id, it.key, it.name) })
        }
        get("/table/{skill}") {
            call.handle {
                val skill = call.skillKey(service)
                val selection = call.selection(service, skill)
                val page = (call.request.queryParameters["page"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
                val size = call.pageSize()
                val rows = selection.realm.board(selection.mode, skill)!!.rows
                val from = ((page - 1L) * size).coerceAtMost(rows.size.toLong()).toInt()
                val shown = rows.subList(from, minOf(from + size, rows.size))
                call.respond(
                    TablePage(
                        realm = selection.realm.id,
                        skill = skill,
                        mode = selection.mode.key,
                        page = page,
                        size = size,
                        total = rows.size,
                        generatedAt = selection.snapshot.generatedAt,
                        rows = shown.map { TableRow(it.rank, it.name, it.level, it.xp) },
                    ),
                )
            }
        }
        get("/table/{skill}/rank") {
            call.handle {
                val skill = call.skillKey(service)
                val selection = call.selection(service, skill)
                val player = call.request.queryParameters["name"]?.let { selection.realm.find(it) }
                val ranked = player?.let { selection.realm.board(selection.mode, skill)!!.of(it.characterId) }
                    ?: throw Refused("not_found", "Player is not ranked")
                call.respond(RankResult(ranked.rank, (ranked.rank - 1) / call.pageSize() + 1))
            }
        }
        get("/player/{name}") {
            call.handle {
                val selection = call.selection(service, Highscores.OVERALL)
                val realm = selection.realm
                val player = realm.find(call.parameters["name"].orEmpty())
                    ?: throw Refused("not_found", "Player not found")
                val overall = realm.board(Mode.NORMAL, Highscores.OVERALL)!!.of(player.characterId)!!
                val overallRank = realm.board(selection.mode, Highscores.OVERALL)!!.of(player.characterId)?.rank
                val skills =
                    listOf(PlayerSkill(Highscores.OVERALL, overallRank, overall.level, overall.xp)) +
                        service.skills.map { skill ->
                            val stat = player.stat(skill.id)
                            val rank = realm.board(selection.mode, skill.key)?.of(player.characterId)?.rank
                            PlayerSkill(skill.key, rank, stat.level, stat.fineXp / 10)
                        }
                call.respond(
                    PlayerPage(
                        realm = realm.id,
                        name = player.name,
                        mode = selection.mode.key,
                        skiller = player.skiller,
                        generatedAt = selection.snapshot.generatedAt,
                        skills = skills,
                    ),
                )
            }
        }
    }
}

private suspend fun ApplicationCall.handle(block: suspend () -> Unit) {
    try {
        block()
    } catch (r: Refused) {
        respond(HttpStatusCode.NotFound, HighscoreError(r.message, r.code))
    }
}

private fun ApplicationCall.skillKey(service: HighscoreService): String {
    val key = parameters["skill"].orEmpty()
    if (key != Highscores.OVERALL && service.skills.none { it.key == key }) {
        throw Refused("unknown_skill", "Unknown skill")
    }
    return key
}

private fun ApplicationCall.selection(service: HighscoreService, skill: String): Selection {
    val modeKey = request.queryParameters["mode"] ?: Mode.NORMAL.key
    val mode = Mode.entries.firstOrNull { it.key == modeKey } ?: throw Refused("unknown_mode", "Unknown mode")
    if (mode == Mode.SKILLER && service.skills.any { it.key == skill && it.isCombat }) {
        throw Refused("unknown_skill", "There is no skiller list for combat skills")
    }
    val requested = request.queryParameters["realm"]
    val realmId = if (requested == null) service.defaultRealm else requested.toIntOrNull()
    val snapshot = service.snapshot()
    val realm = realmId?.let { snapshot.realms[it] } ?: throw Refused("unknown_realm", "Unknown realm")
    return Selection(snapshot, realm, mode)
}

private fun ApplicationCall.pageSize(): Int =
    (request.queryParameters["size"]?.toIntOrNull() ?: DEFAULT_SIZE).coerceIn(1, MAX_SIZE)
