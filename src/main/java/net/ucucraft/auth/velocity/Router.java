package net.ucucraft.auth.velocity;

import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.ucucraft.auth.AuthCore;
import net.ucucraft.auth.Conf;

/**
 * Who goes where: everyone starts in the limbo, and players who have logged in and loaded the
 * packs join a queue to the game server, which lets a few in every two seconds while it is up. When
 * the game server stops or crashes, its players are sent back to the limbo and queued again, so they
 * return by themselves once it is up. Main thread ({@link ProxyAuth#later}) apart from the events.
 */
final class Router {
    private final ProxyAuth plugin;
    private final AuthCore core;
    private final Packs packs;
    private final Parties parties;
    /** Players the router has let through to the game server. Read on Velocity's event threads. */
    private final Set<UUID> admitted = ConcurrentHashMap.newKeySet();
    /** Logged in and waiting to join the game, in order. */
    private final LinkedHashSet<UUID> queue = new LinkedHashSet<>();
    /** Players being connected right now. */
    private final Set<UUID> connecting = new HashSet<>();
    private String limboName = "limbo", gameName = "game";
    private List<String> restartReasons = List.of();
    private int perTick = 3;
    private boolean gameUp, pinging, refreshing;
    /** The game server was down since the packs were last read, so they may have changed. */
    private boolean packsStale = true;

    Router(ProxyAuth plugin, AuthCore core, Packs packs, Parties parties) {
        this.plugin = plugin;
        this.core = core;
        this.packs = packs;
        this.parties = parties;
    }

    void configure(Conf c) {
        limboName = c.string("proxy.limbo", "limbo");
        gameName = c.string("proxy.game", "game");
        restartReasons = c.strings("proxy.restart-kick-messages").stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
        perTick = Math.max(1, c.integer("proxy.return-per-tick", 3));
        if (limbo().isEmpty()) plugin.logger().warning("No server named '" + limboName + "' in velocity.toml (proxy.limbo).");
        if (game().isEmpty()) plugin.logger().warning("No server named '" + gameName + "' in velocity.toml (proxy.game).");
    }

    Optional<RegisteredServer> limbo() {
        return plugin.proxy().getServer(limboName);
    }

    Optional<RegisteredServer> game() {
        return plugin.proxy().getServer(gameName);
    }

    /** Only players the router let through may join the game server, so /server cannot skip the login. */
    boolean mayConnect(UUID player, RegisteredServer target) {
        return !target.getServerInfo().getName().equals(gameName) || admitted.contains(player);
    }

    /** The player has logged in: packs first, then the queue. */
    void loggedIn(UUID player) {
        plugin.proxy().getPlayer(player).ifPresent(p -> packs.offer(p, () -> enqueue(player)));
    }

    private void enqueue(UUID player) {
        queue.add(player);
        tick();
    }

    void quit(UUID player) {
        queue.remove(player);
        connecting.remove(player);
        admitted.remove(player);
    }

    /** Every two seconds: check the game server and let the next few in. */
    void tick() {
        packs.tick();
        if (queue.isEmpty() || pinging || refreshing) return;
        var game = game();
        if (game.isEmpty()) return;
        pinging = true;
        game.get().ping().orTimeout(3, TimeUnit.SECONDS).whenComplete((ping, error) -> plugin.later(() -> {
            pinging = false;
            boolean up = error == null && ping != null;
            if (!up) packsStale = true;
            gameUp = up;
            if (up && packsStale) {
                // Learn the packs the game server serves now before letting anyone in.
                packsStale = false;
                refreshing = true;
                packs.refresh().whenComplete((ok, e) -> plugin.later(() -> {
                    refreshing = false;
                    drain();
                }));
                return;
            }
            drain();
        }));
    }

    private void drain() {
        int sent = 0;
        for (UUID id : new ArrayList<>(queue)) {
            Optional<Player> found = plugin.proxy().getPlayer(id);
            if (found.isEmpty()) {
                queue.remove(id);
                continue;
            }
            Player p = found.get();
            if (connecting.contains(id) || packs.loading(id)) continue;
            if (!parties.open(p)) {
                // The world hasn't opened yet: wait in the lobby, forming parties.
                p.sendActionBar(core.lang().plain("lobby.bar-launch"));
                continue;
            }
            if (!gameUp) {
                p.sendActionBar(core.lang().plain("proxy.bar-waiting"));
                continue;
            }
            if (packs.outdated(id)) {
                // New packs came with the restart: load them here, not in the middle of the game.
                packs.offer(p, () -> {});
                continue;
            }
            if (sent++ >= perTick) {
                p.sendActionBar(core.lang().plain("proxy.bar-queue"));
                continue;
            }
            connect(p);
        }
    }

    private void connect(Player p) {
        UUID id = p.getUniqueId();
        connecting.add(id);
        admitted.add(id);
        p.sendActionBar(core.lang().plain("proxy.bar-joining"));
        p.createConnectionRequest(game().orElseThrow()).connect().whenComplete((result, error) -> plugin.later(() -> {
            connecting.remove(id);
            if (error == null && result != null && result.isSuccessful()) {
                queue.remove(id);
                return;
            }
            // Still in the limbo: try again on a later tick.
            admitted.remove(id);
        }));
    }

    /** The game server let a player go: back to the limbo for a restart or crash, out for anything else. */
    void kicked(KickedFromServerEvent e) {
        if (!e.getServer().getServerInfo().getName().equals(gameName)) return;
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        Optional<RegisteredServer> limbo = limbo();
        Optional<Component> reason = e.getServerKickReason();
        String text = reason.map(r -> PlainTextComponentSerializer.plainText().serialize(r).toLowerCase(Locale.ROOT)).orElse("");
        boolean restart = reason.isEmpty() || restartReasons.stream().anyMatch(text::contains);
        if (e.kickedDuringServerConnect()) {
            if (restart) {
                // The game server is not taking players yet; the player stays in the limbo and in the queue.
                e.setResult(KickedFromServerEvent.Notify.create(core.lang().prefixed("proxy.starting")));
                return;
            }
            // Refused for good (whitelist, ban, full): say why instead of trying again every two seconds.
            e.setResult(KickedFromServerEvent.DisconnectPlayer.create(reason.orElse(core.lang().plain("proxy.lost"))));
            plugin.later(() -> queue.remove(id));
            return;
        }
        if (!restart || limbo.isEmpty()) {
            e.setResult(KickedFromServerEvent.DisconnectPlayer.create(reason.orElse(core.lang().plain("proxy.lost"))));
            return;
        }
        admitted.remove(id);
        e.setResult(KickedFromServerEvent.RedirectPlayer.create(limbo.get(), core.lang().prefixed("proxy.restarting")));
        plugin.later(() -> {
            gameUp = false;
            packsStale = true;
            queue.add(id);
        });
    }
}
