package com.friendholdem.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PasswordHasherTest {
    @Test fun `argon2id hashes verify without storing password`() {
        val password = "River1234".toCharArray()
        val encoded = AccountCredentials.hash(password)
        assertTrue(encoded.startsWith("\$fhargon2id\$v=19\$"))
        assertTrue(AccountCredentials.verify(password, encoded))
        assertFalse(AccountCredentials.verify("Wrong1234".toCharArray(), encoded))
    }

    @Test fun `short simple unicode and spaced passwords are accepted`() {
        listOf("1", "abc", "纯中文", " a ").forEach { value ->
            val chars = value.toCharArray()
            val encoded = AccountCredentials.hash(chars)
            assertTrue(AccountCredentials.verify(chars, encoded), value)
        }
        assertFalse(AccountCredentials.isValidPassword(""))
        assertTrue(AccountCredentials.isValidPassword("x"))
        assertFalse(AccountCredentials.isValidPassword("x".repeat(129)))
    }

    @Test fun `each password receives a unique random salt`() {
        val password = "River1234".toCharArray()
        assertNotEquals(AccountCredentials.hash(password), AccountCredentials.hash(password))
    }

    @Test fun `username normalization is stable and unicode aware`() {
        assertEquals("alice_7", AccountCredentials.normalizeUsername("  ALICE_7 "))
        assertEquals("玩家01", AccountCredentials.normalizeUsername("玩家01"))
    }
}
