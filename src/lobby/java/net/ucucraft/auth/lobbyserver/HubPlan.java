package net.ucucraft.auth.lobbyserver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Where everything in the built-in hub stands: an End island with a plaza, obsidian spires around
 * it, two parkour courses and the sword arena, an ice island in the logo's colours. Only JDK types, so tests can check that every jump can be made.
 */
final class HubPlan {

    record Cell(int x, int y, int z) {}

    /** A square platform; y is its top block, players stand at y + 1. Every checkpoint counts, in order. */
    record Pad(int x, int y, int z, int radius, boolean checkpoint) {
        /** Whether feet at this height and place stand on it (0.3: half a player's width). */
        boolean holds(double px, double py, double pz) {
            return Math.abs(py - (y + 1)) < 0.6 && px > x - radius - 0.3 && px < x + radius + 1.3 && pz > z - radius - 0.3 && pz < z + radius + 1.3;
        }

        /** Blocks of air between the edges of two pads. */
        double gap(Pad o) {
            int gx = Math.max(0, Math.abs(o.x - x) - radius - o.radius - 1), gz = Math.max(0, Math.abs(o.z - z) - radius - o.radius - 1);
            return Math.hypot(gx, gz);
        }
    }

    /** The first pad is the start and the last the finish. */
    record Course(String id, boolean toys, List<Pad> pads) {}

    /** The sword arena: a round floor, the plate that leads there and where fighters start (their feet). */
    record Arena(int x, int z, int radius, Pad entry, List<Cell> starts) {
        /** Whether feet at this place stand on its floor. */
        boolean holds(double px, double py, double pz) {
            return Math.abs(py - (TOP + 1)) < 1.6 && Math.hypot(px - x - 0.5, pz - z - 0.5) < radius + 1;
        }
    }

    static final int TOP = 64;
    static final int RADIUS = 26;
    static final int PLAZA = 13;
    static final int SPIRES = 6;

    final Map<Cell, String> blocks = new HashMap<>();
    final List<Cell> crystals = new ArrayList<>();
    final Course classic;
    final Course wind;
    final Arena arena;

    HubPlan() {
        island();
        spires();
        classic = classic();
        wind = wind();
        build(classic, "minecraft:purpur_block", "minecraft:pearlescent_froglight");
        build(wind, "minecraft:end_stone_bricks", "minecraft:verdant_froglight");
        arena = arena();
    }

    List<Course> courses() {
        return List.of(classic, wind);
    }

    private void set(int x, int y, int z, String block) {
        blocks.put(new Cell(x, y, z), block);
    }

    private static double wobble(double a) {
        return Math.sin(a * 3) * 1.8 + Math.cos(a * 5 + 1) * 1.2 + Math.sin(a * 11) * 0.6;
    }

    // ------------------------------------------------------------------ scenery

