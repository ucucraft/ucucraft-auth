package net.ucucraft.auth.lobbyserver;

/** Vanilla's numbers for a mace with Density III and Wind Burst I. Armour is {@link SwordRules}'. JDK types only, for the tests. */
final class MaceRules {

    /** Ticks to charge a mace: 20 / its attack speed. */
    static final double CHARGE = 20 / 0.6;
    static final int DENSITY = 3, WIND_BURST = 1;
    static final double DAMAGE = 6;
    /** A hit after falling farther than this is a smash. */
    static final double SMASH = 1.5;
    /** From here on a smash is a heavy one and pushes others twice as far. */
    static final double HEAVY = 5;
    /** Blocks around the target in which a smash pushes the others away. */
    static final double SHOCK = 3.5;
    /** Blocks per tick up, for the one who smashed: Wind Burst I. */
    static final double BURST = 1.2;

    private MaceRules() {
    }

    /** How charged the mace is, 0 to 1, this many ticks after the last swing. */
    static double charge(long ticks) {
        return Math.max(0, Math.min(1, (ticks + 0.5) / CHARGE));
    }

    static boolean smash(double fallen) {
        return fallen > SMASH;
    }

    /** What the fall adds: four a block for the first three, two for the next five, then one, and half for each level of Density. */
    static double bonus(double fallen) {
        if (!smash(fallen)) return 0;
        double base = fallen <= 3 ? 4 * fallen : fallen <= 8 ? 12 + 2 * (fallen - 3) : 22 + (fallen - 8);
        return base + 0.5 * DENSITY * fallen;
    }

    /** What the mace deals before armour. The charge counts for the mace itself, not for the fall. */
    static double damage(double charge, double fallen, boolean critical) {
        return (DAMAGE * (0.2 + charge * charge * 0.8) + bonus(fallen)) * (critical ? SwordRules.CRITICAL : 1);
    }

    /** Blocks per tick away from the target, for someone this far from it. */
    static double shock(double distance, double fallen) {
        return Math.max(0, SHOCK - distance) * 0.7 * (fallen > HEAVY ? 2 : 1);
    }
}
