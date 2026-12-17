package dev.or2.central.admin

import kotlin.math.floor
import kotlin.math.pow

object XpTable {
    const val MAX_XP = 200_000_000
    private const val MAX_LEVEL = 99

    private val levelXp: IntArray =
        IntArray(MAX_LEVEL + 1).also { table ->
            var points = 0.0
            for (level in 1 until MAX_LEVEL) {
                points += floor(level + 300 * 2.0.pow(level / 7.0))
                table[level + 1] = floor(points / 4).toInt()
            }
        }

    fun levelForXp(xp: Int): Int {
        var level = 1
        while (level < MAX_LEVEL && xp >= levelXp[level + 1]) level++
        return level
    }
}
