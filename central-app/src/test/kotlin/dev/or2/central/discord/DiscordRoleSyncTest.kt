package dev.or2.central.discord

import dev.or2.central.discord.DiscordRoleSync.Companion.desiredRoles
import dev.or2.central.roles.DiscordApplyStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private class FakeMember(override var roleIds: Set<Long>, private val refuses: Boolean = false) : RoleMember {
    override fun replaceRoles(ids: Set<Long>) {
        check(!refuses) { "Missing permissions" }
        roleIds = ids
    }
}

private class FakeGuild(private val members: Map<Long, FakeMember>) : RoleGuild {
    override fun assignableRoleIds() = setOf(1L, 2L, 9L)

    override fun member(userId: Long) = members[userId]

    override fun roles() = emptyList<Nothing>()
}

class DiscordRoleSyncTest {
    private fun syncWith(member: FakeMember) =
        DiscordRoleSync(guildId = 1).apply { bind(FakeGuild(mapOf(111L to member))) }

    private fun DiscordRoleSync.give(user: Long) = applyToUser(user, wanted = setOf(1L), managed = setOf(1L, 2L))

    @Test
    fun `keeps roles outside the mapping`() =
        assertEquals(
            setOf(9L, 1L),
            desiredRoles(current = setOf(9L, 2L), wanted = setOf(1L), managed = setOf(1L, 2L), existing = setOf(1L, 2L, 9L)),
        )

    @Test
    fun `skips wanted roles that no longer exist`() =
        assertEquals(setOf(9L), desiredRoles(setOf(9L), setOf(5L), setOf(5L), existing = setOf(9L)))

    @Test
    fun `empty wanted removes every managed role`() =
        assertEquals(setOf(9L), desiredRoles(setOf(1L, 2L, 9L), emptySet(), setOf(1L, 2L), setOf(1L, 2L, 9L)))

    @Test
    fun `applies to a member`() {
        val member = FakeMember(setOf(2L, 9L))

        assertEquals(DiscordApplyStatus.APPLIED, syncWith(member).give(111))

        assertEquals(setOf(1L, 9L), member.roleIds)
    }

    @Test
    fun `skips roles above the bot and applies the rest`() {
        val member = FakeMember(setOf(2L, 5L, 9L))

        val status = syncWith(member).applyToUser(111, wanted = setOf(1L, 4L), managed = setOf(1L, 2L, 4L, 5L))

        assertEquals(DiscordApplyStatus.APPLIED, status)
        assertEquals(setOf(1L, 5L, 9L), member.roleIds)
    }

    @Test
    fun `user outside the guild`() =
        assertEquals(DiscordApplyStatus.NOT_IN_GUILD, syncWith(FakeMember(emptySet())).give(222))

    @Test
    fun `a Discord error fails`() =
        assertEquals(DiscordApplyStatus.FAILED, syncWith(FakeMember(emptySet(), refuses = true)).give(111))

    @Test
    fun `unbound bot is offline`() {
        val sync = DiscordRoleSync(guildId = 1)

        assertEquals(DiscordApplyStatus.BOT_OFFLINE, sync.give(111))
        assertFalse(sync.roles().available)
    }
}
