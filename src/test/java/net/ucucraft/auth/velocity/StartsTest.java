package net.ucucraft.auth.velocity;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.ucucraft.auth.Conf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StartsTest {
    @TempDir Path dir;
    private final List<String> warnings = new ArrayList<>();

    private Starts starts(String season, String... ids) {
        var s = new Starts(dir.resolve("starts.properties"), warnings::add);
        List<Map<?, ?>> places = new ArrayList<>();
        for (String id : ids) places.add(Map.of("id", id));
        s.configure(new Conf(Map.of("proxy", Map.of("starts", Map.of("season", season, "places", places))), Map.of()));
        return s;
    }

    @Test
    void choicesAreKeptPerServerAndSeason() {
        UUID a = UUID.randomUUID();
        starts("1", "north", "south").choose(a, "main", "north");
        var again = starts("1", "north", "south");
        assertEquals("north", again.of(a, "main"));
        assertNull(again.of(a, "test"));
        assertNull(again.of(UUID.randomUUID(), "main"));
        assertNull(starts("2", "north", "south").of(a, "main"), "a new season asks again");
        assertNull(starts("1", "south").of(a, "main"), "a place that is gone is asked again");
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void withoutPlacesNobodyIsAsked() {
        assertTrue(starts("1").places().isEmpty());
        assertEquals(1, starts("1", "north", "north", "").places().size());
        assertEquals(2, warnings.size());
    }
}
