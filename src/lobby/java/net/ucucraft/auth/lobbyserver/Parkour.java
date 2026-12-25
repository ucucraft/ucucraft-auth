package net.ucucraft.auth.lobbyserver;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.sound.SoundEvent;

/**
 * Timed runs: stepping on a course's first pad starts one, its checkpoints are taken in order, and
 * a fall goes back to the last. The seconds show as the experience level, which leaves the action
 * bar to the proxy. Best times last until the proxy restarts.
 */
final class Parkour {

    private static final class Run {
        final HubPlan.Course course;
        final List<HubPlan.Pad> checkpoints;
        long started = System.nanoTime();
        int reached;
        boolean left;

        Run(HubPlan.Course course) {
            this.course = course;
            this.checkpoints = course.pads().stream().filter(HubPlan.Pad::checkpoint).toList();
        }
    }

    private final HubPlan plan;
    private final Texts texts;
    private final Map<UUID, Run> runs = new ConcurrentHashMap<>();
    /** Best nanoseconds by course, then player. */
    private final Map<String, Map<UUID, Long>> best = new HashMap<>();

    Parkour(HubPlan plan, Texts texts) {
        this.plan = plan;
        this.texts = texts;
        for (HubPlan.Course c : plan.courses()) best.put(c.id(), new ConcurrentHashMap<>());
    }

    void moved(Player p, Pos to, boolean onGround) {
        if (!onGround) return;
        Run run = runs.get(p.getUuid());
        for (HubPlan.Course c : plan.courses()) {
            if (!c.pads().getFirst().holds(to.x(), to.y(), to.z())) continue;
            if (run == null || run.course != c || run.left) {
                boolean fresh = run == null || run.course != c;
                run = new Run(c);
                runs.put(p.getUuid(), run);
                if (fresh) p.sendMessage(texts.of(c.id() + "-start"));
                sound(p, SoundEvent.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f);
            }
            // The clock runs from the last moment on the pad.
            run.started = System.nanoTime();
            p.setLevel(0);
            return;
        }
        if (run == null) return;
        run.left = true;
        if (Math.abs(to.y() - HubPlan.TOP - 1) < 0.6 && Math.hypot(to.x() - 0.5, to.z() - 0.5) < HubPlan.PLAZA) {
            stop(p);
            p.sendMessage(texts.of("run-left"));
            return;
        }
        if (run.reached + 1 >= run.checkpoints.size() || !run.checkpoints.get(run.reached + 1).holds(to.x(), to.y(), to.z())) return;
        run.reached++;
        if (run.reached == run.checkpoints.size() - 1) finish(p, run);
        else {
            sound(p, SoundEvent.ENTITY_EXPERIENCE_ORB_PICKUP, 1.2f);
            p.sendMessage(texts.of("checkpoint", "n", String.valueOf(run.reached), "of", String.valueOf(run.checkpoints.size() - 2)));
        }
    }

    private void finish(Player p, Run run) {
        long time = System.nanoTime() - run.started;
        stop(p);
        sound(p, SoundEvent.ENTITY_PLAYER_LEVELUP, 1f);
        var times = best.get(run.course.id());
        long record = times.values().stream().min(Long::compare).orElse(Long.MAX_VALUE);
        Long own = times.get(p.getUuid());
        times.merge(p.getUuid(), time, Math::min);
        p.sendMessage(texts.of(own == null || time < own ? "finish-best" : "finish", "time", clock(time), "best", clock(own == null ? time : Math.min(own, time))));
        if (time < record) p.getInstance().sendMessage(texts.of(run.course.id() + "-record", "player", p.getUsername(), "time", clock(time)));
    }

    /** The classic course is for jumping: a spear or wind charge ends the run there. */
    void usedToy(Player p) {
        Run run = runs.get(p.getUuid());
        if (run == null || run.course.toys() || !run.left) return;
        stop(p);
        p.sendMessage(texts.of("run-toys"));
    }

    /** Where someone who fell goes back to, or null for the hub's spawn. */
    Pos back(Player p) {
        Run run = runs.get(p.getUuid());
        if (run == null) return null;
        HubPlan.Pad pad = run.checkpoints.get(run.reached), next = run.course.pads().get(run.course.pads().indexOf(pad) + 1);
        Pos at = new Pos(pad.x() + 0.5, pad.y() + 1, pad.z() + 0.5);
        return at.withLookAt(new Pos(next.x() + 0.5, pad.y() + 1, next.z() + 0.5));
    }

    void stop(Player p) {
        if (runs.remove(p.getUuid()) != null) p.setLevel(0);
    }

    /** Once a second or oftener. */
    void tick(Instance world) {
        for (Player p : world.getPlayers()) {
            Run run = runs.get(p.getUuid());
            if (run != null && run.left) p.setLevel((int) ((System.nanoTime() - run.started) / 1_000_000_000L));
        }
    }

    static String clock(long nanos) {
        long tenths = nanos / 100_000_000L;
        return String.format(Locale.ROOT, "%d:%02d.%d", tenths / 600, tenths / 10 % 60, tenths % 10);
    }

    private static void sound(Player p, SoundEvent sound, float pitch) {
        p.playSound(Sound.sound(sound, Sound.Source.PLAYER, 0.8f, pitch));
    }
}
