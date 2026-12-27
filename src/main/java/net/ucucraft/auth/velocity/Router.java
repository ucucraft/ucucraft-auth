package net.ucucraft.auth.velocity;

import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
 * packs join a queue to the game server they chose, which lets a few in every two seconds while it is
 * up. When a game server stops or crashes, its players are sent back to the limbo and queued for it
 * again, so they return by themselves once it is up. Main thread ({@link ProxyAuth#later}) apart from the events.
 */
final class Router {
    private final ProxyAuth plugin;
    private final AuthCore core;
    private final Packs packs;
    private final Parties parties;
    private final Starts starts;
    /** Players choosing where they start, and the game server they are on their way to. */
    private final Map<UUID, String> asking = new HashMap<>();
    /** Players the router has let through, and to which game server. Read on Velocity's event threads. */
    private final Map<UUID, String> admitted = new ConcurrentHashMap<>();
    /** Logged in and waiting to join a game server, in order. */
    private final LinkedHashMap<UUID, String> queue = new LinkedHashMap<>();
    /** Players being connected right now. */
    private final Set<UUID> connecting = new HashSet<>();
    private String limboName = "limbo";
    /** Where the lobby leads; never empty. Read on any thread. */
    private volatile List<Destination> destinations = List.of(new Destination("game", "game", List.of(), "compass", List.of()));
    private List<String> restartReasons = List.of();
    private int perTick = 3;
    /** Players stay in the lobby until they use its compass. */
    private boolean compass;
    /** The game server players go on to right after logging in, empty to leave it to the compass. */
    private String auto = "";
    /** Game servers that answered the last ping, and those being pinged. */
    private final Set<String> up = new HashSet<>(), pinging = new HashSet<>();
    private boolean refreshing;
    /** When the game server last showed a sign of life through each player's connection. */
    private final Map<UUID, Long> alive = new ConcurrentHashMap<>();
    /** Milliseconds without a sign of life before the game server counts as hung; 0 never. */
    private long hungAfter = 15_000;
    /** The game server was down since the packs were last read, so they may have changed. */
    private boolean packsStale = true;
    private long packsRead;

    Router(ProxyAuth plugin, AuthCore core, Packs packs, Parties parties, Starts starts) {
        this.plugin = plugin;
        this.core = core;
        this.packs = packs;
        this.parties = parties;
        this.starts = starts;
    }

    void configure(Conf c) {
        limboName = c.string("proxy.limbo", "limbo");
        destinations = Destination.read(c, plugin.logger()::warning);
        restartReasons = c.strings("proxy.restart-kick-messages").stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
        compass = c.bool("proxy.lobby.enabled", false) && c.bool("proxy.lobby.compass", true);
        auto = c.string("proxy.auto-connect", "").strip();
        if (!auto.isEmpty() && destination(auto).isEmpty()) {
            plugin.logger().warning("proxy.auto-connect names " + auto + ", which isn't in proxy.servers.");
            auto = "";
        }
        perTick = Math.max(1, c.integer("proxy.return-per-tick", 3));
        hungAfter = 1000L * Math.max(0, c.integer("proxy.hung-seconds", 15));
        if (limbo().isEmpty()) plugin.logger().warning("No server named '" + limboName + "' in velocity.toml (proxy.limbo).");
        for (Destination d : destinations)
            if (server(d.server()).isEmpty()) plugin.logger().warning("No server named '" + d.server() + "' in velocity.toml (proxy.servers or proxy.game).");
    }

    Optional<RegisteredServer> limbo() {
        return plugin.proxy().getServer(limboName);
    }

    private Optional<RegisteredServer> server(String name) {
        return plugin.proxy().getServer(name);
    }

    List<Destination> destinations() {
        return destinations;
    }

    private Optional<Destination> destination(String server) {
        return destinations.stream().filter(d -> d.server().equals(server)).findFirst();
    }

    /** Only players the router let through may join a game server, so /server cannot skip the login or a closed door. */
    boolean mayConnect(UUID player, RegisteredServer target) {
        String name = target.getServerInfo().getName();
        return name.equals(limboName) || name.equals(admitted.get(player));
    }

    /**
     * The player has logged in: on to the auto-connect server if it admits them. Otherwise to the
     * game, or with the compass on, free to stay in the lobby until they use it.
     */
    void loggedIn(UUID player) {
        Optional<Player> found = plugin.proxy().getPlayer(player);
        if (found.isPresent() && !auto.isEmpty() && destination(auto).orElseThrow().admits(found.get().getUsername())) {
            if (parties.open(found.get()) && !mustChoose(player, auto)) found.get().sendMessage(core.lang().prefixed("proxy.auto"));
            play(player, auto);
            return;
        }
        // Before the world opens everyone queues, so /lobby launch still sends them all.
        if (compass && found.isPresent() && parties.open(found.get())) {
            found.get().sendMessage(core.lang().prefixed("proxy.compass"));
            return;
        }
        play(player, "");
    }

    /**
     * Into the queue for a game server, which loads the packs before letting anyone through. With no
     * server named, the first one that admits the player.
     */
    void play(UUID player, String server) {
        if (connecting.contains(player) || packs.loading(player)) return;
        Optional<Player> found = plugin.proxy().getPlayer(player);
        if (found.isEmpty()) return;
        String name = found.get().getUsername();
        Optional<Destination> to = server.isEmpty() ? destinations.stream().filter(d -> d.admits(name)).findFirst() : destination(server);
        if (to.isEmpty() || !to.get().admits(name)) {
            found.get().sendMessage(core.lang().prefixed("proxy.closed"));
            return;
        }
        String target = to.get().server();
        if (target.equals(queue.get(player))) return;
        if (parties.open(found.get()) && mustChoose(player, target)) {
            queue.remove(player);
            // The menu's map is in a pack of its own, so the packs come first.
            if (starts.map()) packs.offer(found.get(), () -> ask(player, target));
            else ask(player, target);
            return;
        }
        // Waiting for another server: change over.
        queue.remove(player);
        if (parties.open(found.get())) {
            // The game server may have restarted with other packs while nobody was here to notice,
            // so read them again before offering any (see tick), once for a rush of players.
            if (System.currentTimeMillis() - packsRead > 30_000) packsStale = true;
            enqueue(player, target);
        } else {
            // A long wait until the launch: load the packs now.
            packs.offer(found.get(), () -> enqueue(player, target));
        }
    }

    private void ask(UUID player, String server) {
        Optional<Player> found = plugin.proxy().getPlayer(player);
        if (found.isEmpty() || !on(found.get()).equals(limboName)) return;
        boolean returning = starts.returning(player, server);
        asking.put(player, server);
        plugin.offerStarts(player, returning);
        // After "logged in", which comes once this returns.
        plugin.later(() -> found.get().sendMessage(core.lang().prefixed(returning ? "proxy.choose-again" : "proxy.choose-start")));
    }

    /** Their first visit to this game server, with places to start from and a lobby to choose in. */
    private boolean mustChoose(UUID player, String server) {
        return !starts.places().isEmpty() && plugin.canOfferStarts() && !starts.decided(player, server);
    }

    /**
     * The player picked a place in the lobby, or with an empty one to stay where they were: remember it
     * and go on to the server they were heading for.
     */
    void start(UUID player, String place) {
        String server = asking.get(player);
        if (server == null || (place.isEmpty() ? !starts.returning(player, server) : !starts.known(place))) return;
        asking.remove(player);
        if (place.isEmpty()) starts.keep(player, server);
        else starts.choose(player, server, place);
        play(player, server);
    }

    /** What the player chose for the game server they are on now, or null. */
    String startOf(Player p) {
        String server = on(p);
        return destination(server).isEmpty() ? null : starts.of(p.getUniqueId(), server);
    }

    private void enqueue(UUID player, String server) {
        queue.put(player, server);
        tick();
    }

    /** /lobby: back from a game server, to look around or pick another. */
    void toLobby(Player p) {
        UUID id = p.getUniqueId();
        Optional<RegisteredServer> limbo = limbo();
        if (limbo.isEmpty() || on(p).equals(limboName)) {
            p.sendMessage(core.lang().prefixed("proxy.in-lobby"));
            return;
        }
        if (!connecting.add(id)) return;
        p.createConnectionRequest(limbo.get()).connect().whenComplete((result, error) -> plugin.later(() -> {
            connecting.remove(id);
            if (error != null || result == null || !result.isSuccessful()) {
                p.sendMessage(core.lang().prefixed("proxy.lobby-failed"));
                return;
            }
            queue.remove(id);
            admitted.remove(id);
            alive.remove(id);
            p.sendMessage(core.lang().prefixed("proxy.back"));
        }));
    }

    void quit(UUID player) {
        asking.remove(player);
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
            String server = found.map(Router::on).orElse("");
            if (limbo.isEmpty() || destination(server).isEmpty()) continue;
            Player p = found.get();
            plugin.logger().warning("The server " + server + " has not answered for " + (now - e.getValue()) / 1000 + " s; " + p.getUsername() + " goes to the lobby.");
            admitted.remove(id);
            up.remove(server);
            packsStale = true;
            p.createConnectionRequest(limbo.get()).connect().whenComplete((result, error) -> plugin.later(() -> {
                if (error != null || result == null || !result.isSuccessful()) return;
                p.sendMessage(core.lang().prefixed("proxy.restarting"));
                queue.put(id, server);
            }));
        }
    }

    /** The server the player is on, empty when on none. */
    private static String on(Player p) {
        return p.getCurrentServer().map(c -> c.getServerInfo().getName()).orElse("");
    }

    /** Every two seconds: check the game servers somebody waits for and let the next few in. */
    void tick() {
        packs.tick();
        rescue();
        if (refreshing) return;
        for (String name : new HashSet<>(queue.values())) check(name);
    }

    private void check(String name) {
        var game = server(name);
        if (game.isEmpty() || !pinging.add(name)) return;
        game.get().ping().orTimeout(3, TimeUnit.SECONDS).whenComplete((ping, error) -> plugin.later(() -> {
            pinging.remove(name);
            boolean answered = error == null && ping != null;
            if (answered) up.add(name);
            else {
                up.remove(name);
                packsStale = true;
            }
            // The packs are being read for another server: its turn comes with the next check.
            if (refreshing) return;
            if (answered && packsStale) {
                // Learn the packs the game server serves now before letting anyone in.
                packsStale = false;
                packsRead = System.currentTimeMillis();
                refreshing = true;
                packs.refresh().whenComplete((ok, e) -> plugin.later(() -> {
                    refreshing = false;
                    drain(name);
                }));
                return;
            }
            drain(name);
        }));
    }

    private void drain(String name) {
        int sent = 0;
        for (UUID id : new ArrayList<>(queue.keySet())) {
            if (!name.equals(queue.get(id))) continue;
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
            if (!up.contains(name)) {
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
            connect(p, name);
        }
    }

    private void connect(Player p, String name) {
        UUID id = p.getUniqueId();
        connecting.add(id);
        admitted.put(id, name);
        p.sendActionBar(core.lang().plain("proxy.bar-joining"));
        p.createConnectionRequest(server(name).orElseThrow()).connect().whenComplete((result, error) -> plugin.later(() -> {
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
                refused(p, reason);
            }
            // Otherwise still in the limbo: try again on a later tick.
        }));
    }

    /** With another server to choose the player stays in the lobby; with only this one there is nothing to wait for. */
    private void refused(Player p, Component reason) {
        if (destinations.size() > 1) p.sendMessage(core.lang().prefixed("proxy.refused").append(reason));
        else p.disconnect(reason);
    }

    /** Whether a kick reason means the game server is stopping, starting or gone, not refusing this player. */
    private boolean restart(Component reason) {
        String text = PlainTextComponentSerializer.plainText().serialize(reason).toLowerCase(Locale.ROOT);
        return restartReasons.stream().anyMatch(text::contains);
    }

    /** The game server let a player go: back to the limbo for a restart or crash, out for anything else. */
    void kicked(KickedFromServerEvent e) {
        String name = e.getServer().getServerInfo().getName();
        if (destination(name).isEmpty()) return;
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
            Component why = reason.orElse(core.lang().plain("proxy.lost"));
            e.setResult(destinations.size() > 1 ? KickedFromServerEvent.Notify.create(core.lang().prefixed("proxy.refused").append(why))
                : KickedFromServerEvent.DisconnectPlayer.create(why));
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
            up.remove(name);
            packsStale = true;
            queue.put(id, name);
        });
    }
}
