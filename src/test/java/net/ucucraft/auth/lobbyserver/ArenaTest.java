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
            if (at(arena.x() + (int) Math.round(Math.cos(a) * (arena.radius() + 1)), HubPlan.TOP + 1, arena.z() + (int) Math.round(Math.sin(a) * (arena.radius() + 1))) == null) gaps++;
            else walls++;
        }
        assertTrue(gaps > 90 && walls > 90, gaps + " open, " + walls + " walled");
    }

    @Test void theEntryIsOnTheIslandAndOffTheArenaAndTheCourses() {
        HubPlan.Pad e = arena.entry();
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) assertNotNull(at(e.x() + x, HubPlan.TOP, e.z() + z));
        // Where the feather leads: ground, room to stand, not on the plate again.
        int x = arena.exit().x(), z = arena.exit().z();
        assertNotNull(at(x, HubPlan.TOP, z));
        assertNull(at(x, HubPlan.TOP + 1, z));
        assertNull(at(x, HubPlan.TOP + 2, z));
        assertFalse(e.holds(x + 0.5, HubPlan.TOP + 1, z + 0.5));
        for (var course : plan.courses())
            for (var p : course.pads()) {
                assertFalse(arena.holds(p.x() + 0.5, p.y() + 1, p.z() + 0.5));
                assertFalse(e.holds(p.x() + 0.5, p.y() + 1, p.z() + 0.5));
                assertNotEquals("minecraft:packed_ice", at(p.x(), p.y(), p.z()));
            }
    }

    @Test void hitsAreVanillas() {
        var sword = AxeRules.Weapon.SWORD;
        var axe = AxeRules.Weapon.AXE;
        assertEquals(1, sword.charge(13));
        assertFalse(AxeRules.strong(sword.charge(10)));
        assertTrue(AxeRules.strong(sword.charge(11)));
        assertFalse(AxeRules.strong(axe.charge(17)));
        assertTrue(AxeRules.strong(axe.charge(18)));
        // Diamond armour without enchantments: 27, 28.9 and 33.5 percent of 7, 9 and 13.5 get through.
        assertEquals(1.89, AxeRules.afterArmour(sword.damage(1, false)), 0.01);
        assertEquals(2.61, AxeRules.afterArmour(axe.damage(1, false)), 0.01);
        assertEquals(4.52, AxeRules.afterArmour(axe.damage(1, true)), 0.01);
        assertTrue(sword.damage(sword.charge(1), false) < 2, "clicking fast is weak");
        assertTrue(AxeRules.knockback(true, true)[0] > AxeRules.knockback(false, true)[0]);
    }

    @Test void aShieldCoversTheFront() {
        // Yaw 0 looks along z, 90 against x.
        assertTrue(AxeRules.faces(0, 0, 1));
        assertFalse(AxeRules.faces(0, 0, -1));
        assertTrue(AxeRules.faces(0, 5, 1));
        assertTrue(AxeRules.faces(90, -1, 0));
        assertFalse(AxeRules.faces(270, -1, 0));
    }

    @Test void arrowsAreVanillas() {
        assertEquals(1, AxeRules.draw(20));
        assertTrue(AxeRules.draw(2) < 0.1 && AxeRules.draw(3) > 0.1);
        assertEquals(6, AxeRules.arrow(AxeRules.BOW, false, 0.99));
        assertEquals(6, AxeRules.arrow(AxeRules.BOW, true, 0));
        assertEquals(10, AxeRules.arrow(AxeRules.BOW, true, 0.99));
        assertEquals(11, AxeRules.arrow(AxeRules.CROSSBOW, true, 0.99));
    }

    @Test void theArenaIsClearOfTheRest() {
        // Nothing of the plaza's island, the courses or the crystals around it within reach of the wall.
        for (var course : plan.courses())
            for (var p : course.pads()) assertTrue(Math.hypot(p.x() - arena.x(), p.z() - arena.z()) > arena.radius() + 3, p.toString());
        assertTrue(arena.z() - arena.radius() > HubPlan.RADIUS + 10);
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
