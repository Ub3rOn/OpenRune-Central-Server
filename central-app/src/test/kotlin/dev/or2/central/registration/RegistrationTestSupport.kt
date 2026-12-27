package dev.or2.central.registration

import dev.or2.central.admin.AdminAuditRepository
import dev.or2.central.admin.AdminTestDb
import dev.or2.central.auth.CompositePasswordHasher
import dev.or2.central.db.repositories.AccountRepository
import dev.or2.central.db.repositories.PunishmentService
import dev.or2.central.db.repositories.SessionRepository
import dev.or2.central.db.repositories.WorldOperationRepository
import dev.or2.central.db.repositories.WorldRepository
import dev.or2.central.session.LoginException
import dev.or2.central.session.LoginResult
import dev.or2.central.session.SessionService
import dev.or2.central.social.CentralSocialRepository
import dev.or2.central.social.OnlinePresenceIndex
import dev.or2.central.social.SocialGraphPersistence
import dev.or2.central.social.SocialGraphStore
import dev.or2.central.social.SocialPresenceResolver
import dev.or2.central.social.SocialService
import dev.or2.central.worldlink.WorldConnection
import dev.or2.central.worldlink.WorldConnectionRegistry
import io.netty.channel.embedded.EmbeddedChannel

const val ARGON2ID_HASH = "\$argon2id\$v=19\$m=65536,t=4,p=1\$Mlk1eDZvZ1k3YzE0ekxzMA\$eaxNb4t2xf/rqjxvyxWCeveaaNSwcf9a07Ac2poei8A"
const val BCRYPT_HASH = "\$2y\$12\$QTeQ//4choSrOwbfxzv3I.delZloHSf8WMhh2NW7KqjVcHS32arti"
const val OTHER_HASH = "\$argon2id\$v=19\$m=19456,t=2,p=4\$M3ZrOVhCUzh2ZS5pYTlHaw\$9LjTrIGGGPUrWah7lUrfjx1RQY2fgzw4hPbFIfKiWaM"
const val PASSWORD = "Passw0rd!"
const val OTHER_PASSWORD = "Zw4reWacht!"
const val FORUM_URL = "https://forum.example.test"
private const val WORLD_ID = 1

object RegistrationTestSupport {
    val audit = AdminAuditRepository(AdminTestDb.dataSource)

    fun service(clock: () -> Long = System::currentTimeMillis) =
        RegistrationService(AdminTestDb.dataSource, audit, badWordRoots = { setOf("badword") }, clock = clock)

    fun createRealmAndWorld(requireRegistration: Boolean, devMode: Boolean = false) {
        AdminTestDb.scalarLong(
            "INSERT INTO realms (realm_id, name, require_registration, dev_mode) VALUES (255, 'Main', " +
                "${if (requireRegistration) 1 else 0}, ${if (devMode) 1 else 0}) RETURNING realm_id",
        )
        AdminTestDb.scalarLong("INSERT INTO worlds (world_id, host, activity, realm_id) VALUES ($WORLD_ID, 'h', 'a', 255) RETURNING world_id")
    }

    fun login(username: String, password: String): Result<LoginResult> {
        val ds = AdminTestDb.dataSource
        val sessions = SessionRepository(ds)
        val social = CentralSocialRepository(ds)
        val online = OnlinePresenceIndex()
        val worlds = WorldRepository(ds)
        val service =
            SessionService(
                dataSource = ds,
                accountRepository = AccountRepository(ds),
                sessionRepository = sessions,
                punishmentService = PunishmentService(ds),
                worldRepository = worlds,
                worldOperationRepository = WorldOperationRepository(ds),
                passwordHasher = CompositePasswordHasher("bcrypt", 4),
                worldListCache = null,
                socialService =
                    SocialService(
                        SocialGraphStore(),
                        online,
                        SocialGraphPersistence(social),
                        social,
                        SocialPresenceResolver(sessions, social, online, 60_000L),
                        WorldConnectionRegistry(),
                    ),
                registrationForumUrl = FORUM_URL,
            )
        val row = worlds.findForAuth(WORLD_ID)!!
        val connection =
            WorldConnection(worldId = WORLD_ID, channel = EmbeddedChannel(), handshakeDone = true).also {
                it.realmDevMode = row.realmDevMode
                it.requireRegistration = row.requireRegistration
                it.loginRestrictionsEnabled = row.loginRestrictionsEnabled
                it.loginMinTotalLevel = row.loginMinTotalLevel
                it.loginMinRightsToken = row.loginMinRightsToken
                it.loginGateMinLevelEnabled = row.loginGateMinLevelEnabled
                it.loginGateRightsEnabled = row.loginGateRightsEnabled
                it.loginGateWhitelistEnabled = row.loginGateWhitelistEnabled
            }
        return service.login(connection, username, password, null)
    }

    fun failure(username: String, password: String): LoginException = login(username, password).exceptionOrNull() as LoginException

    fun hashOf(accountId: Long): String = AdminTestDb.scalarString("SELECT password_hash FROM accounts WHERE id = ?", accountId)
}
