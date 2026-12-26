package net.ucucraft.auth.velocity;

import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    /** Players stay in the lobby until they use its compass. */
    private boolean compass;
    private boolean gameUp, pinging, refreshing;
    /** When the game server last showed a sign of life through each player's connection. */
    private final Map<UUID, Long> alive = new ConcurrentHashMap<>();
    /** Milliseconds without a sign of life before the game server counts as hung; 0 never. */
    private long hungAfter = 15_000;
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
        compass = c.bool("proxy.lobby.enabled", false) && c.bool("proxy.lobby.compass", true);
        perTick = Math.max(1, c.integer("proxy.return-per-tick", 3));
        hungAfter = 1000L * Math.max(0, c.integer("proxy.hung-seconds", 15));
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

    /** The player has logged in: on to the game, or with the compass on, free to stay in the lobby until they use it. */
    void loggedIn(UUID player) {
        Optional<Player> found = plugin.proxy().getPlayer(player);
        // Before the world opens everyone queues, so /lobby launch still sends them all.
        if (compass && found.isPresent() && parties.open(found.get())) {
            found.get().sendMessage(core.lang().prefixed("proxy.compass"));
            return;
        }
        play(player);
    }

    /** Into the queue, which loads the packs before letting anyone through. */
    void play(UUID player) {
        if (queue.contains(player) || connecting.contains(player) || packs.loading(player)) return;
        Optional<Player> found = plugin.proxy().getPlayer(player);
        if (found.isEmpty()) return;
        if (parties.open(found.get())) {
            // The game server may have restarted with other packs while nobody was here to notice,
            // so read them again before offering any (see tick).
            packsStale = true;
            enqueue(player);
        } else {
            // A long wait until the launch: load the packs now.
            packs.offer(found.get(), () -> enqueue(player));
        }
    }

    private void enqueue(UUID player) {
        queue.add(player);
        tick();
    }

    void quit(UUID player) {
        queue.remove(player);
        connecting.remove(player);
        admitted.remove(player);
        alive.remove(player);
    }

    /** The game server's main thread runs: it just said so through this player's connection. Any thread. */
    void alive(UUID player) {
        alive.put(player, System.currentTimeMillis());
    }

    /**
     * Players on a game server that has gone quiet go back to the limbo. Velocity drops a connection
     * that has been silent for 30 seconds without asking anyone, so this has to come first. A game
     * server that never sent a sign of life (an older plugin) is left alone.
     */
    private void rescue() {
        if (hungAfter == 0) return;
        long now = System.currentTimeMillis();
        for (var e : alive.entrySet()) {
            if (now - e.getValue() < hungAfter) continue;
            UUID id = e.getKey();
            alive.remove(id);
            Optional<Player> found = plugin.proxy().getPlayer(id);
            Optional<RegisteredServer> limbo = limbo();
            if (found.isEmpty() || limbo.isEmpty() || !on(found.get(), gameName)) continue;
            Player p = found.get();
            plugin.logger().warning("The game server has not answered for " + (now - e.getValue()) / 1000 + " s; " + p.getUsername() + " goes to the lobby.");
            admitted.remove(id);
            gameUp = false;
            packsStale = true;
            p.createConnectionRequest(limbo.get()).connect().whenComplete((result, error) -> plugin.later(() -> {
                if (error != null || result == null || !result.isSuccessful()) return;
                p.sendMessage(core.lang().prefixed("proxy.restarting"));
                queue.add(id);
            }));
        }
    }

    private static boolean on(Player p, String server) {
        return p.getCurrentServer().map(c -> c.getServerInfo().getName().equals(server)).orElse(false);
    }

    /** Every two seconds: check the game server and let the next few in. */
    void tick() {
        packs.tick();
        rescue();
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
            admitted.remove(id);
            // connect() fires no KickedFromServerEvent, so a refusal is only in the result.
            Component reason = result == null ? null : result.getReasonComponent().orElse(null);
            if (reason != null && !restart(reason)) {
                // Refused for good (whitelist, ban, full): say why instead of trying again every two seconds.
                queue.remove(id);
                p.disconnect(reason);
            }
            // Otherwise still in the limbo: try again on a later tick.
        }));
    }

    /** Whether a kick reason means the game server is stopping, starting or gone, not refusing this player. */
    private boolean restart(Component reason) {
        String text = PlainTextComponentSerializer.plainText().serialize(reason).toLowerCase(Locale.ROOT);
        return restartReasons.stream().anyMatch(text::contains);
    }

    /** The game server let a player go: back to the limbo for a restart or crash, out for anything else. */
    void kicked(KickedFromServerEvent e) {
        if (!e.getServer().getServerInfo().getName().equals(gameName)) return;
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        Optional<RegisteredServer> limbo = limbo();
        Optional<Component> reason = e.getServerKickReason();
        boolean restart = reason.isEmpty() || restart(reason.get());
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
