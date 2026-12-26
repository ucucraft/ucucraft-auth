package net.ucucraft.auth.velocity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.ucucraft.auth.Conf;

/**
 * A game server the lobby leads to. {@code only} names the players let in, everybody when empty.
 * Title and lore are MiniMessage; icon is an item id.
 */
record Destination(String server, String title, List<String> lore, String icon, List<String> only) {

    boolean admits(String player) {
        return only.isEmpty() || only.stream().anyMatch(n -> n.equalsIgnoreCase(player));
    }

    /** proxy.servers, or the one server of proxy.game when that list is empty. */
    static List<Destination> read(Conf c, Consumer<String> warn) {
        var out = new ArrayList<Destination>();
        for (Map<?, ?> m : c.sections("proxy.servers")) {
            if (m.get("server") == null) {
                warn.accept("A proxy.servers entry needs server, its name in velocity.toml: " + m);
                continue;
            }
            String server = String.valueOf(m.get("server"));
            if (out.stream().anyMatch(d -> d.server().equals(server))) {
                warn.accept("proxy.servers lists " + server + " twice; the first entry counts.");
                continue;
            }
            List<String> only = strings(m.get("only"));
            // An empty list written out is a mistake or "nobody", never "everybody".
            if (m.containsKey("only") && only.isEmpty()) only = List.of("");
            out.add(new Destination(server, m.get("title") == null ? server : String.valueOf(m.get("title")),
                strings(m.get("lore")), m.get("icon") == null ? "compass" : String.valueOf(m.get("icon")), only));
        }
        if (out.isEmpty()) {
            String game = c.string("proxy.game", "game");
            out.add(new Destination(game, game, List.of(), "compass", List.of()));
        }
        return List.copyOf(out);
    }

    private static List<String> strings(Object o) {
        if (o instanceof List<?> l) return l.stream().map(String::valueOf).toList();
        return o == null ? List.of() : List.of(String.valueOf(o));
    }
}
