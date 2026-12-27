package net.ucucraft.auth.lobbyserver;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Every player's best parkour times, kept in a file so they outlive the proxy: one line for each,
 * {@code <course>.<uuid>=<milliseconds> <name>}, or minus the points in the arena. JDK types only, so tests can load it.
 */
final class Records {

    record Time(UUID player, String name, long millis) {}

    private static final Logger LOG = Logger.getLogger("UcucraftAuth");

    /** Null keeps the times in memory only. */
    private final Path file;
    private final Map<String, Map<UUID, Time>> best = new HashMap<>();

    Records(Path file) {
        this.file = file;
        if (file == null || !Files.isRegularFile(file)) return;
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(file)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            LOG.warning("Could not read the parkour times in " + file + ": " + e);
            return;
        }
        for (String key : p.stringPropertyNames()) {
            try {
                int dot = key.indexOf('.');
                String[] value = p.getProperty(key).split(" ", 2);
                UUID id = UUID.fromString(key.substring(dot + 1));
                times(key.substring(0, dot)).put(id, new Time(id, value[1], Long.parseLong(value[0])));
            } catch (RuntimeException e) {
                LOG.warning("Skipped a parkour time that can't be read: " + key);
            }
        }
    }

    private Map<UUID, Time> times(String course) {
        return best.computeIfAbsent(course, c -> new HashMap<>());
    }

    /** The player's best on the course, or null. */
    synchronized Time of(String course, UUID player) {
        return times(course).get(player);
    }

    /** The fastest players, best first. */
    synchronized List<Time> top(String course, int count) {
        return times(course).values().stream().sorted(Comparator.comparingLong(Time::millis).thenComparing(Time::name)).limit(count).toList();
    }

    /** Keeps the time if it beats the player's best; whether it did. */
    synchronized boolean add(String course, UUID player, String name, long millis) {
        Time own = times(course).get(player);
        if (own != null && own.millis() <= millis) return false;
        times(course).put(player, new Time(player, name, millis));
        save();
        return true;
    }

    /** One more point for the player in a game where the most win. Kept below zero, so that the best still comes first. */
    synchronized void point(String game, UUID player, String name) {
        Time own = times(game).get(player);
        times(game).put(player, new Time(player, name, (own == null ? 0 : own.millis()) - 1));
        save();
    }

    private void save() {
        if (file == null) return;
        Properties p = new Properties();
        best.forEach((course, times) -> times.forEach((id, t) -> p.setProperty(course + "." + id, t.millis() + " " + t.name())));
        Path fresh = file.resolveSibling(file.getFileName() + ".new");
        try {
            try (Writer out = Files.newBufferedWriter(fresh)) {
                p.store(out, "Best parkour times in the lobby");
            }
            Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOG.warning("Could not save the parkour times: " + e);
        }
    }
}
