package dev.or2.central.discord

import dev.or2.central.registration.RegistrationFailure
import dev.or2.sql.OpenRuneSql
import java.sql.SQLException
import javax.sql.DataSource

private val DISCORD_USER_ID = Regex("[0-9]{17,20}")
private const val UNIQUE_VIOLATION = "23505"

/** The Discord links the forum makes. Roles and nickname follow through the discord_id notify. */
class DiscordAccountLinks(private val dataSource: DataSource) {
    fun link(forumUserId: Int, discordUserId: String) {
        if (!DISCORD_USER_ID.matches(discordUserId)) {
            throw RegistrationFailure(400, "invalid_request", "Invalid input")
        }
        try {
            update("central/discord/link_by_forum.sql", discordUserId, forumUserId)
        } catch (error: SQLException) {
            if (error.sqlState != UNIQUE_VIOLATION) throw error
            throw RegistrationFailure(409, "discord_in_use", "This Discord account is already linked to another account.")
        }
    }

    fun unlink(forumUserId: Int) = update("central/discord/unlink_by_forum.sql", forumUserId)

    private fun update(sqlResource: String, vararg params: Any) {
        val changed =
            dataSource.connection.use { conn ->
                conn.prepareStatement(OpenRuneSql.text(sqlResource)).use { ps ->
                    params.forEachIndexed { i, value -> ps.setObject(i + 1, value) }
                    ps.executeUpdate()
                }
            }
        if (changed == 0) throw RegistrationFailure(404, "not_found", "Account not found")
    }
}
