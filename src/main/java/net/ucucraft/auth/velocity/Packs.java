package net.ucucraft.auth.velocity;

import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent.Status;
import com.velocitypowered.api.proxy.Player;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.ucucraft.auth.AuthCore;
import net.ucucraft.auth.Conf;

/**
 * The server's resource packs, sent from the proxy while players wait in the limbo, so the one
 * resource reload happens there and never in the game. The game servers' plugins keep building
 * their packs; the proxy reads each from the first of its {@code fetch} addresses that answers, to
 * learn its hash. With {@code host} on, the proxy keeps a copy (in memory and in packs/ on disk) and
 * players download it from the proxy's own port, so the packs still load while the game servers
 * are down; otherwise players download it at {@code url}. The client keeps the packs when it moves
 * on to a game server. Main thread.
 */
final class Packs {
    /** url is null when the proxy serves the pack itself. */
    record Source(String name, UUID id, List<String> fetch, String url) {}

    /** Milliseconds after arriving in the limbo before the prompt: the client's loading screen closes it. */
    private static final long SETTLE = 3000;
    /** Milliseconds without any answer before the prompt is sent again. */
    private static final long RESEND = 15000;

    /** A player loading packs: the ones still to load, and what to do once they have. */
    private static final class Offer {
        final Set<UUID> left;
        final List<ResourcePackInfo> packs;
        final Runnable then;
        long sent, deadline;
        /** The client answered something, so the prompt was seen. */
        boolean answered;

        Offer(Set<UUID> left, List<ResourcePackInfo> packs, Runnable then) {
            this.left = left;
            this.packs = packs;
            this.then = then;
        }

        Set<UUID> left() {
            return left;
        }

        Runnable then() {
            return then;
        }
    }

    private final ProxyAuth plugin;
    private final AuthCore core;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private List<Source> sources = List.of();
    /** The packs as last read: source name to hash. */
    private final Map<String, String> hashes = new LinkedHashMap<>();
    private final Map<UUID, Offer> offers = new HashMap<>();
    /** When each player last arrived in the limbo. */
    private final Map<UUID, Long> arrived = new HashMap<>();
    /** What each player has loaded: pack id to hash. */
    private final Map<UUID, Map<UUID, String>> applied = new HashMap<>();
    private boolean required = true;
    private int timeoutSeconds = 180;
    private Component prompt = Component.empty();
    private final PackHost host = new PackHost();
    private boolean hosting;
    /** Where players download hosted packs: host[:port]. Empty: the address each player joined with. */
    private String address = "";
    /** Source name to the hash it had before the current one, still served to players mid-download. */
    private final Map<String, String> previous = new HashMap<>();
    private boolean started;

    Packs(ProxyAuth plugin, AuthCore core) {
        this.plugin = plugin;
        this.core = core;
        host.route(target -> {
            if (!target.startsWith("/relay/")) return null;
            int q = target.indexOf('?');
            var r = core.relay(target.substring("/relay/".length(), q < 0 ? target.length() : q), q < 0 ? "" : target.substring(q + 1));
            return PackHost.Answer.of(r.code(), r.reason(), r.body());
        });
    }

    /** startMap: also the picture of the world for the menu of starting places, which is in this jar. */
    void configure(Conf c, boolean startMap) {
        required = c.bool("proxy.packs.required", true);
        timeoutSeconds = Math.max(30, c.integer("proxy.packs.timeout-seconds", 180));
        String p = c.string("proxy.packs.prompt", "");
        // Who declines a required pack leaves with Minecraft's own words, so the prompt has to explain.
        prompt = p.isBlank() ? core.lang().plain(required ? "proxy.packs-prompt" : "proxy.packs-prompt-optional") : MiniMessage.miniMessage().deserialize(p);
        boolean wantHost = c.bool("proxy.packs.host.enabled", false);
        address = c.string("proxy.packs.host.address", "").trim();
        // UcucraftTickets picks up the Telegram updates on the same port.
        boolean wantRelay = c.bool("telegram.forward.pickup", false);
        if ((wantHost || wantRelay) && !host.installed()) {
            // Velocity reads its connection setup only when it binds the port, right after startup.
            if (started) plugin.logger().warning("proxy.packs.host takes effect after a proxy restart.");
            else host.install(plugin.proxy(), plugin.logger());
        }
        hosting = wantHost && host.installed();
        var list = new ArrayList<Source>();
        for (Map<?, ?> m : c.sections("proxy.packs.list")) {
            Object name = m.get("name"), fetch = m.get("fetch"), url = m.get("url");
            List<String> from = fetch instanceof List<?> l ? l.stream().map(String::valueOf).filter(x -> !x.isBlank()).toList()
                : fetch == null ? List.of() : List.of(String.valueOf(fetch));
            if (name == null || from.isEmpty() || (url == null && !hosting)) {
                plugin.logger().warning("A proxy.packs.list entry needs name, fetch and url (or proxy.packs.host): " + m);
                continue;
            }
            list.add(new Source(String.valueOf(name), UUID.nameUUIDFromBytes(("ucucraft-proxy-pack:" + name).getBytes(StandardCharsets.UTF_8)),
                from, url == null ? null : String.valueOf(url)));
        }
        byte[] map = startMap && hosting ? startMap() : null;
        if (map != null) list.add(new Source(START_MAP, UUID.nameUUIDFromBytes(("ucucraft-proxy-pack:" + START_MAP).getBytes(StandardCharsets.UTF_8)), List.of(), null));
        else if (startMap) plugin.logger().warning("The map of the starting places needs proxy.packs.host; players without its pack see an empty menu.");
        sources = List.copyOf(list);
        hashes.keySet().retainAll(sources.stream().map(Source::name).toList());
        if (hosting && !started) loadCopies();
        if (map != null) {
            String hash = sha1(map);
            hashes.put(START_MAP, hash);
            host.put(hash, map);
        }
        started = true;
        refresh();
    }

