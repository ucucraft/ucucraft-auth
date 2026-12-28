package net.ucucraft.auth.lobbyserver;

import java.util.function.Consumer;
import java.util.function.Predicate;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;
import net.minestom.server.sound.SoundEvent;

/** A thrown wind charge with vanilla's numbers: straight at 1.5 blocks a tick, then a burst that only pushes. */
final class WindCharge extends Entity {

    private static final double SPEED = 1.5, REACH = 2.4, STRENGTH = 1.22, STEP = 0.1;
    private static final int LIFE = 100;

    private final Player thrower;
    private final Motion motion;
    /** Players the wind leaves alone, such as those in a fight the thrower is not in, and who hears of the others. */
    private final Predicate<Player> spared;
    private final Consumer<Player> pushed;
    private final Vec direction;
    private int age;

    WindCharge(Player thrower, Motion motion, Predicate<Player> spared, Consumer<Player> pushed) {
        super(EntityType.WIND_CHARGE);
        this.thrower = thrower;
        this.motion = motion;
        this.spared = spared;
        this.pushed = pushed;
        this.direction = thrower.getPosition().direction();
        hasPhysics = false;
        setNoGravity(true);
    }

    @Override
    public void update(long time) {
        Instance world = getInstance();
        if (world == null || isRemoved()) return;
        if (++age > LIFE) {
            remove();
            return;
        }
        Pos at = getPosition();
        for (double moved = 0; moved < SPEED; moved += STEP) {
            Pos next = at.add(direction.mul(STEP));
            if (!world.isChunkLoaded(next)) {
                remove();
                return;
            }
            if (world.getBlock(next).solid() || touches(world, next)) {
                burst(world, at);
                return;
            }
            at = next;
        }
        refreshPosition(at, false, true);
    }

    private boolean touches(Instance world, Pos at) {
        for (Player p : world.getPlayers()) {
            if (p == thrower || spared.test(p)) continue;
            Pos o = p.getPosition();
            if (Math.abs(at.x() - o.x()) < 0.5 && Math.abs(at.z() - o.z()) < 0.5 && at.y() > o.y() - 0.2 && at.y() < o.y() + 2) return true;
        }
        return false;
    }

    private void burst(Instance world, Pos at) {
        for (Player p : world.getPlayers()) {
            double distance = p.getPosition().distance(at) / REACH;
            if (distance > 1 || spared.test(p)) continue;
            Vec away = p.getPosition().add(0, p.getEyeHeight(), 0).sub(at).asVec();
            if (away.isZero()) continue;
            motion.push(p, away.normalize().mul((1 - distance) * STRENGTH));
            pushed.accept(p);
        }
        world.sendGroupedPacket(new ParticlePacket(Particle.GUST_EMITTER_SMALL, at, Vec.ZERO, 0, 1));
        world.playSound(Sound.sound(SoundEvent.ENTITY_WIND_CHARGE_WIND_BURST, Sound.Source.PLAYER, 1f, 1f), at);
        remove();
    }
}
