package net.ucucraft.auth.velocity;

import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent.Status;
import com.velocitypowered.api.proxy.Player;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
 * resource reload happens there and never in the game. The game server's plugins keep building and
 * serving their packs; the proxy reads each from {@code fetch} to learn its hash and offers it at
 * {@code url}. The client keeps the packs when it moves on to the game server. Main thread.
 */
final class Packs {
    record Source(String name, UUID id, String fetch, String url) {}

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

    Packs(ProxyAuth plugin, AuthCore core) {
        this.plugin = plugin;
        this.core = core;
    }

    void configure(Conf c) {
        required = c.bool("proxy.packs.required", true);
        timeoutSeconds = Math.max(30, c.integer("proxy.packs.timeout-seconds", 180));
        String p = c.string("proxy.packs.prompt", "");
        // Who declines a required pack leaves with Minecraft's own words, so the prompt has to explain.
        prompt = p.isBlank() ? core.lang().plain(required ? "proxy.packs-prompt" : "proxy.packs-prompt-optional") : MiniMessage.miniMessage().deserialize(p);
        var list = new ArrayList<Source>();
        for (Map<?, ?> m : c.sections("proxy.packs.list")) {
            String name = String.valueOf(m.get("name")), fetch = String.valueOf(m.get("fetch")), url = String.valueOf(m.get("url"));
            if (m.get("name") == null || m.get("fetch") == null || m.get("url") == null) {
                plugin.logger().warning("A proxy.packs.list entry needs name, fetch and url: " + m);
                continue;
            }
            list.add(new Source(name, UUID.nameUUIDFromBytes(("ucucraft-proxy-pack:" + name).getBytes(StandardCharsets.UTF_8)), fetch, url));
        }
        sources = List.copyOf(list);
        hashes.keySet().retainAll(sources.stream().map(Source::name).toList());
        refresh();
    }

    /**
     * Reads every pack again to learn its hash; keeps the old hash of a pack that cannot be read.
     * Completes on the main thread once every pack has answered or failed.
     */
    CompletableFuture<Void> refresh() {
        var all = new ArrayList<CompletableFuture<?>>();
        for (Source s : sources) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(s.fetch())).timeout(Duration.ofSeconds(30)).GET().build();
            CompletableFuture<HttpResponse<byte[]>> f = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            var done = new CompletableFuture<Void>();
            all.add(done);
            f.whenComplete((response, error) -> plugin.later(() -> {
                try {
                    read(s, response, error);
                } finally {
                    done.complete(null);
                }
            }));
        }
        return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new));
    }

    private void read(Source s, HttpResponse<byte[]> response, Throwable error) {
        if (error != null || response == null || response.statusCode() != 200) {
            plugin.logger().warning("Could not read the " + s.name() + " pack from " + s.fetch() + ": "
                + (error != null ? error.getMessage() : response == null ? "no answer" : "HTTP " + response.statusCode()));
            return;
        }
        String hash = sha1(response.body());
        String old = hashes.put(s.name(), hash);
        if (!hash.equals(old)) plugin.logger().info("The " + s.name() + " pack is " + hash + " (" + response.body().length / 1024 + " KiB).");
    }

    private List<ResourcePackInfo> current() {
        var out = new ArrayList<ResourcePackInfo>();
        for (Source s : sources) {
            String hash = hashes.get(s.name());
            if (hash != null) out.add(ResourcePackInfo.resourcePackInfo(s.id(), URI.create(s.url().replace("{sha1}", hash)), hash));
        }
        return out;
    }

    /** Sends the packs the player lacks, and runs {@code then} once they are loaded (at once if none). */
    void offer(Player p, Runnable then) {
        UUID id = p.getUniqueId();
        var have = applied.getOrDefault(id, Map.of());
        var need = current().stream().filter(i -> !i.hash().equals(have.get(i.id()))).toList();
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
                String hash = current().stream().filter(i -> i.id().equals(pack)).map(ResourcePackInfo::hash).findFirst().orElse("");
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
        return current().stream().anyMatch(i -> !i.hash().equals(have.get(i.id())));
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