    private void island() {
        for (int x = -RADIUS - 5; x <= RADIUS + 5; x++) {
            for (int z = -RADIUS - 5; z <= RADIUS + 5; z++) {
                double r = Math.hypot(x, z), edge = RADIUS + wobble(Math.atan2(z, x));
                if (r > edge) continue;
                double in = 1 - r / edge;
                int depth = 2 + (int) (Math.sqrt(in) * 17 + Math.sin(x * 0.9) * Math.cos(z * 0.8) * 2.5 * in);
                for (int y = TOP - depth; y < TOP; y++) set(x, y, z, "minecraft:end_stone");
                set(x, TOP, z, ground(x, z, r));
            }
        }
        // Lit pillars around the plaza. The pool in the middle is end portal, a window of stars one block deep.
        for (int i = 0; i < 8; i++) {
            double a = Math.PI / 4 * i + Math.PI / 8;
            int x = (int) Math.round(Math.cos(a) * 16), z = (int) Math.round(Math.sin(a) * 16), h = 5 + i % 2 * 2;
            for (int y = 1; y <= h; y++) set(x, TOP + y, z, "minecraft:purpur_pillar[axis=y]");
            set(x, TOP + h + 1, z, "minecraft:pearlescent_froglight[axis=y]");
            set(x, TOP + h + 2, z, "minecraft:end_rod[facing=up]");
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) set(x + d[0], TOP + 1, z + d[1], "minecraft:purpur_slab[type=bottom]");
        }
        // Clear of the pillars (every 45 degrees from 22.5) and of the two starts (east and west).
        int[][] trees = {{4, 21, 6}, {-5, 20, 4}, {15, 15, 5}, {-15, 14, 7}, {5, -21, 5}, {-4, -20, 7}, {15, -15, 4}, {-14, -15, 6}};
        for (int[] t : trees) chorus(t[0], t[1], t[2]);
    }

    private static String ground(int x, int z, double r) {
        if (r < 2.6) return "minecraft:end_portal";
        if (r < 3.8) return "minecraft:crying_obsidian";
        if (r > PLAZA) return "minecraft:end_stone";
        if (Math.abs(r - PLAZA + 0.5) < 0.5 || Math.abs(r - 7.5) < 0.5) return "minecraft:purpur_block";
        if ((Math.abs(x) == 5 && Math.abs(z) == 5) || (Math.abs(x) == 10 && z == 0) || (x == 0 && Math.abs(z) == 10)) return "minecraft:pearlescent_froglight[axis=y]";
        if (x == 0 || z == 0) return "minecraft:purpur_pillar[axis=" + (x == 0 ? "z" : "x") + "]";
        return "minecraft:end_stone_bricks";
    }

    private void chorus(int x, int z, int height) {
        int branch = height / 2 + 1;
        for (int y = 1; y <= height; y++)
            set(x, TOP + y, z, "minecraft:chorus_plant[down=true,up=true" + (y == branch ? ",east=true" : "") + "]");
        set(x, TOP + height + 1, z, "minecraft:chorus_flower[age=5]");
        set(x + 1, TOP + branch, z, "minecraft:chorus_plant[west=true,up=true]");
        set(x + 1, TOP + branch + 1, z, "minecraft:chorus_flower[age=5]");
    }

    private void spires() {
        for (int i = 0; i < SPIRES; i++) {
            double a = Math.PI * 2 / SPIRES * i + Math.PI / SPIRES;
            int cx = (int) Math.round(Math.cos(a) * 48), cz = (int) Math.round(Math.sin(a) * 48), top = TOP + 18 + i * 5 % 17;
            for (int y = TOP - 26; y <= top; y++) {
                double r = y < TOP - 8 ? 3.4 * (y - (TOP - 27)) / 18.0 : 3.4;
                for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
                    if (Math.hypot(x, z) > r) continue;
                    set(cx + x, y, cz + z, (x * 7 + y * 3 + z * 5) % 11 == 0 ? "minecraft:crying_obsidian" : "minecraft:obsidian");
                }
            }
            set(cx, top + 1, cz, "minecraft:bedrock");
            crystals.add(new Cell(cx, top + 2, cz));
        }
    }

    // ------------------------------------------------------------------ parkour

    /** Sprint jumps up and around the island, most of the way round. */
    private static Course classic() {
        List<Pad> pads = new ArrayList<>();
        pads.add(new Pad(23, TOP, 0, 1, true));
        double angle = 0;
        for (int i = 1; i <= 44; i++) {
            Pad from = pads.getLast();
            boolean checkpoint = i % 11 == 0;
            int radius = checkpoint ? 1 : 0, y = from.y() + (i % 5 == 2 || i % 5 == 4 || checkpoint ? 1 : 0);
            // Harder as it goes: wider gaps, never more than a sprint jump covers.
            double widest = y > from.y() ? (i < 22 ? 2.3 : 2.9) : (i < 22 ? 2.5 : 3.2);
            double r = Math.min(36, 25.5 + i * 1.5) + (i < 5 ? 0 : Math.sin(i * 1.7) * 1.5);
            Pad next = null;
            for (double step = 0.3; step > 0; step -= 0.004) {
                next = new Pad((int) Math.round(Math.cos(angle + step) * r), y, (int) Math.round(Math.sin(angle + step) * r), radius, checkpoint);
                if (from.gap(next) <= widest) {
                    angle += step;
                    break;
                }
            }
            pads.add(next);
        }
        return new Course("classic", false, pads);
    }

    /** Wide gaps for the spear and high ledges for wind charges, far out over the void. */
    private static Course wind() {
        List<Pad> pads = new ArrayList<>();
        pads.add(new Pad(-23, TOP, 0, 1, true));
        // Angle in degrees, distance from the middle, blocks up from the pad before.
        double[][] at = {{180, 34, 0}, {180, 45, 0}, {181, 53, 4}, {186, 62, 0}, {196, 62, 0}, {203, 62, 5}, {213, 62, 0},
            {220, 62, 4}, {230, 63, 0}, {239, 62, 2}, {246, 62, 5}, {256, 62, 0}, {265, 62, 2}, {272, 62, 5}, {282, 61, 1}};
        for (int i = 0; i < at.length; i++) {
            double a = Math.toRadians(at[i][0]);
            boolean last = i == at.length - 1;
            pads.add(new Pad((int) Math.round(Math.cos(a) * at[i][1]), pads.getLast().y() + (int) at[i][2], (int) Math.round(Math.sin(a) * at[i][1]),
                last ? 3 : i % 4 == 3 ? 2 : 1, last || i % 4 == 3));
        }
        return new Course("wind", true, pads);
    }

    // ------------------------------------------------------------------ the arena

    private static final String ICE = "minecraft:packed_ice", DEEP_ICE = "minecraft:blue_ice", SNOW = "minecraft:snow_block",
        DARK = "minecraft:polished_blackstone_bricks", LEAVES = "minecraft:flowering_azalea_leaves[persistent=true]";

    /** Between two spires, past the parkour, straight ahead from the plate: the logo as an island. */
    private Arena arena() {
        int cx = 29, cz = 50, radius = 13;
        for (int x = -radius - 2; x <= radius + 2; x++) {
            for (int z = -radius - 2; z <= radius + 2; z++) {
                double r = Math.hypot(x, z);
                if (r > radius + 1.5) continue;
                boolean rim = r > radius;
                set(cx + x, TOP, cz + z, rim ? DARK : floor(x, z));
                // Glass on top, so that nobody slides on the ice that shows through it.
                String under = letter(x, z) && (Math.floorMod(x, 4) == 0 && Math.floorMod(z, 3) == 0) ? "minecraft:sea_lantern" : z > 0 ? ICE : DEEP_ICE;
                set(cx + x, TOP - 1, cz + z, rim ? DARK : under);
                // Blackstone below, then ice that ends in icicles.
                int depth = 2 + (int) (Math.sqrt(1 - r / (radius + 2)) * 5);
                for (int y = 2; y <= depth; y++) set(cx + x, TOP - y, cz + z, DARK);
                double drip = Math.sin(x * 1.9 + z * 0.7) + Math.cos(z * 2.3 - x * 0.9);
                int ice = drip > 1.35 ? 5 + (int) ((1 - r / (radius + 2)) * 9) : drip > 0.6 ? 2 : 1;
                for (int y = 1; y <= ice; y++) set(cx + x, TOP - depth - y, cz + z, y * 2 > ice ? DEEP_ICE : ICE);
            }
        }
        // A broken wall with snow on it: the gaps are there to be pushed through.
        for (int x = -radius - 2; x <= radius + 2; x++) {
            for (int z = -radius - 2; z <= radius + 2; z++) {
                double r = Math.hypot(x, z);
                if (r <= radius || r > radius + 1.5) continue;
                int part = (int) Math.floor((Math.toDegrees(Math.atan2(z, x)) + 360 + 11.25) / 22.5) % 16;
                if (part % 2 == 1) continue;
                set(cx + x, TOP + 1, cz + z, part % 4 == 0 ? LEAVES : ICE);
                set(cx + x, TOP + 2, cz + z, part % 4 == 0 && (x + z) % 2 == 0 ? LEAVES : "minecraft:snow[layers=" + (3 + Math.floorMod(x * 5 + z * 3, 4)) + "]");
            }
        }
        for (int i = 0; i < 4; i++) {
            double a = Math.PI / 2 * i + Math.PI / 4;
            int x = cx + (int) Math.round(Math.cos(a) * (radius + 1)), z = cz + (int) Math.round(Math.sin(a) * (radius + 1));
            for (int y = 1; y <= 3; y++) set(x, TOP + y, z, DARK);
            set(x, TOP + 4, z, "minecraft:sea_lantern");
            set(x, TOP + 5, z, "minecraft:snow[layers=4]");
        }
        // The crown of crystals over the letter, behind it as seen from the plaza.
        double[][] crystals = {{90, 19, 15, 2.6}, {77, 19, 10, 1.9}, {103, 19, 10, 1.9}, {64, 18.5, 7, 1.5}, {116, 18.5, 7, 1.5}, {52, 18, 4, 1.2}, {128, 18, 4, 1.2}};
        for (double[] c : crystals) {
            double a = Math.toRadians(c[0]);
            crystal(cx + Math.cos(a) * c[1], cz + Math.sin(a) * c[1], c[2], c[3], (c[0] - 90) / 60);
        }
        List<Cell> starts = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            double a = Math.PI / 4 * i;
            starts.add(new Cell(cx + (int) Math.round(Math.cos(a) * 9), TOP + 1, cz + (int) Math.round(Math.sin(a) * 9)));
        }
        return new Arena(cx, cz, radius, gate(), List.copyOf(starts));
    }

    /** The logo's U, eleven wide and thirteen high, its top away from the plaza. */
    private static boolean letter(int x, int z) {
        return Math.abs(x) <= 5 && Math.abs(z) <= 6 && (Math.abs(x) >= 3 || z <= -4);
    }

    /** The letter from snow at the top to deep blue at the bottom, on the logo's black. */
    private static String floor(int x, int z) {
        if (!letter(x, z)) return (x + z) % 2 == 0 ? "minecraft:polished_blackstone" : DARK;
        if (z == 6 || z == 5 && Math.abs(x) != 4 || z == 4 && Math.abs(x) == 5) return SNOW;
        return z > -4 ? "minecraft:light_blue_stained_glass" : "minecraft:blue_stained_glass";
    }

    /** One tapering crystal, leaning outwards, with as much of it below the edge as an icicle. */
    private void crystal(double x, double z, double height, double width, double lean) {
        for (int y = -(int) (height * 0.6); y <= height; y++) {
            double r = y < 0 ? width * (1 + y / (height * 0.6 + 1)) : y < height * 0.55 ? width : width * (1 - (y - height * 0.55) / (height * 0.45 + 1));
            double sx = x - lean * y * 0.35, sz = z;
            for (int bx = (int) Math.floor(sx - r); bx <= sx + r; bx++) {
                for (int bz = (int) Math.floor(sz - r); bz <= sz + r; bz++) {
                    if (Math.abs(bx - sx) + Math.abs(bz - sz) > r + 0.35) continue;
                    // Light on one face and dark on the other, as drawn in the logo.
                    double face = (bx - sx) - (bz - sz) * 0.4;
                    set(bx, TOP + y, bz, y > height * 0.82 ? SNOW : face > 0.4 ? ICE : DEEP_ICE);
                }
            }
        }
    }

    /** The plate at the plaza's edge that leads to the arena, between two small pillars of ice. */
    private Pad gate() {
        Pad pad = new Pad(11, TOP, 19, 1, false);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) set(pad.x() + x, TOP, pad.z() + z, x == 0 && z == 0 ? "minecraft:sea_lantern" : "minecraft:light_blue_stained_glass");
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) set(pad.x() + x, TOP - 1, pad.z() + z, ICE);
        set(pad.x(), TOP + 1, pad.z(), "minecraft:light_weighted_pressure_plate");
        for (int side : new int[] {-1, 1}) {
            int x = pad.x() - side * 2, z = pad.z() + side;
            set(x, TOP, z, DARK);
            set(x, TOP + 1, z, DARK);
            for (int y = 2; y <= 4; y++) set(x, TOP + y, z, y == 4 ? ICE : DEEP_ICE);
            set(x, TOP + 5, z, "minecraft:snow[layers=5]");
            set(x - side, TOP + 1, z, LEAVES);
        }
        return pad;
    }

    private void build(Course course, String block, String light) {
        for (int i = 0; i < course.pads().size(); i++) {
            Pad p = course.pads().get(i);
            for (int x = -p.radius(); x <= p.radius(); x++)
                for (int z = -p.radius(); z <= p.radius(); z++) set(p.x() + x, p.y(), p.z() + z, block);
            if (p.checkpoint()) {
                set(p.x(), p.y(), p.z(), light + "[axis=y]");
                set(p.x(), p.y() + 1, p.z(), i == 0 || i == course.pads().size() - 1
                    ? "minecraft:light_weighted_pressure_plate" : "minecraft:heavy_weighted_pressure_plate");
            } else if (i % 3 == 0) {
                set(p.x(), p.y() - 1, p.z(), "minecraft:end_rod[facing=down]");
            }
        }
    }
}
