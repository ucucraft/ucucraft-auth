package net.ucucraft.auth.lobbyserver;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArenaTest {
    private final HubPlan plan = new HubPlan();

    private String at(int x, int y, int z) {
        return plan.blocks.get(new HubPlan.Cell(x, y, z));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true}) void theFloorIsWholeClearAndNotSlippery(boolean mace) {
        HubPlan.Arena arena = mace ? plan.mace : plan.arena;
        for (int x = -arena.radius(); x <= arena.radius(); x++)
            for (int z = -arena.radius(); z <= arena.radius(); z++) {
                if (Math.hypot(x, z) > arena.radius()) continue;
                String floor = at(arena.x() + x, HubPlan.TOP, arena.z() + z);
                assertNotNull(floor);
                assertFalse(floor.contains("ice"), floor);
                for (int y = 1; y <= 8; y++) assertNull(at(arena.x() + x, HubPlan.TOP + y, arena.z() + z), x + " " + y + " " + z);
            }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true}) void fightersStartOnTheFloorAndTheWallHasGaps(boolean mace) {
        HubPlan.Arena arena = mace ? plan.mace : plan.arena;
        for (HubPlan.Cell c : arena.starts()) assertTrue(arena.holds(c.x() + 0.5, c.y(), c.z() + 0.5));
        int gaps = 0, walls = 0;
        for (int d = 0; d < 360; d++) {
            double a = Math.toRadians(d);
            if (at(arena.x() + (int) Math.round(Math.cos(a) * 14), HubPlan.TOP + 1, arena.z() + (int) Math.round(Math.sin(a) * 14)) == null) gaps++;
            else walls++;
        }
        assertTrue(gaps > 90 && walls > 90, gaps + " open, " + walls + " walled");
    }

    @ParameterizedTest @ValueSource(booleans = {false, true}) void theEntryIsOnTheIslandAndOffTheArenaAndTheCourses(boolean mace) {
        HubPlan.Arena arena = mace ? plan.mace : plan.arena;
        HubPlan.Pad e = arena.entry();
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) assertNotNull(at(e.x() + x, HubPlan.TOP, e.z() + z));
        // Where the feather leads: ground, room to stand, not on the plate again.
        HubPlan.Cell out = arena.exit();
        int x = out.x(), z = out.z();
        assertNotNull(at(x, HubPlan.TOP, z));
        assertNull(at(x, HubPlan.TOP + 1, z));
        assertNull(at(x, HubPlan.TOP + 2, z));
        assertFalse(e.holds(x + 0.5, HubPlan.TOP + 1, z + 0.5));
        assertTrue(arena.outside(x, z));
        for (HubPlan.Cell c : arena.starts()) assertFalse(arena.outside(c.x() + 0.5, c.z() + 0.5));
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

    @Test void smashesAreVanillas() {
        assertEquals(1, MaceRules.charge(33));
        assertEquals(6, MaceRules.damage(1, 1.5, false), 1e-9);
        // Seven blocks: 12 + 8 for the fall, 10.5 for Density III, 6 for the mace, and half as much again for the critical hit.
        assertEquals(54.75, MaceRules.damage(1, 7, true), 1e-9);
        assertEquals(22 + 2 + 15, MaceRules.bonus(10), 1e-9);
        double seven = SwordRules.afterArmour(MaceRules.damage(1, 7, true));
        assertTrue(seven > 10 && seven < 20, "two smashes after a wind charge, not one: " + seven);
        assertTrue(SwordRules.afterArmour(MaceRules.damage(1, 0, false)) < 1);
        assertEquals(0, MaceRules.shock(4, 10));
        assertEquals(2 * MaceRules.shock(1, 4), MaceRules.shock(1, 6), 1e-9);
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
