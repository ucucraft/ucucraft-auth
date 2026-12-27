package net.ucucraft.auth.lobbyserver;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArenaTest {
    private final HubPlan plan = new HubPlan();
    private final HubPlan.Arena arena = plan.arena;

    private String at(int x, int y, int z) {
        return plan.blocks.get(new HubPlan.Cell(x, y, z));
    }

    @Test void theFloorIsWholeClearAndNotSlippery() {
        for (int x = -arena.radius(); x <= arena.radius(); x++)
            for (int z = -arena.radius(); z <= arena.radius(); z++) {
                if (Math.hypot(x, z) > arena.radius()) continue;
                String floor = at(arena.x() + x, HubPlan.TOP, arena.z() + z);
                assertNotNull(floor);
                assertFalse(floor.contains("ice"), floor);
                for (int y = 1; y <= 8; y++) assertNull(at(arena.x() + x, HubPlan.TOP + y, arena.z() + z), x + " " + y + " " + z);
            }
    }

    @Test void fightersStartOnTheFloorAndTheWallHasGaps() {
        for (HubPlan.Cell c : arena.starts()) assertTrue(arena.holds(c.x() + 0.5, c.y(), c.z() + 0.5));
        int gaps = 0, walls = 0;
        for (int d = 0; d < 360; d++) {
            double a = Math.toRadians(d);
            if (at(arena.x() + (int) Math.round(Math.cos(a) * 14), HubPlan.TOP + 1, arena.z() + (int) Math.round(Math.sin(a) * 14)) == null) gaps++;
            else walls++;
        }
        assertTrue(gaps > 90 && walls > 90, gaps + " open, " + walls + " walled");
    }

    @Test void theEntryIsOnTheIslandAndOffTheArenaAndTheCourses() {
        HubPlan.Pad e = arena.entry();
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) assertNotNull(at(e.x() + x, HubPlan.TOP, e.z() + z));
        // Where the feather leads: ground, room to stand, not on the plate again.
        int x = e.x() - 2, z = e.z() - 4;
        assertNotNull(at(x, HubPlan.TOP, z));
        assertNull(at(x, HubPlan.TOP + 1, z));
        assertNull(at(x, HubPlan.TOP + 2, z));
        assertFalse(e.holds(e.x() - 1.5, HubPlan.TOP + 1, e.z() - 3.5));
        for (var course : plan.courses())
            for (var p : course.pads()) {
                assertFalse(arena.holds(p.x() + 0.5, p.y() + 1, p.z() + 0.5));
                assertFalse(e.holds(p.x() + 0.5, p.y() + 1, p.z() + 0.5));
                assertNotEquals("minecraft:packed_ice", at(p.x(), p.y(), p.z()));
            }
    }

    @Test void hitsAreVanillas() {
        assertEquals(1, SwordRules.charge(13));
        assertFalse(SwordRules.strong(SwordRules.charge(10)));
        assertTrue(SwordRules.strong(SwordRules.charge(11)));
        // Sharpness II makes 7 into 8.5 and a critical hit 12. Diamond armour lets 28.5 and 32 percent through, its Protection 36 percent of that.
        assertEquals(0.872, SwordRules.afterArmour(SwordRules.damage(1, false)), 0.01);
        assertEquals(1.382, SwordRules.afterArmour(SwordRules.damage(1, true)), 0.01);
        assertTrue(SwordRules.damage(SwordRules.charge(1), false) < 2, "clicking fast is weak");
        assertTrue(SwordRules.knockback(true, true)[0] > SwordRules.knockback(false, true)[0]);
    }

    @Test void theMostWinsComeFirst(@TempDir Path dir) {
        UUID a = new UUID(0, 1), b = new UUID(0, 2);
        Records r = new Records(dir.resolve("times"));
        r.point("arena", a, "Ann");
        r.point("arena", b, "Bob");
        r.point("arena", b, "Bob");
        Records again = new Records(dir.resolve("times"));
        assertEquals("Bob", again.top("arena", 1).getFirst().name());
        assertEquals(-2, again.of("arena", b).millis());
    }
}
