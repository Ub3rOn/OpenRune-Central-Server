package dev.or2.central.admin

import java.security.MessageDigest
import java.security.SecureRandom

class SetupCode(val value: String = generate()) {
    fun matches(input: String): Boolean {
        val expected = normalize(value).toByteArray()
        val actual = normalize(input).toByteArray()
        return MessageDigest.isEqual(expected, actual)
    }

    private fun normalize(raw: String) = raw.filter { it.isLetterOrDigit() }.uppercase()

    companion object {
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun generate(): String {
            val random = SecureRandom()
            val chars = (1..8).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
            return chars.substring(0, 4) + "-" + chars.substring(4)
        }
    }
}
