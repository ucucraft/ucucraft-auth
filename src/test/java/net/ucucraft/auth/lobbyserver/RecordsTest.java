package net.ucucraft.auth.lobbyserver;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordsTest {
    private final UUID a = new UUID(0, 1), b = new UUID(0, 2);

    @Test
    void bestTimesOutliveARestart(@TempDir Path dir) {
        Path file = dir.resolve("times");
        Records r = new Records(file);
        assertTrue(r.add("classic", a, "Ann", 61_000));
        assertFalse(r.add("classic", a, "Ann", 62_000), "slower than their best");
        assertTrue(r.add("classic", b, "Bob", 59_500));
        assertTrue(r.add("wind", a, "Ann", 30_000));
        Records again = new Records(file);
        assertEquals(List.of("Bob", "Ann"), again.top("classic", 10).stream().map(Records.Time::name).toList());
        assertEquals(61_000, again.of("classic", a).millis());
        assertEquals(1, again.top("classic", 1).size());
        assertEquals(1, again.top("wind", 10).size());
    }

    @Test
    void brokenLinesAreSkipped(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("times");
        Files.writeString(file, "classic." + a + "=1000 Ann\nclassic.nobody=5\nrubbish\n");
        assertEquals(1, new Records(file).top("classic", 10).size());
    }
}