    private static final String START_MAP = "start-map";

    private byte[] startMap() {
        var out = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(out)) {
            for (String file : List.of("pack.mcmeta", "assets/ucucraft/font/start_map.json", "assets/ucucraft/items/blank.json", "assets/ucucraft/textures/font/start_map.png")) {
                try (var in = Packs.class.getResourceAsStream("/start-map/" + file)) {
                    if (in == null) throw new IOException(file + " is missing from the jar");
                    var entry = new java.util.zip.ZipEntry(file);
                    // The same bytes, and so the same hash, on every start.
                    entry.setTimeLocal(java.time.LocalDateTime.of(1980, 1, 1, 0, 0));
                    zip.putNextEntry(entry);
                    in.transferTo(zip);
                    zip.closeEntry();
                }
            }
        } catch (IOException e) {
            plugin.logger().warning("Could not build the map of the starting places: " + e.getMessage());
            return null;
        }
        return out.toByteArray();
    }

    private Path copy(String name) {
        return plugin.dataDir().resolve("packs").resolve(name + ".zip");
    }

    /** The copies kept from the last run, so players get packs at once even if no game server answers. */
    private void loadCopies() {
        for (Source s : sources) {
            Path f = copy(s.name());
            if (!Files.isRegularFile(f)) continue;
            try {
                byte[] bytes = Files.readAllBytes(f);
                String hash = sha1(bytes);
                hashes.put(s.name(), hash);
                host.put(hash, bytes);
                plugin.logger().info("The " + s.name() + " pack is " + hash + " (" + bytes.length / 1024 + " KiB, kept from the last run).");
            } catch (IOException e) {
                plugin.logger().warning("Could not read the kept " + s.name() + " pack: " + e.getMessage());
            }
        }
    }

    /**
     * Reads every pack again to learn its hash; keeps the old hash of a pack that cannot be read.
     * Completes on the main thread once every pack has answered or failed.
     */
    CompletableFuture<Void> refresh() {
        var all = new ArrayList<CompletableFuture<?>>();
        for (Source s : sources) {
            if (s.fetch().isEmpty()) continue;
            var done = new CompletableFuture<Void>();
            all.add(done);
            fetch(s, 0, new ArrayList<>(), done);
        }
        return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new));
    }

    /** Reads the pack from its i-th address, going on to the next while one fails. */
    private void fetch(Source s, int i, List<String> failures, CompletableFuture<Void> done) {
        if (i >= s.fetch().size()) {
            plugin.logger().warning("Could not read the " + s.name() + " pack (" + String.join("; ", failures) + ")"
                + (hashes.containsKey(s.name()) ? ", keeping " + hashes.get(s.name()) + "." : "."));
            done.complete(null);
            return;
        }
        String from = s.fetch().get(i);
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(from)).timeout(Duration.ofSeconds(30)).GET().build();
        } catch (IllegalArgumentException e) {
            failures.add(from + ": " + e.getMessage());
            fetch(s, i + 1, failures, done);
            return;
        }
        http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).whenComplete((response, error) -> plugin.later(() -> {
            if (error != null || response == null || response.statusCode() != 200) {
                failures.add(from + ": " + (error != null ? error.getMessage() : response == null ? "no answer" : "HTTP " + response.statusCode()));
                fetch(s, i + 1, failures, done);
                return;
            }
            try {
                read(s, response.body(), from);
            } finally {
                done.complete(null);
            }
        }));
    }

    private void read(Source s, byte[] bytes, String from) {
        String hash = sha1(bytes);
        String old = hashes.put(s.name(), hash);
        if (hash.equals(old)) return;
        plugin.logger().info("The " + s.name() + " pack is " + hash + " (" + bytes.length / 1024 + " KiB, from " + from + ").");
        if (!hosting) return;
        host.put(hash, bytes);
        if (old != null) previous.put(s.name(), old);
        var keep = new java.util.HashSet<>(hashes.values());
        keep.addAll(previous.values());
        host.retain(keep);
        try {
            Path f = copy(s.name()), tmp = f.resolveSibling(s.name() + ".zip.tmp");
            Files.createDirectories(f.getParent());
            Files.write(tmp, bytes);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.logger().warning("Could not keep a copy of the " + s.name() + " pack: " + e.getMessage());
        }
    }

    /** The packs as offered to this player; hosted packs carry the address the player joined with. */
    private List<ResourcePackInfo> current(Player p) {
        var out = new ArrayList<ResourcePackInfo>();
        for (Source s : sources) {
            String hash = hashes.get(s.name());
            if (hash == null) continue;
            String url;
            if (hosting) {
                String at = !address.isEmpty() ? address
                    : p.getVirtualHost().map(a -> a.getHostString() + ":" + a.getPort()).orElse(null);
                if (at == null) continue;
                url = "http://" + at + PackHost.path(s.name(), hash);
            } else url = s.url().replace("{sha1}", hash);
            out.add(ResourcePackInfo.resourcePackInfo(s.id(), URI.create(url), hash));
        }
        return out;
    }

    /** Pack id to its current hash. */
    private Map<UUID, String> currentHashes() {
        var out = new HashMap<UUID, String>();
        for (Source s : sources) {
            String hash = hashes.get(s.name());
            if (hash != null) out.put(s.id(), hash);
        }
        return out;
    }

    /** Sends the packs the player lacks, and runs {@code then} once they are loaded (at once if none). */
    void offer(Player p, Runnable then) {
        UUID id = p.getUniqueId();
        var have = applied.getOrDefault(id, Map.of());
        var need = current(p).stream().filter(i -> !i.hash().equals(have.get(i.id()))).toList();
        if (need.isEmpty()) {
            then.run();
            return;
        }
        Set<UUID> left = new HashSet<>();
        for (var i : need) left.add(i.id());
        Offer o = new Offer(left, need, then);
        o.deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        offers.put(id, o);
        p.sendActionBar(core.lang().plain("proxy.bar-packs"));
        prompt(p, o);
    }

    /**
     * Sends the prompt once the player's client has finished loading the limbo, and again while it
     * gives no answer: the loading screen closes a prompt that arrives too early, and the client
     * never says so. A prompt still on the screen is updated, not doubled.
     */
    private void prompt(Player p, Offer o) {
        long now = System.currentTimeMillis();
        if (o.answered || now - arrived.getOrDefault(p.getUniqueId(), now) < SETTLE || now - o.sent < RESEND) return;
        // Velocity holds back a pack it still awaits an answer for, so forget the lost prompt first.
        if (o.sent != 0) o.packs.forEach(i -> p.removeResourcePacks(i.id()));
        o.sent = now;
        p.sendResourcePacks(ResourcePackRequest.resourcePackRequest().packs(o.packs).required(required).prompt(prompt).replace(false).build());
    }

    void arrived(UUID player) {
        arrived.put(player, System.currentTimeMillis());
    }

    void status(UUID player, UUID pack, Status status) {
        Offer o = offers.get(player);
        if (o == null || !o.left().contains(pack)) return;
        o.answered = true;
        switch (status) {
            case SUCCESSFUL -> {
                String hash = currentHashes().getOrDefault(pack, "");
                applied.computeIfAbsent(player, k -> new HashMap<>()).put(pack, hash);
                done(player, o, pack);
            }
            case DECLINED, FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD -> {
                if (required) {
                    offers.remove(player);
                    String key = status == Status.DECLINED ? "proxy.packs-declined" : "proxy.packs-failed";
                    plugin.proxy().getPlayer(player).ifPresent(p -> p.disconnect(core.lang().plain(key)));
                } else done(player, o, pack);
            }
            // DISCARDED too: a prompt sent twice and accepted replaces its own first copy.
            default -> {}
        }
    }

    private void done(UUID player, Offer o, UUID pack) {
        o.left().remove(pack);
        if (!o.left().isEmpty()) return;
        offers.remove(player);
        o.then().run();
    }

    /** Sends the prompts that are due, and players who take too long away; called from the router's tick. */
    void tick() {
        long now = System.currentTimeMillis();
        for (var e : new ArrayList<>(offers.entrySet())) {
            if (e.getValue().deadline > now) {
                plugin.proxy().getPlayer(e.getKey()).ifPresent(p -> prompt(p, e.getValue()));
                continue;
            }
            offers.remove(e.getKey());
            plugin.proxy().getPlayer(e.getKey()).ifPresent(p -> {
                if (required) p.disconnect(core.lang().plain("proxy.packs-timeout"));
                else e.getValue().then().run();
            });
        }
    }

    boolean loading(UUID player) {
        return offers.containsKey(player);
    }

    /** Whether a pack changed since the player loaded it. */
    boolean outdated(UUID player) {
        var have = applied.getOrDefault(player, Map.of());
        return currentHashes().entrySet().stream().anyMatch(e -> !e.getValue().equals(have.get(e.getKey())));
    }

    void quit(UUID player) {
        offers.remove(player);
        applied.remove(player);
        arrived.remove(player);
    }

    static String sha1(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
