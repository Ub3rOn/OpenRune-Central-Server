package dev.or2.central.discord

import dev.or2.central.discord.DiscordRoleSync.Companion.desiredRoles
import dev.or2.central.discord.DiscordRoleSync.Companion.nicknameChange
import dev.or2.central.roles.DiscordApplyStatus
import dev.or2.central.roles.NicknameTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private class FakeMember(
    override var roleIds: Set<Long>,
    private val refuses: Boolean = false,
    override val nickname: String? = null,
    override val nicknameBlocker: String? = null,
    private val refusesNickname: Boolean = false,
) : RoleMember {
    val nicknames = mutableListOf<String?>()
    var roleWrites = 0
        private set

    override fun setNickname(value: String?) {
        nicknames += value
        check(!refusesNickname) { "Missing permissions" }
    }

    override fun replaceRoles(ids: Set<Long>) {
        roleWrites++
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
    fun `unchanged roles make no call`() {
        val member = FakeMember(setOf(1L, 9L))

        assertEquals(DiscordApplyStatus.APPLIED, syncWith(member).give(111))

        assertEquals(0, member.roleWrites)
    }

    @Test
    fun `user outside the guild`() =
        assertEquals(DiscordApplyStatus.NOT_IN_GUILD, syncWith(FakeMember(emptySet())).give(222))

    @Test
    fun `a Discord error fails`() =
        assertEquals(DiscordApplyStatus.FAILED, syncWith(FakeMember(emptySet(), refuses = true)).give(111))

    private fun named(name: String) = NicknameTarget(name, emptySet())

    private fun DiscordRoleSync.rename(target: NicknameTarget) =
        applyToUser(111, wanted = setOf(1L), managed = setOf(1L, 2L), nickname = target)

    @Test
    fun `nicknameChange sets the game name`() =
        assertEquals(NicknameAction.Change("Jeroen G"), nicknameChange("bob", named("Jeroen G")))

    @Test
    fun `case-only difference is kept`() =
        assertEquals(NicknameAction.Keep, nicknameChange("jeroen g", named("Jeroen G")))

    @Test
    fun `old name is cleared`() =
        assertEquals(NicknameAction.Change(null), nicknameChange("Jeroen G", NicknameTarget(null, setOf("jeroen g"))))

    @Test
    fun `foreign nickname is left alone`() =
        assertEquals(NicknameAction.Keep, nicknameChange("Captain", NicknameTarget(null, setOf("Jeroen G"))))

    @Test
    fun `changed nickname is applied`() {
        val member = FakeMember(emptySet(), nickname = "bob")

        assertEquals(DiscordApplyStatus.APPLIED, syncWith(member).rename(named("Jeroen G")))

        assertEquals(listOf<String?>("Jeroen G"), member.nicknames)
    }

    @Test
    fun `unchanged nickname makes no call`() {
        val member = FakeMember(emptySet(), nickname = "Jeroen G")

        assertEquals(DiscordApplyStatus.APPLIED, syncWith(member).rename(named("Jeroen G")))

        assertEquals(emptyList(), member.nicknames)
    }

    @Test
    fun `nickname refusal keeps roles applied`() {
        val member = FakeMember(setOf(9L), nicknameBlocker = "missing Manage Nicknames")

        assertEquals(DiscordApplyStatus.APPLIED, syncWith(member).rename(named("Jeroen G")))

        assertEquals(setOf(1L, 9L), member.roleIds)
        assertEquals(emptyList(), member.nicknames)
    }

    @Test
    fun `nickname error keeps roles applied`() {
        val member = FakeMember(setOf(9L), refusesNickname = true)

        assertEquals(DiscordApplyStatus.APPLIED, syncWith(member).rename(named("Jeroen G")))

        assertEquals(setOf(1L, 9L), member.roleIds)
        assertEquals(listOf<String?>("Jeroen G"), member.nicknames)
    }

    @Test
    fun `unbound bot is offline`() {
        val sync = DiscordRoleSync(guildId = 1)

        assertEquals(DiscordApplyStatus.BOT_OFFLINE, sync.give(111))
        assertFalse(sync.roles().available)
    }
}
