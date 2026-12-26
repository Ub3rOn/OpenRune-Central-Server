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
    override fun existingRoleIds() = setOf(1L, 2L, 9L)

    override fun member(userId: Long) = members[userId]

    override fun roles() = emptyList<Nothing>()
}

class DiscordRoleSyncTest {
    private fun syncWith(vararg members: Pair<Long, FakeMember>) =
        DiscordRoleSync(guildId = 1).apply { bind(FakeGuild(members.toMap())) }

    private fun DiscordRoleSync.give(user: Long?, previous: Long? = null) =
        apply(user, wanted = setOf(1L), managed = setOf(1L, 2L), previousDiscordUserId = previous)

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

        assertEquals(DiscordApplyStatus.APPLIED, syncWith(111L to member).give(111))

        assertEquals(setOf(1L, 9L), member.roleIds)
    }

    @Test
    fun `unlink strips the previous user`() {
        val old = FakeMember(setOf(1L, 9L))

        assertEquals(DiscordApplyStatus.NOT_LINKED, syncWith(111L to old).give(null, previous = 111))

        assertEquals(setOf(9L), old.roleIds)
    }

    @Test
    fun `relink strips the previous user`() {
        val old = FakeMember(setOf(1L, 2L, 9L))
        val new = FakeMember(emptySet())

        assertEquals(DiscordApplyStatus.APPLIED, syncWith(111L to old, 222L to new).give(222, previous = 111))

        assertEquals(setOf(9L), old.roleIds)
        assertEquals(setOf(1L), new.roleIds)
    }

    @Test
    fun `user outside the guild`() {
        val old = FakeMember(setOf(1L))

        assertEquals(DiscordApplyStatus.NOT_IN_GUILD, syncWith(111L to old).give(222, previous = 111))

        assertEquals(emptySet(), old.roleIds)
    }

    @Test
    fun `failing to strip the previous user leaves the new one alone`() {
        val old = FakeMember(setOf(1L), refuses = true)
        val new = FakeMember(emptySet())

        assertEquals(DiscordApplyStatus.FAILED, syncWith(111L to old, 222L to new).give(222, previous = 111))

        assertEquals(emptySet(), new.roleIds)
    }

    @Test
    fun `unbound bot is offline`() {
        val sync = DiscordRoleSync(guildId = 1)

        assertEquals(DiscordApplyStatus.BOT_OFFLINE, sync.give(111))
        assertFalse(sync.roles().available)
    }
}
