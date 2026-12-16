package dev.or2.central.admin

import dev.or2.central.db.FlywayMigrator
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.time.Duration
import javax.sql.DataSource

object AdminTestDb {
    private val postgres: EmbeddedPostgres by lazy {
        EmbeddedPostgres.builder().setPGStartupWait(Duration.ofSeconds(60)).start().also {
            Runtime.getRuntime().addShutdownHook(Thread { runCatching { it.close() } })
        }
    }

    val dataSource: DataSource by lazy {
        postgres.postgresDatabase.also { FlywayMigrator.migrate(it) }
    }

    fun reset() {
        dataSource.connection.use { conn ->
            conn.createStatement().use {
                it.execute(
                    "TRUNCATE accounts, admin_sessions, admin_audit_log, punishments RESTART IDENTITY CASCADE",
                )
            }
        }
    }

    fun insertAccount(username: String, passwordHash: String, rights: String): Long =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO accounts (account_name, password_hash, rights) VALUES (?, ?, ?) RETURNING id",
            ).use { ps ->
                ps.setString(1, username)
                ps.setString(2, passwordHash)
                ps.setString(3, rights)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getLong(1)
                }
            }
        }

    fun scalarLong(sql: String, vararg params: Any): Long =
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                params.forEachIndexed { i, p -> ps.setObject(i + 1, p) }
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getLong(1)
                }
            }
        }

    fun rightsOf(accountId: Long): String =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT rights FROM accounts WHERE id = ?").use { ps ->
                ps.setLong(1, accountId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getString(1)
                }
            }
        }
}
