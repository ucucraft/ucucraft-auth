package net.ucucraft.auth.lobbyserver;

/** Vanilla's numbers for a fight with plain diamond gear: sword, axe, shield, bow and crossbow. JDK types only, for the tests. */
final class AxeRules {

    /** What a hit with something does, and how many ticks it takes to charge: 20 / its attack speed. */
    enum Weapon {
        SWORD(7, 20 / 1.6), AXE(9, 20), OTHER(1, 5);

        final double damage, ticks;

        Weapon(double damage, double ticks) {
            this.damage = damage;
            this.ticks = ticks;
        }

        /** How charged it is, 0 to 1, this many ticks after the last swing. */
        double charge(long since) {
            return Math.max(0, Math.min(1, (since + 0.5) / ticks));
        }

        /** What it deals before armour. */
        double damage(double charge, boolean critical) {
            return damage * (0.2 + charge * charge * 0.8) * (critical ? CRITICAL : 1);
        }
    }

    static final double CRITICAL = 1.5;
    /** Health comes back this slowly, as with a full food bar. */
    static final int HEAL_TICKS = 80;
    /** Hits within this many ticks of the last only do what they do beyond it. */
    static final int HURT_TICKS = 10;
    /** Vanilla's three blocks, and one for the way to the server. */
    static final double REACH = 4;
    private static final double ARMOUR = 20, TOUGHNESS = 8;

    /** A shield blocks this long after it was raised, and stays down this long after an axe hit it. */
    static final int RAISE_TICKS = 5, DISABLED_TICKS = 100;

    static final int ARROWS = 8;
    /** Ticks to load the crossbow, and how fast it and a fully drawn bow shoot, in blocks per tick. */
    static final int LOAD_TICKS = 25;
    static final double CROSSBOW = 3.15, BOW = 3;
    /** An arrow's speed each tick: this much of it is left, and then it falls by this much. */
    static final double DRAG = 0.99, GRAVITY = 0.05;
    /** How far a shot strays, at most, for each axis. */
    static final double SPREAD = 0.0172275;

    private AxeRules() {
    }

    static boolean strong(double charge) {
        return charge > 0.9;
    }

    /** What a sweep deals to those beside the target, before armour. */
    static double sweep(double charge) {
        return charge;
    }

    static double afterArmour(double damage) {
        return damage * (1 - Math.max(ARMOUR / 5, Math.min(20, ARMOUR - 4 * damage / (TOUGHNESS + 8))) / 25);
    }

    /** Blocks per tick, {along the ground away from the attacker, up}. */
    static double[] knockback(boolean sprinting, boolean onGround) {
        return new double[] {sprinting ? 0.4 / 2 + 0.5 : 0.4, onGround ? 0.4 : -0.08};
    }

    /** Whether someone looking this way (degrees) holds the shield towards what comes from there. */
    static boolean faces(double yaw, double dx, double dz) {
        double a = Math.toRadians(yaw);
        return -Math.sin(a) * dx + Math.cos(a) * dz >= 0;
    }

    /** How far the bow is drawn after this many ticks, 0 to 1. Below 0.1 it doesn't shoot. */
    static double draw(long ticks) {
        double t = ticks / 20.0;
        return Math.min(1, (t * t + t * 2) / 3);
    }

    /** What an arrow deals before armour, at this speed. A critical one adds chance (0 to 1) of up to half as much again. */
    static double arrow(double speed, boolean critical, double chance) {
        int damage = (int) Math.ceil(speed * 2 - 1e-9);
        return critical ? damage + (int) (chance * (damage / 2 + 2)) : damage;
    }
}
