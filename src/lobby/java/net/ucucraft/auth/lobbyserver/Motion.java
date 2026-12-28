package net.ucucraft.auth.lobbyserver;

import java.util.Map;
import java.util.WeakHashMap;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;

/**
 * Pushes players the way vanilla does: added to the speed they already have. The velocity packet
 * replaces the client's speed, so that speed is worked out from its last move.
 */
final class Motion {

    private record Last(Vec speed, long at) {}

    /** A client that moves reports every tick; one silent for longer stands still. */
    private static final long STILL_MILLIS = 150;
    private final Map<Player, Last> last = new WeakHashMap<>();

    synchronized void moved(Player p, Pos to, boolean onGround) {
        Vec d = to.sub(p.getPosition()).asVec();
        // What is left of the move for the next tick: friction, and gravity in the air.
        Vec speed = onGround ? new Vec(d.x() * 0.546, 0, d.z() * 0.546) : new Vec(d.x() * 0.91, (d.y() - 0.08) * 0.98, d.z() * 0.91);
        last.put(p, new Last(speed, System.currentTimeMillis()));
    }

    /** Adds this many blocks per tick. */
    synchronized void push(Player p, Vec impulse) {
        long now = System.currentTimeMillis();
        Last l = last.get(p);
        Vec speed = (l == null || now - l.at() > STILL_MILLIS ? Vec.ZERO : l.speed()).add(impulse);
        last.put(p, new Last(speed, now));
        p.setVelocity(speed.mul(20));
    }

    /** Sends the player up at this speed, keeping their way along the ground: vanilla's smash stops the fall first. */
    synchronized void launch(Player p, double up) {
        long now = System.currentTimeMillis();
        Last l = last.get(p);
        Vec speed = (l == null || now - l.at() > STILL_MILLIS ? Vec.ZERO : l.speed()).withY(up);
        last.put(p, new Last(speed, now));
        p.setVelocity(speed.mul(20));
    }

    synchronized void forget(Player p) {
        last.remove(p);
    }
}
