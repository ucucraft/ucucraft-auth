package net.ucucraft.auth.velocity;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.ucucraft.auth.Conf;
import org.junit.jupiter.api.Test;

class DestinationTest {
    private static List<Destination> read(Map<?, ?> proxy, List<String> warnings) {
        return Destination.read(new Conf(Map.of("proxy", proxy), Map.of()), warnings::add);
    }

    @Test
    void withoutAListThereIsOneOpenServer() {
        var d = read(Map.of("game", "sea"), new ArrayList<>());
        assertEquals(1, d.size());
        assertEquals("sea", d.getFirst().server());
        assertTrue(d.getFirst().admits("Anyone"));
    }

    @Test
    void onlyNamedPlayersEnterAClosedServer() {
        var warnings = new ArrayList<String>();
        var d = read(Map.of("servers", List.of(Map.of("server", "main", "only", List.of("Mira")), Map.of("server", "test"),
            Map.of("server", "test"), Map.of("title", "no name"), Map.of("server", "shut", "only", List.of()))), warnings);
        assertEquals(List.of("main", "test", "shut"), d.stream().map(Destination::server).toList());
        assertTrue(d.get(0).admits("mira"));
        assertFalse(d.get(0).admits("Bob"));
        assertTrue(d.get(1).admits("Bob"));
        assertFalse(d.get(2).admits("Bob"), "an empty list lets nobody in");
        assertEquals(2, warnings.size());
    }
}
