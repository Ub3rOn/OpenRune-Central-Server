package dev.or2.central.admin

import kotlin.test.Test
import kotlin.test.assertEquals

class XpTableTest {
    @Test
    fun levelsMatchTheOsrsTable() {
        assertEquals(1, XpTable.levelForXp(0))
        assertEquals(1, XpTable.levelForXp(82))
        assertEquals(2, XpTable.levelForXp(83))
        assertEquals(10, XpTable.levelForXp(1154))
        assertEquals(98, XpTable.levelForXp(13_034_430))
        assertEquals(99, XpTable.levelForXp(13_034_431))
        assertEquals(99, XpTable.levelForXp(200_000_000))
    }
}
