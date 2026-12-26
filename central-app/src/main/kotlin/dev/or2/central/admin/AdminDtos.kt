package dev.or2.central.admin

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class Page<T>(val items: List<T>, val total: Long, val page: Int, val pageSize: Int)

@Serializable
data class AuditEntry(
    val id: Long,
    val at: String,
    val actorAccountId: Long?,
    val actorName: String,
    val action: String,
    val targetAccountId: Long?,
    val details: JsonObject,
)

sealed interface AdminResult<out T> {
    data class Ok<T>(val value: T) : AdminResult<T>

    data class Fail(val status: Int, val message: String) : AdminResult<Nothing>
}

inline fun <T, R> AdminResult<T>.map(transform: (T) -> R): AdminResult<R> =
    when (this) {
        is AdminResult.Ok -> AdminResult.Ok(transform(value))
        is AdminResult.Fail -> this
    }

const val MAX_PAGE_SIZE = 100
const val DEFAULT_PAGE_SIZE = 25

fun clampPageSize(requested: Int?): Int = (requested ?: DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)

fun clampPage(requested: Int?): Int = (requested ?: 1).coerceAtLeast(1)

@Serializable
data class AccountSummary(
    val id: Long,
    val username: String,
    val rank: String,
    val createdAt: String?,
    val lastLogin: String?,
    val online: Boolean,
    val forumManaged: Boolean,
)

@Serializable
data class CharacterInfo(
    val id: Long,
    val displayName: String?,
    val plane: Int,
    val worldId: Int?,
    val lastLogin: String?,
    val onlineWorldId: Int?,
)

@Serializable
data class SessionInfo(val id: Long, val worldId: Int?, val createdAt: String?, val lastSeenAt: String?)

@Serializable
data class PunishmentInfo(
    val id: Long,
    val scope: String,
    val characterId: Long?,
    val kind: String,
    val issuedAt: String?,
    val expiresAt: String?,
    val reason: String,
    val issuedBy: String,
    val status: String,
)

@Serializable
data class AccountDetail(
    val account: AccountSummary,
    val characters: List<CharacterInfo>,
    val sessions: List<SessionInfo>,
    val punishments: List<PunishmentInfo>,
)

@Serializable
data class PunishRequest(
    val scope: String,
    val characterId: Long? = null,
    val kind: String,
    val expiresAt: Long? = null,
    val reason: String = "",
    val publicNotes: String? = null,
    val privateNotes: String? = null,
)

/** No default value: Central's JSON omits defaults, and clients expect `ok` to be present. */
@Serializable
data class DeletedResponse(val ok: Boolean)
