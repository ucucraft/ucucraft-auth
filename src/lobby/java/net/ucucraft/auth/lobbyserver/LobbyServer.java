package net.ucucraft.auth.lobbyserver;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.event.GlobalEventHandler;
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.instance.Clock;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.anvil.AnvilLoader;
import net.minestom.server.timer.TaskSchedule;
import net.minestom.server.world.DimensionType;
import net.minestom.server.world.clock.WorldClock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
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
     * with region/ to load instead of the built-in hub), spawn-x, spawn-y, spawn-z, spawn-yaw,
     * spawn-spread (players land at random within this many blocks of the spawn), floor (players below it go back to spawn), time (fixed time of day, custom worlds only), brand,
     * records (the file for the parkour times), texts (the hub.* messages by key), menu (a Function from a player's UUID to the servers on offer:
     * maps with id, title, lore, icon and open) play (a BiConsumer of the UUID and the chosen id),
     * starts (a Supplier of the places to start from, maps like menu's), start (a BiConsumer of the UUID and the chosen place, empty to stay where they were),
     * may-keep (a Function from the UUID to whether they may),
     * voice-port (UDP, for the Simple Voice Chat mod; 0 for none), voice-bind, voice-host, voice-distance,
     * may-speak (a Function from the UUID to whether others hear them there) and
     * hooks (a map the lobby puts offer-starts in, a Consumer of the UUID to show those places to).
     * Returns what stops it.
     */
    @SuppressWarnings("removal") // AnvilLoader(Path): its replacement needs the dimension key, the overworld here.
    public static AutoCloseable start(Map<String, Object> settings) {
        // The arena allows for the way to the server, which Minestom's own check does not.
        System.setProperty("minestom.enforce-entity-interaction-range", "false");
        MinecraftServer server = MinecraftServer.init(new Auth.Velocity(str(settings, "secret", "")));
        MinecraftServer.setBrandName(str(settings, "brand", "UCUCraft"));

        Path folder = Path.of(str(settings, "world", "lobby-world"));
        boolean custom = Files.isDirectory(folder.resolve("region"));
        InstanceContainer world = MinecraftServer.getInstanceManager()
                .createInstanceContainer(custom ? DimensionType.OVERWORLD : Hub.dimension());
        world.setChunkSupplier(LightingChunk::new);
        HubPlan plan = new HubPlan();
        Hub hub = new Hub(plan);
        Texts texts = new Texts(settings.get("texts") instanceof Map<?, ?> m ? m : Map.of());
        if (custom) {
            world.setChunkLoader(new AnvilLoader(folder));
            LOG.info("The lobby loads its world from " + folder + ".");
            fixTime(world, (long) num(settings, "time", 6000));
        } else {
            world.setGenerator(hub);
        }

        Pos spawn = new Pos(num(settings, "spawn-x", 0.5), num(settings, "spawn-y", HubPlan.TOP + 1),
                num(settings, "spawn-z", 9.5), (float) num(settings, "spawn-yaw", 180), 0);
        double floor = num(settings, "floor", HubPlan.TOP - 10);
        // Players land a few blocks apart instead of inside each other. A custom world sets its own spread.
        double spread = num(settings, "spawn-spread", custom ? 0 : 2.5);

        @SuppressWarnings("unchecked")
        BiConsumer<UUID, String> play = settings.get("play") instanceof BiConsumer<?, ?> c ? (BiConsumer<UUID, String>) c : (id, chosen) -> {};
        @SuppressWarnings("unchecked")
        Function<UUID, List<Map<String, Object>>> menu = settings.get("menu") instanceof Function<?, ?> f
                ? (Function<UUID, List<Map<String, Object>>>) f : id -> List.of();
        @SuppressWarnings("unchecked")
        Supplier<List<Map<String, Object>>> places = settings.get("starts") instanceof Supplier<?> f
                ? (Supplier<List<Map<String, Object>>>) f : List::of;
        @SuppressWarnings("unchecked")
        BiConsumer<UUID, String> start = settings.get("start") instanceof BiConsumer<?, ?> c ? (BiConsumer<UUID, String>) c : (id, chosen) -> {};
        @SuppressWarnings("unchecked")
        Function<UUID, Boolean> mayKeep = settings.get("may-keep") instanceof Function<?, ?> f ? (Function<UUID, Boolean>) f : id -> false;
        ServerMenu servers = new ServerMenu(texts, menu, play, places, start, mayKeep);
        if (settings.get("hooks") instanceof Map<?, ?> hooks) {
            @SuppressWarnings("unchecked")
            Map<String, Consumer<UUID>> out = (Map<String, Consumer<UUID>>) hooks;
            out.put("offer-starts", servers::offerStarts);
        }
        Motion motion = new Motion();
        Records records = new Records(settings.get("records") == null ? null : Path.of(str(settings, "records", "")));
        Boards boards = new Boards(texts, records);
        Parkour parkour = new Parkour(plan, texts, records, boards);
        List<Arena> arenas = new ArrayList<>();
        Toys toys = new Toys(texts, motion, parkour, p -> fightOf(arenas, p) != null, (from, to) -> {
            Arena fight = fightOf(arenas, from);
            return fight == fightOf(arenas, to) && (fight == null || from == to || fight.open(to));
        }, (from, to) -> {
            Arena fight = fightOf(arenas, from);
            if (fight != null) fight.pushed(from, to);
        }, servers::open);
        for (HubPlan.Arena a : plan.arenas()) {
            arenas.add(new Arena(a, a == plan.mace ? Arena.MACE : Arena.SWORD, texts, records, boards, motion, p -> {
                parkour.stop(p);
                motion.forget(p);
                toys.remember(p);
            }, toys::give));
        }

        GlobalEventHandler events = MinecraftServer.getGlobalEventHandler();
        events.addListener(AsyncPlayerConfigurationEvent.class, e -> {
            e.setSpawningInstance(world);
            double a = Math.random() * Math.PI * 2, r = Math.sqrt(Math.random()) * spread;
            e.getPlayer().setRespawnPoint(spawn.add(Math.cos(a) * r, 0, Math.sin(a) * r));
        });
        events.addListener(PlayerSpawnEvent.class, e -> {
            e.getPlayer().setGameMode(GameMode.ADVENTURE);
            toys.give(e.getPlayer());
        });
        events.addListener(PlayerMoveEvent.class, e -> {
            Player p = e.getPlayer();
            Pos to = e.getNewPosition();
            if (!custom) {
                // Whoever fights is in that fight wherever they fly, also over the other arena.
                Arena fight = fightOf(arenas, p);
                if (fight != null) {
                    fight.moved(p, to, e.isOnGround());
                    return;
                }
                for (Arena a : arenas) if (a.moved(p, to, e.isOnGround())) return;
            }
            if (to.y() < floor) {
                Pos back = custom ? null : parkour.back(p);
                motion.forget(p);
                p.setVelocity(Vec.ZERO);
                p.teleport(back == null ? spawn : back);
                return;
            }
            motion.moved(p, to, e.isOnGround());
            if (!custom) parkour.moved(p, to, e.isOnGround());
        });
        events.addListener(PlayerDisconnectEvent.class, e -> parkour.stop(e.getPlayer()));
        servers.listen(events);
        new HealthTag(texts.of("health")).listen(events);
        toys.listen(events);
        // After the toys: they ask it who is fighting, also about someone on the way out.
        if (!custom) arenas.forEach(a -> a.listen(events));
        int voicePort = (int) num(settings, "voice-port", 0);
        @SuppressWarnings("unchecked")
        Function<UUID, Boolean> maySpeak = settings.get("may-speak") instanceof Function<?, ?> f ? (Function<UUID, Boolean>) f : id -> true;
        AutoCloseable voice = voicePort <= 0 ? () -> { } : Voice.start(events, str(settings, "voice-bind", "0.0.0.0"), voicePort,
                str(settings, "voice-host", ""), num(settings, "voice-distance", 48), maySpeak);

        int sx = (int) Math.floor(spawn.x()) >> 4, sz = (int) Math.floor(spawn.z()) >> 4;
        for (int x = -5; x <= 5; x++) for (int z = -5; z <= 5; z++) world.loadChunk(sx + x, sz + z).join();
        if (!custom) {
            hub.decorate(world, texts);
            boards.put(world, plan);
            MinecraftServer.getSchedulerManager().buildTask(() -> parkour.tick(world)).repeat(TaskSchedule.tick(10)).schedule();
        }

        server.start(str(settings, "host", "127.0.0.1"), (int) num(settings, "port", 30066));
        return () -> {
            voice.close();
            MinecraftServer.stopCleanly();
        };
    }

    /** The arena the player fights in, or null. */
    private static Arena fightOf(List<Arena> arenas, Player p) {
        for (Arena a : arenas) if (a.in(p)) return a;
        return null;
    }

    private static void fixTime(InstanceContainer world, long time) {
        try {
            Clock clock = world.clock(WorldClock.OVERWORLD);
            if (clock != null) {
                clock.time(time);
                clock.pause();
            }
        } catch (RuntimeException e) {
            LOG.warning("The lobby's time of day could not be fixed: " + e);
        }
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
