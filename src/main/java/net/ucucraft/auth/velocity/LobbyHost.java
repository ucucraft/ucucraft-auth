package net.ucucraft.auth.velocity;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.ucucraft.auth.Conf;

/**
 * Runs the lobby world (Minestom, see src/lobby) inside the proxy. Its jars ship in this plugin's jar
 * under lobby/ and are unpacked to lobby-lib/ in the data folder, then loaded in a class loader of
 * their own whose parent is the JDK's, so Minestom's Adventure, Gson and SLF4J never meet Velocity's.
 * The two sides only share JDK types: a settings map in, an AutoCloseable out.
 */
public final class LobbyHost {
    /** The messages the lobby shows, under hub. in the language files. */
    public static final List<String> TEXTS = List.of("health", "subtitle", "spear", "spear-lore", "wind", "wind-lore", "compass", "compass-lore", "menu", "menu-go", "menu-closed", "start-menu", "start-go", "start-recommended", "start-keep", "start-keep-lore",
        "classic-sign", "wind-sign", "finish-sign", "classic-start", "wind-start", "checkpoint", "finish", "finish-best",
        "classic-record", "wind-record", "classic-board", "wind-board", "board-empty", "board-line-1", "board-line-2", "board-line-3", "board-line", "run-left", "run-toys",
        "arena-sign", "arena-title", "arena-leave", "arena-leave-lore", "arena-start", "arena-alone",
        "arena-beat", "arena-pushed", "arena-fled", "arena-fell", "arena-streak", "arena-board", "arena-board-empty",
        "mace-sign", "mace-title", "mace-start", "mace-board");

    private final ProxyAuth plugin;
    private volatile AutoCloseable running;
    /** Opens the menu of starting places for a player; the lobby puts it here when it starts. */
    private final Map<String, Consumer<UUID>> hooks = new ConcurrentHashMap<>();
    private URLClassLoader loader;

    LobbyHost(ProxyAuth plugin) {
        this.plugin = plugin;
    }

    /** Starts the lobby when proxy.lobby.enabled is on. Once per proxy start: Minestom cannot restart in one JVM. */
    void start(Conf c) {
        if (!c.bool("proxy.lobby.enabled", false) || running != null) return;
        try {
            String secret = secret(c);
            if (secret == null) {
                plugin.logger().severe("The lobby needs Velocity's forwarding secret (proxy.lobby.secret-file); it is not started.");
                return;
            }
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("secret", secret);
            s.put("host", c.string("proxy.lobby.host", "127.0.0.1"));
            s.put("port", c.integer("proxy.lobby.port", 30066));
            s.put("world", plugin.dataDir().resolve(c.string("proxy.lobby.world", "lobby-world")).toString());
            s.put("records", plugin.dataDir().resolve("parkour-times.properties").toString());
            s.put("brand", c.string("server-name", "UCUCraft"));
            for (String key : List.of("spawn-x", "spawn-y", "spawn-z", "spawn-yaw", "spawn-spread", "floor", "time")) {
                if (c.get("proxy.lobby." + key) instanceof Number n) s.put(key, n);
            }
            Map<String, String> texts = new LinkedHashMap<>();
            for (String key : TEXTS) texts.put(key, plugin.lang().raw("hub." + key));
            s.put("texts", texts);
            s.put("play", (BiConsumer<UUID, String>) plugin::play);
            s.put("menu", (Function<UUID, List<Map<String, Object>>>) plugin::menu);
            s.put("starts", (Supplier<List<Map<String, Object>>>) plugin::starts);
            s.put("start", (BiConsumer<UUID, String>) plugin::start);
            s.put("may-keep", (Function<UUID, Boolean>) plugin::mayKeep);
            s.put("hooks", hooks);
            if (c.bool("proxy.lobby.voice.enabled", false)) {
                s.put("voice-port", c.integer("proxy.lobby.voice.port", 24454));
                s.put("voice-bind", c.string("proxy.lobby.voice.bind", "0.0.0.0"));
                s.put("voice-host", c.string("proxy.lobby.voice.host", ""));
                if (c.get("proxy.lobby.voice.distance") instanceof Number n) s.put("voice-distance", n);
                s.put("may-speak", (Function<UUID, Boolean>) plugin::maySpeak);
            }
            loader = new URLClassLoader("ucucraft-lobby", unpack(), ClassLoader.getPlatformClassLoader());
            Thread thread = Thread.currentThread();
            ClassLoader before = thread.getContextClassLoader();
            // Minestom finds its SLF4J provider and codecs through the context class loader, and its
            // threads inherit it from this one.
            thread.setContextClassLoader(loader);
            try {
                Object stop = Class.forName("net.ucucraft.auth.lobbyserver.LobbyServer", true, loader)
                        .getMethod("start", Map.class).invoke(null, s);
                running = (AutoCloseable) stop;
            } finally {
                thread.setContextClassLoader(before);
            }
            plugin.logger().info("The lobby is up on " + s.get("host") + ":" + s.get("port") + ".");
        } catch (ReflectiveOperationException | IOException | RuntimeException e) {
            plugin.logger().log(Level.SEVERE, "The lobby could not start", e);
        }
    }

