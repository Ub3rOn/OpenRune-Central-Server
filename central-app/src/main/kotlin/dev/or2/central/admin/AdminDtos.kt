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

const val MAX_PAGE_SIZE = 100
const val DEFAULT_PAGE_SIZE = 25

fun clampPageSize(requested: Int?): Int = (requested ?: DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)

fun clampPage(requested: Int?): Int = (requested ?: 1).coerceAtLeast(1)
