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

    fun emptyDatabase(name: String): DataSource {
        postgres.postgresDatabase.connection.use { conn ->
            conn.createStatement().use { it.execute("CREATE DATABASE $name") }
        }
        return postgres.getDatabase("postgres", name)
    }

    fun reset() {
        dataSource.connection.use { conn ->
            conn.createStatement().use {
                it.execute(
                    "TRUNCATE accounts, admin_sessions, admin_audit_log, punishments, realms, worlds, world_reboot_schedules, world_broadcast_log, bug_reports, dodian.news, dodian.polls RESTART IDENTITY CASCADE",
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

    fun insertCharacter(accountId: Long, displayName: String?): Long =
        scalarLong("INSERT INTO account_characters (account_id, display_name) VALUES (?, ?) RETURNING id", accountId, displayName ?: "")
            .also { id -> if (displayName == null) scalarLong("UPDATE account_characters SET display_name = NULL WHERE id = ? RETURNING id", id) }

    fun scalarLong(sql: String, vararg params: Any): Long =
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                params.forEachIndexed { i, p -> ps.setObject(i + 1, if (p is Long) p.toInt() else p) }
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getLong(1)
                }
            }
        }

    fun scalarString(sql: String, vararg params: Any): String =
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                params.forEachIndexed { i, p -> ps.setObject(i + 1, if (p is Long) p.toInt() else p) }
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getString(1)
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
