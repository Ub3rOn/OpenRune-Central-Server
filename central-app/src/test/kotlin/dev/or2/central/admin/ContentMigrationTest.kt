package dev.or2.central.admin

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ContentMigrationTest {
    @BeforeTest fun reset() = AdminTestDb.reset()

    @Test
    fun contentMigrationCanRunAgainAndKeepsData() {
        val sql = javaClass.getResource("/db/migration/V34__dodian_news_polls.sql")!!.readText()
        AdminTestDb.scalarLong("INSERT INTO dodian.news (title) VALUES ('Kept') RETURNING id")
        AdminTestDb.scalarLong("INSERT INTO dodian.polls (title) VALUES ('Kept') RETURNING id")
        AdminTestDb.dataSource.connection.use { conn ->
            conn.createStatement().use { statement -> repeat(2) { statement.execute(sql) } }
        }
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM dodian.news"))
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM dodian.polls"))
    }
}
