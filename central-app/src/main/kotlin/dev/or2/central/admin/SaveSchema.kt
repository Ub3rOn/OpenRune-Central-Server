package dev.or2.central.admin

import dev.or2.central.db.FlywayMigrator

/**
 * Name of a player-save schema. It is spliced into SQL as an identifier, so it can only be built
 * from a validated realm prefix and world-type key, never from request input.
 */
class SaveSchema private constructor(val name: String) {
    companion object {
        private val PREFIX = Regex("^[a-z][a-z0-9_]{0,30}$")
        private val NAME = Regex("^[a-z][a-z0-9_]{0,62}$")

        fun of(savePrefix: String?, worldType: String = FlywayMigrator.DEFAULT_WORLD_TYPE): SaveSchema {
            require(savePrefix == null || PREFIX.matches(savePrefix)) { "Invalid save prefix: $savePrefix" }
            val name = if (savePrefix == null) worldType else "${savePrefix}_$worldType"
            require(NAME.matches(name)) { "Invalid save schema: $name" }
            return SaveSchema(name)
        }

        /**
         * Whether [schema] holds saves of the realm with [savePrefix]. World-type keys start with a
         * letter and numbered prefixes continue with a digit, so `realm2` never claims `realm2_2_main`.
         */
        fun ownedBy(savePrefix: String, schema: String): Boolean =
            schema.startsWith("${savePrefix}_") && schema.getOrNull(savePrefix.length + 1)?.let { it in 'a'..'z' } == true
    }
}
