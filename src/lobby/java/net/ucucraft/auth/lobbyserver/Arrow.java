package net.ucucraft.auth.lobbyserver;

import java.util.concurrent.ThreadLocalRandom;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.projectile.ArrowMeta;
import net.minestom.server.instance.Instance;

/**
 * An arrow with vanilla's flight. It hits fighters of its arena, sticks in what it lands on and can
 * be picked up there. The client flies it by itself from the speed, so only that is sent.
 */
final class Arrow extends Entity {

    private static final double STEP = 0.2;
    /** Ticks it lies around, or flies at most. */
    private static final int LIES = 1200, FLIES = 200;
    /** Ticks before it can be picked up. */
    private static final int SHAKES = 7;

    private final Player shooter;
    private final Arena arena;
    /** Blocks per tick. */
    private Vec speed;
    private boolean critical, stuck, spent;
    private int age;

    Arrow(Player shooter, Arena arena, double power, boolean critical) {
        super(EntityType.ARROW);
        this.shooter = shooter;
        this.arena = arena;
        this.critical = critical;
        hasPhysics = false;
        speed = shooter.getPosition().direction().add(stray(), stray(), stray()).mul(power);
        velocity = speed.mul(20);
        editEntityMeta(ArrowMeta.class, m -> m.setCritical(critical));
    }

    private static double stray() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return (r.nextDouble() - r.nextDouble()) * AxeRules.SPREAD;
    }

    void shoot() {
        Pos eye = shooter.getPosition().add(0, shooter.getEyeHeight() - 0.1, 0);
        // Arrows turn the other way round than players do.
        float yaw = (float) Math.toDegrees(Math.atan2(speed.x(), speed.z())), pitch = (float) Math.toDegrees(Math.atan2(speed.y(), Math.hypot(speed.x(), speed.z())));
        setInstance(shooter.getInstance(), new Pos(eye.x(), eye.y(), eye.z(), yaw, pitch));
    }

    Player shooter() {
        return shooter;
    }

    @Override
    protected void movementTick() {
        // Moved in update.
    }

    @Override
    public void update(long time) {
        Instance world = getInstance();
        if (world == null || isRemoved()) return;
        if (++age > (stuck ? LIES : FLIES)) {
            remove();
            return;
        }
        if (stuck) {
            if (age > SHAKES && arena.pickUp(this)) remove();
            return;
        }
        Pos at = getPosition();
        double length = speed.length();
        Vec way = speed.normalize();
        for (double moved = 0; moved < length; moved += STEP) {
            Pos next = at.add(way.mul(Math.min(STEP, length - moved)));
            if (!world.isChunkLoaded(next) || next.y() < HubPlan.TOP - 30) {
                remove();
                return;
            }
            if (world.getBlock(next).solid()) {
                land(at);
                return;
            }
            Player hit = spent ? null : arena.target(shooter, next);
            if (hit != null) {
                if (arena.shot(shooter, hit, way, AxeRules.arrow(length, critical, ThreadLocalRandom.current().nextDouble()))) remove();
                else bounce(at);
                return;
            }
            at = next;
        }
        speed = speed.mul(AxeRules.DRAG).sub(0, AxeRules.GRAVITY, 0);
        velocity = speed.mul(20);
        refreshPosition(at, true, false);
    }

    /** Off a shield, or off someone who can't be hurt now: it drops to the ground. */
    private void bounce(Pos at) {
        spent = true;
        critical = false;
        speed = speed.mul(-0.1);
        refreshPosition(at, true, false);
        editEntityMeta(ArrowMeta.class, m -> m.setCritical(false));
        setVelocity(speed.mul(20));
        synchronizePosition();
    }

    private void land(Pos at) {
        stuck = true;
        age = 0;
        speed = Vec.ZERO;
        refreshPosition(at, true, false);
        setNoGravity(true);
        editEntityMeta(ArrowMeta.class, m -> {
            m.setCritical(false);
            m.setInGround(true);
        });
        setVelocity(Vec.ZERO);
        synchronizePosition();
        arena.landed(at);
    }
}
