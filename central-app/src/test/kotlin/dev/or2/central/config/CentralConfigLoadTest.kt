package dev.or2.central.config

import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CentralConfigLoadTest {
    private fun writeConfig(yaml: String): Path {
        val file = createTempDirectory("central-config-test").resolve("central-config.yaml")
        file.writeText(yaml)
        return file
    }

    @Test
    fun `reads values from the yaml file`() {
        val file =
            writeConfig(
                """
                openrune:
                  serverName: openrune
                  http:
                    port: 9090
                  database:
                    host: '127.0.0.1'
                    port: 5432
                    name: 'openrune_central'
                    user: 'openrune'
                    password: 'secret'
                    poolSize: 7
                  session:
                    ttlMs: 60000
                  worldLink:
                    port: 9091
                  javConfig:
                    revision: 239
                    configProps:
                      title: 'openrune'
                      param: '17=https://central.openrune-rsps.com/worldslist.ws'
                """.trimIndent(),
            )

        val config = CentralConfig.load(file, required = true)

        assertEquals("openrune", config.serverName)
        assertEquals(9090, config.http.port)
        assertEquals("127.0.0.1", config.database.host)
        assertEquals("openrune_central", config.database.name)
        assertEquals("openrune", config.database.user)
        assertEquals("secret", config.database.password)
        assertEquals(7, config.database.poolSize)
        assertEquals(60_000L, config.session.ttlMs)
        assertEquals(9091, config.worldLink.port)
        assertEquals(239, config.javConfig.revision)
        assertEquals(
            "17=https://central.openrune-rsps.com/worldslist.ws",
            config.javConfig.configProps["param"],
        )
    }

    @Test
    fun `reads indexed jav config props keyed as param=N`() {
        val file =
            writeConfig(
                """
                openrune:
                  javConfig:
                    configProps:
                      param=17: 'https://central.openrune-rsps.com/worldslist.ws'
                      param=25: '238'
                      msg=ok: 'OK'
                """.trimIndent(),
            )

        val config = CentralConfig.load(file, required = true)

        assertEquals(
            "https://central.openrune-rsps.com/worldslist.ws",
            config.javConfig.configProps["param=17"],
        )
        assertEquals("238", config.javConfig.configProps["param=25"])
        assertEquals("OK", config.javConfig.configProps["msg=ok"])
    }

    @Test
    fun `resolves the jdbc url from the file instead of falling back to defaults`() {
        val file =
            writeConfig(
                """
                openrune:
                  database:
                    host: db.example.com
                    port: 5432
                    name: openrune_central
                    user: openrune
                    password: pw
                """.trimIndent(),
            )

        val config = CentralConfig.load(file, required = true)

        assertTrue(config.database.host.isNotBlank(), "database.host must come from the file")
        assertEquals(
            "jdbc:postgresql://db.example.com:5432/openrune_central",
            config.resolvedJdbcUrl(),
        )
    }

    @Test
    fun `jdbc url wins over host and name`() {
        val file =
            writeConfig(
                """
                openrune:
                  jdbc:
                    url: 'jdbc:postgresql://127.0.0.1:5432/openrune_central'
                  database:
                    host: ignored.example.com
                    name: ignored
                    user: openrune
                    password: pw
                """.trimIndent(),
            )

        val config = CentralConfig.load(file, required = true)

        assertEquals("jdbc:postgresql://127.0.0.1:5432/openrune_central", config.resolvedJdbcUrl())
        assertEquals("openrune", config.resolvedDbUser())
        assertEquals("pw", config.resolvedDbPassword())
    }

    @Test
    fun `reads the registration and highscores blocks without printing the secret`() {
        val file =
            writeConfig(
                """
                openrune:
                  registration:
                    secret: 'do-not-print'
                    forumUrl: 'https://forum.example.test'
                    allowedIps: ['203.0.113.5']
                    rateLimits:
                      accountsPerHour: 5
                  highscores:
                    defaultRealm: 2
                """.trimIndent(),
            )

        val config = CentralConfig.load(file, required = true)

        assertEquals("do-not-print", config.registration.secret)
        assertEquals(listOf("203.0.113.5"), config.registration.allowedIps)
        assertEquals(5, config.registration.rateLimits.accountsPerHour)
        assertEquals(120, config.registration.rateLimits.requestsPerMinute)
        assertEquals(2, config.highscores.defaultRealm)
        assertEquals(24, config.highscores.skills.size)
        assertTrue("do-not-print" !in config.toString())
    }

    @Test
    fun `registration env vars apply when the yaml has no secret`() {
        val file = writeConfig("openrune:\n  serverName: openrune\n")
        val env =
            mapOf(
                "OPENRUNE_REGISTRATION_SECRET" to "env-secret",
                "OPENRUNE_REGISTRATION_FORUM_URL" to "http://forum.local.test",
                "OPENRUNE_REGISTRATION_ALLOW_HTTP" to "true",
            )

        val config = CentralConfig.load(file, required = true, env = env)

        assertEquals("env-secret", config.registration.secret)
        assertEquals("http://forum.local.test", config.registration.forumUrl)
        assertTrue(config.registration.allowHttp)
        assertTrue("env-secret" !in config.toString())
    }

    @Test
    fun `env vars win over the yaml`() {
        val file =
            writeConfig(
                """
                openrune:
                  serverName: from-file
                  registration:
                    secret: 'file-secret'
                    forumUrl: 'https://file.example.test'
                    allowedIps: ['203.0.113.5']
                  database:
                    host: file-host
                    port: 5432
                """.trimIndent(),
            )
        val env =
            mapOf(
                "OPENRUNE_REGISTRATION_SECRET" to "env-secret",
                "OPENRUNE_SERVER_NAME" to "from-env",
                "OPENRUNE_DB_PORT" to "5433",
                "OPENRUNE_SOCIAL_PM_TRACE_LOGS" to "true",
                "OPENRUNE_ADMIN_SAVE_CATALOG" to "/data/catalog.json",
                "OPENRUNE_HIGHSCORES_DEFAULT_REALM" to "",
            )

        val config = CentralConfig.load(file, required = true, env = env)

        assertEquals("env-secret", config.registration.secret)
        assertEquals("https://file.example.test", config.registration.forumUrl)
        assertEquals(listOf("203.0.113.5"), config.registration.allowedIps)
        assertEquals("from-env", config.serverName)
        assertEquals("file-host", config.database.host)
        assertEquals(5433, config.database.port)
        assertTrue(config.diagnostics.socialPmTraceLogs)
        assertEquals("/data/catalog.json", config.admin.saveCatalogPath)
        assertEquals(255, config.highscores.defaultRealm)
    }

    @Test
    fun `missing required file is an error`() {
        val missing = createTempDirectory("central-config-test").resolve("absent.yaml")

        assertFailsWith<IllegalStateException> { CentralConfig.load(missing, required = true) }
    }

    @Test
    fun `missing optional file falls back to defaults`() {
        val missing = createTempDirectory("central-config-test").resolve("absent.yaml")

        val config = CentralConfig.load(missing, required = false)

        assertEquals("", config.database.host)
        assertEquals(8080, config.http.port)
    }
}
