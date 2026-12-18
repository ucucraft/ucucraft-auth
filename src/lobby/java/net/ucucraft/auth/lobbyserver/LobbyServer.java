package net.ucucraft.auth.lobbyserver;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.GlobalEventHandler;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.Clock;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.anvil.AnvilLoader;
import net.minestom.server.world.clock.WorldClock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Logger;

/**
 * The lobby world players see each other in, a Minestom server running inside the proxy.
 * It is loaded in its own class loader with its own copy of Minestom and Adventure, so the proxy
 * talks to it only through {@link #start(Map)} and JDK types. Everything about logins, packs and
 * routing stays on the proxy; this only holds the world, the players in it and their chat.
 */
public final class LobbyServer {

    private static final Logger LOG = Logger.getLogger("UcucraftAuth");

    private LobbyServer() {
    }

    /**
     * Starts the lobby. Settings: host, port, secret (Velocity's forwarding secret), world (a folder
     * with region/ to load instead of the built-in island), spawn-x, spawn-y, spawn-z, spawn-yaw,
     * spawn-spread (players land at random within this many blocks of the spawn), floor (players below it go back to spawn), time (fixed time of day), brand.
     * Returns what stops it.
     */
    @SuppressWarnings("removal") // AnvilLoader(Path): its replacement needs the dimension key, the overworld here.
    public static AutoCloseable start(Map<String, Object> settings) {
        MinecraftServer server = MinecraftServer.init(new Auth.Velocity(str(settings, "secret", "")));
        MinecraftServer.setBrandName(str(settings, "brand", "UCUCraft"));

        InstanceContainer world = MinecraftServer.getInstanceManager().createInstanceContainer();
        world.setChunkSupplier(LightingChunk::new);
        Path folder = Path.of(str(settings, "world", "lobby-world"));
        if (Files.isDirectory(folder.resolve("region"))) {
            world.setChunkLoader(new AnvilLoader(folder));
            LOG.info("The lobby loads its world from " + folder + ".");
        } else {
            world.setGenerator(new Island());
        }
        try {
            Clock clock = world.clock(WorldClock.OVERWORLD);
            if (clock != null) {
                clock.time((long) num(settings, "time", 6000));
                clock.pause();
            }
        } catch (RuntimeException e) {
            LOG.warning("The lobby's time of day could not be fixed: " + e);
        }

        Pos spawn = new Pos(num(settings, "spawn-x", 0.5), num(settings, "spawn-y", Island.TOP + 1),
                num(settings, "spawn-z", 0.5), (float) num(settings, "spawn-yaw", 0), 0);
        double floor = num(settings, "floor", Island.WATER - 8);
        // Players land a few blocks apart instead of inside each other. A custom world sets its own spread.
        boolean custom = Files.isDirectory(folder.resolve("region"));
        double spread = num(settings, "spawn-spread", custom ? 0 : 6);

        GlobalEventHandler events = MinecraftServer.getGlobalEventHandler();
        events.addListener(AsyncPlayerConfigurationEvent.class, e -> {
            e.setSpawningInstance(world);
            double a = Math.random() * Math.PI * 2, r = Math.sqrt(Math.random()) * spread;
            e.getPlayer().setRespawnPoint(spawn.add(Math.cos(a) * r, 0, Math.sin(a) * r).withYaw((float) (Math.random() * 360 - 180)));
        });
        events.addListener(PlayerSpawnEvent.class, e -> e.getPlayer().setGameMode(GameMode.ADVENTURE));
        events.addListener(PlayerMoveEvent.class, e -> {
            if (e.getNewPosition().y() < floor) e.getPlayer().teleport(spawn);
        });

        int sx = (int) Math.floor(spawn.x()) >> 4, sz = (int) Math.floor(spawn.z()) >> 4;
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) world.loadChunk(sx + x, sz + z);

        server.start(str(settings, "host", "127.0.0.1"), (int) num(settings, "port", 30066));
        return MinecraftServer::stopCleanly;
    }

    private static String str(Map<String, Object> s, String key, String fallback) {
        Object v = s.get(key);
        return v == null ? fallback : v.toString();
    }

    private static double num(Map<String, Object> s, String key, double fallback) {
        Object v = s.get(key);
        return v instanceof Number n ? n.doubleValue() : fallback;
    }
}
