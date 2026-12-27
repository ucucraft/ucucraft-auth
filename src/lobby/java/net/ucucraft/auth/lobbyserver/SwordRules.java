package net.ucucraft.auth.lobbyserver;

/** Vanilla's numbers for a fight with a diamond sword with Sharpness II against diamond armour with Protection IV. JDK types only, for the tests. */
final class SwordRules {

    /** Ticks to charge a sword: 20 / its attack speed. */
    static final double CHARGE = 20 / 1.6;
    static final int SHARPNESS = 2, PROTECTION = 4;
    static final double DAMAGE = 7, CRITICAL = 1.5;
    private static final double SHARP = 0.5 * SHARPNESS + 0.5;
    /** Health comes back this slowly, as with a full food bar. */
    static final int HEAL_TICKS = 80;
    /** Hits within this many ticks of the last only do what they do beyond it. */
    static final int HURT_TICKS = 10;
    /** Vanilla's three blocks, and one for the way to the server. */
    static final double REACH = 4;
    private static final double ARMOUR = 20, TOUGHNESS = 8;

    private SwordRules() {
    }

    /** How charged the sword is, 0 to 1, this many ticks after the last swing. */
    static double charge(long ticks) {
        return Math.max(0, Math.min(1, (ticks + 0.5) / CHARGE));
    }

    static boolean strong(double charge) {
        return charge > 0.9;
    }

    /** What the sword deals before armour. */
    static double damage(double charge, boolean critical) {
        return DAMAGE * (0.2 + charge * charge * 0.8) * (critical ? CRITICAL : 1) + SHARP * charge;
    }

    /** What a sweep deals to those beside the target, before armour. */
    static double sweep(double charge) {
        return (1 + SHARP) * charge;
    }

    static double afterArmour(double damage) {
        double armour = Math.max(ARMOUR / 5, Math.min(20, ARMOUR - 4 * damage / (TOUGHNESS + 8)));
        double enchanted = Math.min(20, 4 * PROTECTION);
        return damage * (1 - armour / 25) * (1 - enchanted / 25);
    }

    /** Blocks per tick, {along the ground away from the attacker, up}. */
    static double[] knockback(boolean sprinting, boolean onGround) {
        return new double[] {sprinting ? 0.4 / 2 + 0.5 : 0.4, onGround ? 0.4 : -0.08};
    }
}
