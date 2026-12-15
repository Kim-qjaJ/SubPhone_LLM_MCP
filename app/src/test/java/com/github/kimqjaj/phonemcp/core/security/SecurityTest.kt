package com.github.kimqjaj.phonemcp.core.security

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecurityTest {
    @Test fun tokenCompare() {
        assertTrue(TokenCompare.matches("abc", "abc"))
        assertFalse(TokenCompare.matches("abc", "abd"))
        assertFalse(TokenCompare.matches("abc", "abcd"))
        assertFalse(TokenCompare.matches("abc", null))
        assertFalse(TokenCompare.matches("", ""))
    }

    @Test fun bearerParsing() {
        assertEquals("t0k", TokenCompare.bearer("Bearer t0k"))
        assertEquals("t0k", TokenCompare.bearer("bearer   t0k "))
        assertNull(TokenCompare.bearer("Basic t0k"))
        assertNull(TokenCompare.bearer("Bearer"))
        assertNull(TokenCompare.bearer(null))
    }

    @Test fun originValidation() {
        val v = OriginValidator { setOf("phone.tailnet.ts.net") }
        assertTrue(v.isAllowed(null))
        assertTrue(v.isAllowed("http://localhost:3000"))
        assertTrue(v.isAllowed("http://127.0.0.1"))
        assertTrue(v.isAllowed("http://[::1]:8765"))
        assertTrue(v.isAllowed("http://100.101.102.103:8765"))
        assertTrue(v.isAllowed("https://phone.tailnet.ts.net"))
        assertFalse(v.isAllowed("http://evil.example.com"))
        assertFalse(v.isAllowed("http://1.2.3.4.evil.com"))
        assertFalse(v.isAllowed("null"))
        assertFalse(v.isAllowed("not a url"))
    }
}
