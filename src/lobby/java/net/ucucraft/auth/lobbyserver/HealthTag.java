package net.ucucraft.auth.lobbyserver;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.minestom.server.entity.Player;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.event.player.PlayerTickEvent;
import net.minestom.server.network.packet.server.play.ResetScorePacket;
import net.minestom.server.network.packet.server.play.UpdateScorePacket;
import net.minestom.server.scoreboard.BelowNameTag;

/** Everyone's health in points (20 is full) under their name, which clients show from up to ten blocks away. */
final class HealthTag {

    private final BelowNameTag tag;
    /** What the clients show for each player now. */
    private final Map<Player, Integer> shown = new ConcurrentHashMap<>();

    HealthTag(Component unit) {
        tag = new BelowNameTag("health", unit);
    }

    void listen(EventNode<Event> events) {
        events.addListener(PlayerSpawnEvent.class, e -> {
            Player p = e.getPlayer();
            if (!tag.addViewer(p)) return;
            shown.forEach((other, health) -> p.sendPacket(new UpdateScorePacket(other.getUsername(), tag.getObjectiveName(), health, null, null)));
            show(p);
        });
        events.addListener(PlayerTickEvent.class, e -> {
            Integer now = shown.get(e.getPlayer());
            if (now != null && now != points(e.getPlayer())) show(e.getPlayer());
        });
        events.addListener(PlayerDisconnectEvent.class, e -> {
            Player p = e.getPlayer();
            shown.remove(p);
            tag.removeViewer(p);
            tag.sendGroupedPacket(new ResetScorePacket(p.getUsername(), tag.getObjectiveName()));
        });
    }

    private void show(Player p) {
        int points = points(p);
        shown.put(p, points);
        tag.updateScore(p, points);
    }

    private static int points(Player p) {
        return (int) Math.ceil(p.getHealth());
    }
}
