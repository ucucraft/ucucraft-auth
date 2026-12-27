package net.ucucraft.auth.lobbyserver;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Every jump of both courses can be made, by vanilla's movement numbers. */
class HubPlanTest {
    private final HubPlan plan = new HubPlan();

    /** Blocks covered by the time the feet come back down to the given rise, with pushes in blocks per tick; -1 if never that high. */
    private static double reach(double rise, double up, double forward) {
        double y = 0, vy = 0.42 + up, x = 0, vx = 0.28 * 0.546 + 0.13 + 0.2 + forward;
        boolean above = false;
        for (int t = 0; t < 200; t++) {
            y += vy;
            x += vx;
            if (y >= rise) above = true;
            else if (above) return x - vx;
            else if (vy < 0) return -1;
            vy = (vy - 0.08) * 0.98;
            vx = vx * 0.91 + 0.0255;
        }
        return x;
    }

    @Test void classicNeedsOnlySprintJumps() {
        var pads = plan.classic.pads();
        for (int i = 1; i < pads.size(); i++) {
            var a = pads.get(i - 1);
            var b = pads.get(i);
            int rise = b.y() - a.y();
            assertTrue(rise == 0 || rise == 1, "rise at " + i);
            double gap = a.gap(b);
            assertTrue(gap >= 1 && gap <= reach(rise, 0, 0), "jump " + i + " is " + gap + ", reach " + reach(rise, 0, 0));
        }
        assertTrue(pads.getLast().checkpoint());
    }

    @Test void windRunNeedsNoMoreThanOneToyAtATime() {
        var pads = plan.wind.pads();
        int needToy = 0;
        for (int i = 1; i < pads.size(); i++) {
            var a = pads.get(i - 1);
            var b = pads.get(i);
            int rise = b.y() - a.y();
            double gap = a.gap(b);
            // Three quarters of a burst at the feet, or a level lunge, each with some room to spare.
            boolean lunge = gap <= reach(rise, 0, 1.374) * 0.85;
            boolean wind = rise + 1 <= peak(0.75) && gap <= reach(rise, 0.75, 0) * 0.85;
            assertTrue(lunge || wind, "jump " + i + ": gap " + gap + ", rise " + rise);
            if (gap > reach(rise, 0, 0)) needToy++;
        }
        assertTrue(needToy >= 10, "only " + needToy + " jumps need a toy");
    }

    private static double peak(double up) {
        double y = 0, vy = 0.42 + up;
        while (vy > 0) {
            y += vy;
            vy = (vy - 0.08) * 0.98;
        }
        return y;
    }

    /** Standing room on every pad, and air above it to jump in; plates are not in the way. */
    @Test void nothingHangsOverThePads() {
        for (var course : plan.courses())
            for (var p : course.pads())
                for (int x = -p.radius(); x <= p.radius(); x++)
                    for (int z = -p.radius(); z <= p.radius(); z++)
                        for (int up = 1; up <= (course.toys() ? 8 : 4); up++) {
                            String block = plan.blocks.get(new HubPlan.Cell(p.x() + x, p.y() + up, p.z() + z));
                            assertTrue(block == null || up == 1 && block.contains("pressure_plate"), course.id() + " " + p + ": " + block + " at +" + up);
                        }
    }

    @Test void theLogoIsWholeAndInView() {
        for (String row : HubLogo.ROWS) {
            assertEquals(HubLogo.ROWS[0].length(), row.length());
            for (char c : row.toCharArray()) assertTrue(c == '.' || HubLogo.BLOCKS.containsKey(c), "no block for " + c);
        }
        // Within seven chunks of the spawn, so most view distances show it.
        assertTrue(Math.hypot(HubLogo.ROWS[0].length() / 2.0, HubPlan.LOGO_Z - 9.5) < 7 * 16);
    }

    @Test void nothingIsFromTheEndAndThePlazaIsNotSlippery() {
        plan.blocks.forEach((cell, block) -> {
            assertFalse(block.matches(".*(end_|purpur|chorus|obsidian).*"), block);
            if (cell.y() == HubPlan.TOP && Math.hypot(cell.x(), cell.z()) < HubPlan.PLAZA) assertFalse(block.endsWith("ice"), block);
        });
    }

    @Test void playersLandOnThePlaza() {
        for (int x = -3; x <= 3; x++)
            for (int z = 7; z <= 12; z++) {
                assertNotNull(plan.blocks.get(new HubPlan.Cell(x, HubPlan.TOP, z)));
                assertNull(plan.blocks.get(new HubPlan.Cell(x, HubPlan.TOP + 1, z)));
            }
    }
}
