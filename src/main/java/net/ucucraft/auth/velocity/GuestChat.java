package net.ucucraft.auth.velocity;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What players who have not logged in yet may say in the lobby, so someone stuck there can ask for
 * help. A password typed into chat must not show, so whatever could be one is held back.
 */
final class GuestChat {
    enum Verdict { SHOW, PASSWORD, TOO_FAST }

    private static final int LONGEST = 200;
    private static final long PAUSE = 1500;
    /** Words of the login commands and of talk about a password; a password may stand next to them. */
    private static final List<String> COMMANDS = List.of("login", "log", "l", "register", "reg", "logn", "regist", "логін", "пароль", "паролі", "password", "pass", "passwd", "pwd");

    private final Map<UUID, Long> last = new ConcurrentHashMap<>();

    Verdict check(UUID player, String text, long now) {
        if (secret(text)) return Verdict.PASSWORD;
        Long before = last.get(player);
        if (before != null && now - before < PAUSE) return Verdict.TOO_FAST;
        last.put(player, now);
        return Verdict.SHOW;
    }

    void forget(UUID player) {
        last.remove(player);
    }

    static String clean(String text) {
        String t = text.strip();
        return t.length() <= LONGEST ? t : t.substring(0, LONGEST) + "...";
    }

    /** Whether a password may be in it. Rather too often: the player is told and can put it another way. */
    static boolean secret(String text) {
        String[] words = text.strip().toLowerCase(Locale.ROOT).split("\\s+");
        // /register's two passwords without the command, or one long word on its own.
        if (words.length > 1 && Arrays.stream(words).distinct().count() == 1 && words[0].length() > 3) return true;
        if (words.length == 1 && words[0].length() >= 8) return true;
        for (String word : words) {
            String bare = word.replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "");
            if (words.length > 1 && COMMANDS.contains(bare)) return true;
            // Letters with digits or signs inside, as passwords have and words don't.
            if (bare.length() >= 6 && bare.matches(".*\\p{L}.*") && bare.matches(".*[^\\p{L}'’ʼ-].*")) return true;
            if (bare.length() >= 8 && bare.matches("\\d+")) return true;
        }
        return false;
    }
}
