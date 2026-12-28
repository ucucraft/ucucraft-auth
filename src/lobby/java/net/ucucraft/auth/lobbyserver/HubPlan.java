package net.ucucraft.auth.lobbyserver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Where everything in the built-in hub stands, in the colours of the logo: snow and ice over black
 * stone, with purple flowers. An island with a plaza, crystals of ice around it, the logo itself
 * ahead of the spawn, two parkour courses and the arenas for sword and mace. Only JDK types, so tests can check
 * that every jump can be made.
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

    /** An arena: a round floor, the plate that leads there and where fighters start (their feet). */
    record Arena(int x, int z, int radius, Pad entry, List<Cell> starts) {
        /** Whether feet at this place stand on its floor. */
        boolean holds(double px, double py, double pz) {
            return Math.abs(py - (TOP + 1)) < 1.6 && Math.hypot(px - x - 0.5, pz - z - 0.5) < radius + 1;
        }

        /** Whether this place is past the wall: on a crystal, or back on the plaza. */
        boolean outside(double px, double pz) {
            return Math.hypot(px - x - 0.5, pz - z - 0.5) > radius + 3;
        }

        /** Where the feather leads: beside the plate, towards the plaza. */
        Cell exit() {
            return new Cell(entry.x() - 2 * Integer.signum(entry.x()), TOP + 1, entry.z() - 4);
        }
    }

    static final int TOP = 64;
    static final int RADIUS = 26;
    static final int PLAZA = 13;
    static final int LOGO_Z = -72;

    final Map<Cell, String> blocks = new HashMap<>();
    final Course classic;
    final Course wind;
    final Arena arena, mace;

    HubPlan() {
        island();
        crystals();
        logo();
        classic = classic();
        wind = wind();
        build(classic, "minecraft:light_blue_concrete", "minecraft:sea_lantern");
        build(wind, "minecraft:amethyst_block", "minecraft:pearlescent_froglight[axis=y]");
        arena = arena(1, HubPlan::letter);
        mace = arena(-1, HubPlan::mace);
    }

    List<Course> courses() {
        return List.of(classic, wind);
    }

    List<Arena> arenas() {
        return List.of(arena, mace);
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
                int depth = 4 + (int) (Math.sqrt(in) * 11 + Math.sin(x * 0.9) * Math.cos(z * 0.8) * 2.5 * in);
                // Snow over ice over black stone, as on the letters, and icicles below.
                for (int y = 1; y <= depth; y++)
                    set(x, TOP - y, z, y <= 2 ? SNOW : y <= 4 ? ICE : (x * 7 + y * 3 + z * 5) % 9 == 0 ? "minecraft:blackstone" : DARK);
                icicle(x, TOP - depth, z, in * 14);
                set(x, TOP, z, ground(x, z, r));
                // Light from below the glass.
                if (r <= PLAZA && ground(x, z, r).endsWith("glass")) set(x, TOP - 1, z, (x + z) % 2 == 0 ? "minecraft:sea_lantern" : ICE);
                double drift = Math.sin(x * 0.55 + 1) + Math.cos(z * 0.6 - x * 0.2);
                if (r > PLAZA + 1.5 && drift > 0.5) set(x, TOP + 1, z, snow(drift > 1.4 ? 3 : drift > 0.95 ? 2 : 1));
            }
        }
        for (int i = 0; i < 8; i++) {
            double a = Math.PI / 4 * i + Math.PI / 8;
            pillar((int) Math.round(Math.cos(a) * 16), (int) Math.round(Math.sin(a) * 16), 4 + i % 2 * 2);
        }
        // Clear of the pillars (every 45 degrees from 22.5) and of the two starts (east and west).
        int[][] trees = {{4, 21, 6}, {-5, 20, 0}, {15, 15, 0}, {-15, 14, 7}, {5, -21, 0}, {-4, -20, 7}, {15, -15, 6}, {-14, -15, 0}};
        for (int[] t : trees) {
            if (t[2] > 0) spruce(t[0], t[1], t[2]);
            else bush(t[0], t[1]);
        }
    }

    private static String snow(int layers) {
        return "minecraft:snow[layers=" + layers + "]";
    }

    private void icicle(int x, int y, int z, double longest) {
        double drip = Math.sin(x * 1.9 + z * 0.7) + Math.cos(z * 2.3 - x * 0.9);
        int ice = drip > 1.35 ? 4 + (int) longest : drip > 0.6 ? 3 : 1;
        for (int i = 1; i <= ice; i++) set(x, y - i, z, i * 2 > ice ? DEEP_ICE : ICE);
    }

    /** A snowflake of lit glass on black, inside a ring. */
    private static String ground(int x, int z, double r) {
        if (r > PLAZA) return SNOW;
        int a = Math.max(Math.abs(x), Math.abs(z)), b = Math.min(Math.abs(x), Math.abs(z));
        if (r > PLAZA - 1) return "minecraft:light_blue_concrete";
        if (r < 3.4) return r < 2.6 ? "minecraft:light_blue_stained_glass" : SNOW;
        boolean arm = b == 0 || a == b, branch = a - b == 6 && b <= 2 || a - b == 9 && b <= 2 || a + b == 11 && a - b <= 2;
        if (arm) return "minecraft:light_blue_stained_glass";
        if (branch) return "minecraft:blue_stained_glass";
        return (x + z) % 2 == 0 ? "minecraft:polished_blackstone" : DARK;
    }

    /** Ice on black stone with a lantern and snow on top. */
    private void pillar(int x, int z, int height) {
        for (int y = 1; y <= height; y++) set(x, TOP + y, z, y <= 2 ? DARK : y == height ? ICE : DEEP_ICE);
        set(x, TOP + height + 1, z, "minecraft:sea_lantern");
        set(x, TOP + height + 2, z, snow(5));
        for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) set(x + d[0], TOP + 1, z + d[1], snow(4));
    }

    private void spruce(int x, int z, int height) {
        for (int y = 2; y <= height + 1; y++) {
            int r = y > height ? 0 : (height - y) % 2 == 0 ? 1 : y >= height - 1 ? 0 : 2;
            for (int bx = -r; bx <= r; bx++) for (int bz = -r; bz <= r; bz++) {
                if (r > 0 && Math.abs(bx) + Math.abs(bz) > r + (r == 2 ? 1 : 0)) continue;
                set(x + bx, TOP + y, z + bz, "minecraft:spruce_leaves[persistent=true]");
            }
        }
        for (int y = 1; y < height; y++) set(x, TOP + y, z, "minecraft:spruce_log[axis=y]");
        snowOn(x, z, 2, TOP + 2, TOP + height + 1);
    }

    /** The logo's purple flowers among their leaves. */
    private void bush(int x, int z) {
        for (int bx = -2; bx <= 2; bx++) for (int bz = -2; bz <= 2; bz++) {
            double r = Math.hypot(bx, bz);
            if (r > 2.3) continue;
            set(x + bx, TOP, z + bz, "minecraft:moss_block");
            if (r > 1.5) {
                if ((bx * 3 + bz * 5) % 2 == 0) set(x + bx, TOP + 1, z + bz, "minecraft:allium");
                else blocks.remove(new Cell(x + bx, TOP + 1, z + bz));
            } else for (int y = 1; y <= (r < 1 ? 3 : 2); y++) set(x + bx, TOP + y, z + bz, y == 1 && r < 0.5 ? "minecraft:oak_log[axis=y]" : LEAVES);
        }
        set(x, TOP + 4, z, snow(2));
    }

    /** Snow on whatever is topmost in each column of this square, between the two heights. */
    private void snowOn(int cx, int cz, int radius, int from, int to) {
        for (int x = cx - radius; x <= cx + radius; x++) for (int z = cz - radius; z <= cz + radius; z++)
            for (int y = to; y >= from; y--)
                if (blocks.containsKey(new Cell(x, y, z))) {
                    set(x, y + 1, z, snow(1 + Math.floorMod(x * 3 + z * 5, 3)));
                    break;
                }
    }

    /** Groups of tall crystals of ice in the void around the island, with a gap to the north for the logo. */
    private void crystals() {
        int[][] at = {{30, 20}, {90, 26}, {150, 17}, {210, 24}, {330, 21}};
        for (int[] c : at) {
            double a = Math.toRadians(c[0]), x = Math.cos(a) * 48, z = Math.sin(a) * 48;
            crystal(x, z, c[1], 4, 0);
            crystal(x + 4, z + 1, c[1] * 0.55, 2.5, -0.5);
            crystal(x - 4, z + 1, c[1] * 0.65, 2.5, 0.5);
            crystal(x + 1, z - 3.5, c[1] * 0.4, 2, 0);
        }
    }

    /** Straight ahead of players as they arrive, behind the Wind Run. */
    private void logo() {
        String[] rows = HubLogo.ROWS;
        for (int row = 0; row < rows.length; row++)
            for (int i = 0; i < rows[row].length(); i++) {
                String block = HubLogo.BLOCKS.get(rows[row].charAt(i));
                if (block != null) set(i - rows[row].length() / 2, TOP + 7 + rows.length - row, LOGO_Z, block);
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

    /** What is drawn on the floor, from the middle of it. */
    private interface Sign {
        boolean at(int x, int z);
    }

    /**
     * Between two groups of crystals, past the parkour, straight ahead from the plate: the logo as an
     * island. One on each side (1 east, -1 west), with its own sign on the floor.
     */
    private Arena arena(int side, Sign sign) {
        int cx = side * 29, cz = 50, radius = 13;
        for (int x = -radius - 2; x <= radius + 2; x++) {
            for (int z = -radius - 2; z <= radius + 2; z++) {
                double r = Math.hypot(x, z);
                if (r > radius + 1.5) continue;
                boolean rim = r > radius;
                set(cx + x, TOP, cz + z, rim ? DARK : floor(x, z, sign));
                // Glass on top, so that nobody slides on the ice that shows through it.
                String under = sign.at(x, z) && (Math.floorMod(x, 4) == 0 && Math.floorMod(z, 3) == 0) ? "minecraft:sea_lantern" : z > 0 ? ICE : DEEP_ICE;
                set(cx + x, TOP - 1, cz + z, rim ? DARK : under);
                // Blackstone below, then ice that ends in icicles.
                int depth = 2 + (int) (Math.sqrt(1 - r / (radius + 2)) * 5);
                for (int y = 2; y <= depth; y++) set(cx + x, TOP - y, cz + z, DARK);
                icicle(cx + x, TOP - depth, cz + z, (1 - r / (radius + 2)) * 9);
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
        return new Arena(cx, cz, radius, gate(side), List.copyOf(starts));
    }

    /** The logo's U, eleven wide and thirteen high, its top away from the plaza. */
    private static boolean letter(int x, int z) {
        return Math.abs(x) <= 5 && Math.abs(z) <= 6 && (Math.abs(x) >= 3 || z <= -4);
    }

    /** A mace, its head away from the plaza. */
    private static boolean mace(int x, int z) {
        boolean head = Math.abs(x) <= 4 && z >= 1 && z <= 7 && Math.abs(x) + Math.abs(z - 4) <= 6;
        return head || Math.abs(x) <= 1 && z >= -8 && z <= 0 || Math.abs(x) <= 2 && z == -8;
    }

    /** The sign from snow at the top to deep blue at the bottom, on the logo's black. */
    private static String floor(int x, int z, Sign sign) {
        if (!sign.at(x, z)) return (x + z) % 2 == 0 ? "minecraft:polished_blackstone" : DARK;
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

    /** The plate at the plaza's edge that leads to the arena on that side, between two small pillars of ice. */
    private Pad gate(int east) {
        Pad pad = new Pad(east * 11, TOP, 19, 1, false);
        for (int x = -4; x <= 3; x++) for (int z = -5; z <= 3; z++) {
            String on = blocks.get(new Cell(pad.x() + east * x, TOP + 1, pad.z() + z));
            if (on != null && on.contains("snow[")) blocks.remove(new Cell(pad.x() + east * x, TOP + 1, pad.z() + z));
        }
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) set(pad.x() + x, TOP, pad.z() + z, x == 0 && z == 0 ? "minecraft:sea_lantern" : "minecraft:light_blue_stained_glass");
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) set(pad.x() + x, TOP - 1, pad.z() + z, ICE);
        set(pad.x(), TOP + 1, pad.z(), "minecraft:light_weighted_pressure_plate");
        for (int side : new int[] {-1, 1}) {
            int x = pad.x() - east * side * 2, z = pad.z() + side;
            set(x, TOP, z, DARK);
            set(x, TOP + 1, z, DARK);
            for (int y = 2; y <= 4; y++) set(x, TOP + y, z, y == 4 ? ICE : DEEP_ICE);
            set(x, TOP + 5, z, "minecraft:snow[layers=5]");
            set(x - east * side, TOP + 1, z, LEAVES);
        }
        return pad;
    }

    private void build(Course course, String block, String light) {
        for (int i = 0; i < course.pads().size(); i++) {
            Pad p = course.pads().get(i);
            for (int x = -p.radius(); x <= p.radius(); x++)
                for (int z = -p.radius(); z <= p.radius(); z++) {
                    set(p.x() + x, p.y(), p.z() + z, block);
                    blocks.remove(new Cell(p.x() + x, p.y() + 1, p.z() + z));
                }
            if (p.checkpoint()) {
                set(p.x(), p.y(), p.z(), light);
                set(p.x(), p.y() + 1, p.z(), i == 0 || i == course.pads().size() - 1
                    ? "minecraft:light_weighted_pressure_plate" : "minecraft:heavy_weighted_pressure_plate");
            } else if (i % 3 == 0) {
                set(p.x(), p.y() - 1, p.z(), DEEP_ICE);
            }
        }
    }
}
