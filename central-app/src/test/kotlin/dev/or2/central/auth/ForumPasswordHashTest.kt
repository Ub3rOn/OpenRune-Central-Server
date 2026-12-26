package dev.or2.central.auth

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * Hashes made with PHP 8.2:
 * php -r 'echo password_hash("Passw0rd!", PASSWORD_ARGON2ID, ["memory_cost"=>65536,"time_cost"=>4,"threads"=>1]);'
 * php -r 'echo password_hash("Passw0rd!", PASSWORD_BCRYPT, ["cost"=>12]);'
 * php -r 'echo password_hash("Zw4reWacht!", PASSWORD_ARGON2ID, ["memory_cost"=>19456,"time_cost"=>2,"threads"=>4]);'
 * php -r 'echo password_hash("Passw0rd!", PASSWORD_ARGON2I, ["memory_cost"=>65536,"time_cost"=>4,"threads"=>1]);'
 */
class ForumPasswordHashTest {
    private val hasher = CompositePasswordHasher("bcrypt", 4)
    private val argon2id = "\$argon2id\$v=19\$m=65536,t=4,p=1\$Mlk1eDZvZ1k3YzE0ekxzMA\$eaxNb4t2xf/rqjxvyxWCeveaaNSwcf9a07Ac2poei8A"
    private val bcrypt = "\$2y\$12\$QTeQ//4choSrOwbfxzv3I.delZloHSf8WMhh2NW7KqjVcHS32arti"
    private val argon2idLight = "\$argon2id\$v=19\$m=19456,t=2,p=4\$M3ZrOVhCUzh2ZS5pYTlHaw\$9LjTrIGGGPUrWah7lUrfjx1RQY2fgzw4hPbFIfKiWaM"
    private val argon2i = "\$argon2i\$v=19\$m=65536,t=4,p=1\$N2cxcy9RdUxqUzhDcFk5ag\$34z5D+Y/mEWESxFbasqlDzsZ9R6jQEnPoKqiXGQeMJY"

    @Test
    fun verifiesPhpHashes() {
        for (hash in listOf(argon2id, bcrypt, argon2i)) {
            assertTrue(hasher.verify(hash, "Passw0rd!"), hash)
            assertFalse(hasher.verify(hash, "passw0rd!"), hash)
        }
        assertTrue(hasher.verify(argon2idLight, "Zw4reWacht!"))
    }

    @Test
    fun allowsOnlyForumHashesWithinBounds() {
        for (hash in listOf(argon2id, argon2idLight, bcrypt)) assertTrue(ForumPasswordHash.isAllowed(hash), hash)
        val refused =
            listOf(
                argon2i,
                "\$H\$9IQRaTwmfeRo7ud9Fh4E2PdI0S3r.L0",
                "\$2a\$12\$" + bcrypt.substring(7),
                bcrypt.replace("\$12\$", "\$09\$"),
                bcrypt.replace("\$12\$", "\$15\$"),
                argon2id.replace("m=65536", "m=19455"),
                argon2id.replace("m=65536", "m=262145"),
                argon2id.replace("t=4", "t=1"),
                argon2id.replace("t=4", "t=11"),
                argon2id.replace("p=1", "p=0"),
                argon2id.replace("p=1", "p=5"),
                argon2id + "\n",
                "",
            )
        for (hash in refused) assertFalse(ForumPasswordHash.isAllowed(hash), hash)
    }
}
