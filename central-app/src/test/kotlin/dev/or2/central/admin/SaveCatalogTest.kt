package dev.or2.central.admin

import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SaveCatalogTest {
    private val catalog =
        SaveCatalog(
            SaveCatalogFile(
                objs = listOf(
                    CatalogObj("obj.adamant_rune_thing", "Adamant rune thing", false),
                    CatalogObj("obj.rune_scimitar", "Rune scimitar", false),
                    CatalogObj("obj.coins", "Coins", true),
                ),
                invs = listOf(CatalogInv("inv.inv", 28, false)),
                stats = listOf(CatalogStat(0, "Attack")),
            ),
        )

    @Test
    fun searchFindsPrefixBeforeContains() {
        assertEquals(listOf("obj.rune_scimitar", "obj.adamant_rune_thing"), catalog.search("rune").map { it.name })
    }

    @Test
    fun searchMatchesTheGameName() {
        assertEquals(listOf("obj.coins"), catalog.search("COI").map { it.name })
    }

    @Test
    fun missingFileGivesNull() {
        assertNull(loadSaveCatalog(Files.createTempDirectory("catalog").resolve("absent.json")))
    }

    @Test
    fun parsesExportFormat() {
        val file = Files.createTempFile("catalog", ".json")
        file.writeText(
            """{"objs":[{"name":"obj.coins","label":"Coins","stackable":true}],""" +
                """"invs":[{"name":"inv.bank","size":1410,"stackAll":true}],"stats":[{"id":3,"name":"Hitpoints"}]}""",
        )
        val loaded = loadSaveCatalog(file)!!
        assertTrue(loaded.obj("obj.coins")!!.stackable)
        assertEquals(1410, loaded.inv("inv.bank")!!.size)
        assertEquals("Hitpoints", loaded.stat(3)!!.name)
    }
}
