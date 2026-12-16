package dev.or2.central.admin

import dev.or2.central.account.Rights

enum class AdminRank(val level: Int) {
    PLAYER(0),
    MOD(1),
    ADMIN(2),
    OWNER(3),
    ;

    fun isAtLeast(other: AdminRank): Boolean = level >= other.level

    fun isHigherThan(other: AdminRank): Boolean = level > other.level

    companion object {
        fun fromRightsColumn(raw: String?): AdminRank {
            val tokens = tokens(raw)
            if (OWNER_TOKEN in tokens) return OWNER
            return when (Rights.fromRightsColumn(raw)) {
                Rights.ADMINISTRATOR -> ADMIN
                Rights.MOD -> MOD
                Rights.NONE -> PLAYER
            }
        }
    }
}

const val OWNER_TOKEN = "OWNER"

private val RANK_TOKENS = setOf("ADMINISTRATOR", "ADMIN", "MOD", "NONE", OWNER_TOKEN)

private fun tokens(raw: String?): List<String> =
    raw.orEmpty().split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }

/** Rebuilds an `accounts.rights` value for [rank], keeping non-rank tokens such as `DEV` unless the rank is player. */
fun rightsColumnFor(rank: AdminRank, current: String?): String {
    if (rank == AdminRank.PLAYER) return ""
    val rankTokens =
        when (rank) {
            AdminRank.OWNER -> listOf("ADMINISTRATOR", OWNER_TOKEN)
            AdminRank.ADMIN -> listOf("ADMINISTRATOR")
            AdminRank.MOD -> listOf("MOD")
            AdminRank.PLAYER -> emptyList()
        }
    val kept = tokens(current).filter { it !in RANK_TOKENS }.distinct()
    return (rankTokens + kept).joinToString(",")
}
