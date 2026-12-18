package net.ucucraft.auth;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class PasswordsTest {
    @Test void rightPasswordPasses() {
        String hash = Passwords.hash("correct horse", 1000);
        assertTrue(Passwords.verify("correct horse", hash));
        assertFalse(Passwords.verify("correct hors", hash));
        assertFalse(Passwords.verify("Correct horse", hash));
    }

    @Test void saltedAndVersioned() {
        String a = Passwords.hash("same", 1000);
        String b = Passwords.hash("same", 1000);
        assertNotEquals(a, b);
        assertTrue(a.startsWith("pbkdf2-sha256$1000$"));
        assertEquals(4, a.split("\\$").length);
    }

    @Test void defaultWorkFactorIsStored() {
        String hash = Passwords.hash("pw-for-the-test");
        assertTrue(hash.startsWith("pbkdf2-sha256$" + Passwords.ITERATIONS + "$"));
        assertTrue(Passwords.verify("pw-for-the-test", hash));
    }

    @Test void garbageNeverPasses() {
        assertFalse(Passwords.verify("x", null));
        assertFalse(Passwords.verify(null, Passwords.hash("x", 1000)));
        assertFalse(Passwords.verify("x", ""));
        assertFalse(Passwords.verify("x", "pbkdf2-sha256$abc$def$ghi"));
        assertFalse(Passwords.verify("x", "md5$1$2$3"));
    }
}
