package dev.or2.central.admin

import dev.or2.sql.OpenRuneSql
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class AdminMigrationTest {
    @BeforeTest fun reset() = AdminTestDb.reset()

    @Test
    fun countsOnlyOwners() {
        AdminTestDb.insertAccount("Boss", "x", "ADMINISTRATOR,OWNER")
        AdminTestDb.insertAccount("Admin", "x", "ADMINISTRATOR")
        AdminTestDb.insertAccount("Owner Name", "x", "")
        assertEquals(1, AdminTestDb.scalarLong(OpenRuneSql.text("central/admin/owner_count.sql")))
    }

    @Test
    fun auditRepositoryWritesAndPages() {
        val actor = AdminTestDb.insertAccount("Boss", "x", "ADMINISTRATOR,OWNER")
        val repo = AdminAuditRepository(AdminTestDb.dataSource)
        AdminTestDb.dataSource.connection.use { conn ->
            repo.insert(conn, actor, "Boss", "first", null, buildJsonObject { put("a", JsonPrimitive(1)) })
            repo.insert(conn, actor, "Boss", "second", actor, buildJsonObject {})
        }
        val page = repo.page(1, 10)
        assertEquals(2, page.total)
        assertEquals(listOf("second", "first"), page.items.map { it.action })
        assertEquals("""{"a":1}""", page.items[1].details.toString())
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM admin_sessions"))
    }
}
