package net.ucucraft.auth.telegram;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The relay's plain-HTTP requests between the proxy and a game server, kept private with a shared
 * secret. A request names the last update it has (after) and the time, signed with HMAC-SHA256;
 * the answer is AES-GCM sealed and bound to that request, so a copied request or answer is no use
 * to anyone without the secret. UcucraftTickets has the same class: change both together.
 */
public final class RelaySeal {
    /** Seconds a request's time may differ from the clock that checks it. */
    public static final long SKEW_SECONDS = 120;
    private static final int NONCE = 12, TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private RelaySeal() {}

    /** An HTTP answer. */
    public record Reply(int code, String reason, byte[] body) {
        public static Reply text(int code, String reason) {
            return new Reply(code, reason, reason.getBytes(StandardCharsets.US_ASCII));
        }
    }

    /** A checked request: the last update the asker has, and the signed text the answer is bound to. */
    public record Request(long after, String signed) {}

    /** The part of a query that is signed. */
    public static String signed(long after, long seconds) {
        return "after=" + after + "&t=" + seconds;
    }

    /** A whole query: the signed part and its signature. */
    public static String query(String secret, long after, long seconds) {
        String s = signed(after, seconds);
        return s + "&sig=" + sign(secret, s);
    }

    public static String sign(String secret, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The request in this query when its signature is right and its time close enough to now; else null. */
    public static Request verify(String secret, String query, long nowSeconds) {
        Long after = null, t = null;
        String sig = null;
        for (String part : (query == null ? "" : query).split("&")) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            String k = part.substring(0, eq), v = part.substring(eq + 1);
            try {
                switch (k) {
                    case "after" -> after = Long.parseLong(v);
                    case "t" -> t = Long.parseLong(v);
                    case "sig" -> sig = v;
                    default -> {}
                }
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (after == null || t == null || sig == null || Math.abs(nowSeconds - t) > SKEW_SECONDS) return null;
        String s = signed(after, t);
        if (!MessageDigest.isEqual(sign(secret, s).getBytes(StandardCharsets.US_ASCII), sig.getBytes(StandardCharsets.US_ASCII))) return null;
        return new Request(after, s);
    }

    /** nonce + ciphertext, readable only with the secret and the same bound text. */
    public static byte[] seal(String secret, byte[] plain, String bound) {
        try {
            byte[] nonce = new byte[NONCE];
            RANDOM.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key(secret), new GCMParameterSpec(TAG_BITS, nonce));
            c.updateAAD(bound.getBytes(StandardCharsets.UTF_8));
            byte[] sealed = c.doFinal(plain);
            return ByteBuffer.allocate(NONCE + sealed.length).put(nonce).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] open(String secret, byte[] sealed, String bound) throws GeneralSecurityException {
        if (sealed == null || sealed.length < NONCE + TAG_BITS / 8) throw new GeneralSecurityException("Too short");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(secret), new GCMParameterSpec(TAG_BITS, sealed, 0, NONCE));
        c.updateAAD(bound.getBytes(StandardCharsets.UTF_8));
        return c.doFinal(sealed, NONCE, sealed.length - NONCE);
    }

    private static SecretKeySpec key(String secret) throws GeneralSecurityException {
        byte[] k = MessageDigest.getInstance("SHA-256").digest(("ucucraft-relay|" + secret).getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(k, "AES");
    }
}
