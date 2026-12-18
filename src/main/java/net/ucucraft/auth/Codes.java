package net.ucucraft.auth;

import java.security.SecureRandom;

/** Short random codes for linking Telegram, and ids for approval requests. */
public final class Codes {
    /** No 0/O, 1/I/L, so a code typed by hand comes out right. */
    static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private Codes() {}

    public static String code(int length) {
        var out = new StringBuilder(length);
        for (int i = 0; i < length; i++) out.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return out.toString();
    }

    /** Whether text looks like a link code, ignoring case and surrounding space. */
    public static boolean looksLikeCode(String text, int length) {
        if (text == null) return false;
        String t = text.trim().toUpperCase();
        if (t.length() != length) return false;
        for (char c : t.toCharArray()) if (ALPHABET.indexOf(c) < 0) return false;
        return true;
    }
}
