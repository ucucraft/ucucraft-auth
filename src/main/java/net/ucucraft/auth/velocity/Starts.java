package net.ucucraft.auth.velocity;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Consumer;
import net.ucucraft.auth.Conf;

/**
 * Where players start on a game server: the places of proxy.starts, which the lobby offers before a
 * player's first visit, and what each one chose there. The game server knows the coordinates
 * (Utils' spawn-choice); the two share only the ids.
 */
final class Starts {
    /** Title and lore are MiniMessage; icon is an item id. */
    record Place(String id, String title, List<String> lore, String icon, List<Integer> slots, boolean recommended) {}

    /** Stands for a place when a returning player stays where they were. */
    private static final String KEEP = "-";
    /** The slots of the map in the menu: five rows of a chest. */
    private static final int MAP_SLOTS = 45;

    private final Path file;
    private final Consumer<String> warn;
    /** Place ids by season, server and player: 1.main.uuid. */
    private final Properties chosen = new Properties();
    /** Read on the lobby's threads. */
    private volatile List<Place> places = List.of();
    private volatile boolean map;
    private String season = "1";

    Starts(Path file, Consumer<String> warn) {
        this.file = file;
        this.warn = warn;
        if (!Files.isRegularFile(file)) return;
        try (Reader in = Files.newBufferedReader(file)) {
            chosen.load(in);
        } catch (IOException | IllegalArgumentException e) {
            warn.accept("Could not read " + file + ": " + e.getMessage());
        }
    }

    void configure(Conf c) {
        season = c.string("proxy.starts.season", "1").strip();
        var out = new ArrayList<Place>();
        for (Map<?, ?> m : c.sections("proxy.starts.places")) {
            String id = m.get("id") == null ? "" : String.valueOf(m.get("id")).strip();
            if (id.isEmpty() || out.stream().anyMatch(p -> p.id().equals(id))) {
                warn.accept("A proxy.starts.places entry needs an id of its own: " + m);
                continue;
            }
            List<String> lore = m.get("lore") instanceof List<?> l ? l.stream().map(String::valueOf).toList()
                : m.get("lore") == null ? List.of() : List.of(String.valueOf(m.get("lore")));
            out.add(new Place(id, m.get("title") == null ? id : String.valueOf(m.get("title")), lore,
                m.get("icon") == null ? "grass_block" : String.valueOf(m.get("icon")), slots(id, m.get("slots")),
                Boolean.TRUE.equals(m.get("recommended"))));
        }
        boolean wanted = c.bool("proxy.starts.map", false) && !out.isEmpty();
        var all = out.stream().flatMap(p -> p.slots().stream()).toList();
        map = wanted && out.stream().noneMatch(p -> p.slots().isEmpty()) && all.stream().distinct().count() == all.size();
        if (wanted && !map) warn.accept("proxy.starts.map needs slots for every place, none of them shared; the menu goes without the map.");
        places = List.copyOf(out);
    }

    private List<Integer> slots(String id, Object raw) {
        if (!(raw instanceof List<?> l)) return List.of();
        var out = new ArrayList<Integer>();
        for (Object o : l) {
            if (o instanceof Number n && n.intValue() >= 0 && n.intValue() < MAP_SLOTS) out.add(n.intValue());
            else warn.accept("proxy.starts.places " + id + ": slots go from 0 to " + (MAP_SLOTS - 1) + ", not " + o + ".");
        }
        return List.copyOf(out);
    }

    /** Whether the menu is the picture of the world, with each place's slots its region. */
    boolean map() {
        return map;
    }

    String season() {
        return season;
    }

    List<Place> places() {
        return places;
    }

    boolean known(String id) {
        return places.stream().anyMatch(p -> p.id().equals(id));
    }

    /** What the player chose on this server this season; null when they have yet to, or the place is gone. */
    String of(UUID player, String server) {
        String id = chosen.getProperty(key(player, server));
        return id != null && known(id) ? id : null;
    }

    /** Whether the player has nothing left to answer this season: a place, or staying where they were. */
    boolean decided(UUID player, String server) {
        return KEEP.equals(chosen.getProperty(key(player, server))) || of(player, server) != null;
    }

    /** Whether the player has started on this server before, so they have somewhere to go back to. */
    boolean returning(UUID player, String server) {
        return chosen.stringPropertyNames().stream().anyMatch(k -> k.endsWith("." + server + "." + player));
    }

    void keep(UUID player, String server) {
        choose(player, server, KEEP);
    }

    void choose(UUID player, String server, String id) {
        chosen.setProperty(key(player, server), id);
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer out = Files.newBufferedWriter(tmp)) {
                chosen.store(out, "Where players start: season.server.player = place");
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            warn.accept("Could not write " + file + ": " + e.getMessage());
        }
    }

    private String key(UUID player, String server) {
        return season + "." + server + "." + player;
    }
}