    boolean running() {
        return running != null && hooks.containsKey("offer-starts");
    }

    /** Shows the player the starting places, now or as soon as they are in the lobby. */
    void offerStarts(UUID player) {
        Consumer<UUID> offer = hooks.get("offer-starts");
        if (offer != null) offer.accept(player);
    }

    void stop() {
        if (running == null) return;
        try {
            running.close();
        } catch (Exception e) {
            plugin.logger().log(Level.WARNING, "The lobby did not stop cleanly", e);
        }
        running = null;
        try {
            loader.close();
        } catch (IOException ignored) {
            // Nothing left to do.
        }
    }

    /** Velocity's forwarding secret: from the environment like PicoLimbo, else the file velocity.toml names. */
    private String secret(Conf c) throws IOException {
        String env = System.getenv("VELOCITY_FORWARDING_SECRET");
        if (env != null && !env.isBlank()) return env.strip();
        Path file = Path.of(c.string("proxy.lobby.secret-file", "forwarding.secret"));
        return Files.isRegularFile(file) ? Files.readString(file).strip() : null;
    }

    /** Copies the bundled jars to lobby-lib/, replacing them when this plugin's build changed. */
    private URL[] unpack() throws IOException {
        List<String> names;
        try (InputStream index = plugin.resource("lobby/index.txt")) {
            if (index == null) throw new IOException("this jar has no lobby/ (built without the lobby)");
            names = new String(index.readAllBytes(), StandardCharsets.UTF_8).lines().map(String::strip).filter(n -> !n.isEmpty()).toList();
        }
        Path dir = plugin.dataDir().resolve("lobby-lib");
        Files.createDirectories(dir);
        String stamp = String.valueOf(Files.getLastModifiedTime(Path.of(jarPath())).toMillis());
        Path mark = dir.resolve(".build");
        boolean fresh = !Files.isRegularFile(mark) || !Files.readString(mark).equals(stamp);
        List<URL> urls = new ArrayList<>();
        for (String name : names) {
            Path out = dir.resolve(name);
            if (fresh || !Files.isRegularFile(out)) {
                try (InputStream in = plugin.resource("lobby/" + name)) {
                    if (in == null) throw new IOException("lobby/" + name + " is missing from the jar");
                    Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            urls.add(out.toUri().toURL());
        }
        if (fresh) {
            try (var old = Files.list(dir)) {
                for (Path p : old.toList()) {
                    String n = p.getFileName().toString();
                    if (n.endsWith(".jar") && !names.contains(n)) Files.delete(p);
                }
            }
            Files.writeString(mark, stamp);
        }
        return urls.toArray(URL[]::new);
    }

    private static String jarPath() {
        try {
            return Path.of(LobbyHost.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (Exception e) {
            return ".";
        }
    }
}
