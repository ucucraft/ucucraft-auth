package net.ucucraft.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/**
 * Where new players start once the world has opened, on the game server behind the proxy. The
 * proxy's /lobby launch writes the parties to parties.json; from then on every player who never
 * played here starts at a random safe spot on land, the members of one party at the same spot, and
 * keeps it as the respawn point until they sleep in a bed. Spots already given out are kept in
 * spawns.json, so a party member joining days later still finds the others.
 */
final class Spawns implements Listener {
    /** Ground nobody should start on. */
    private static final Set<Material> BAD = Set.of(Material.LAVA, Material.MAGMA_BLOCK, Material.CACTUS,
            Material.POWDER_SNOW, Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.FIRE, Material.BEDROCK,
            Material.SWEET_BERRY_BUSH, Material.POINTED_DRIPSTONE, Material.ICE, Material.BLUE_ICE, Material.PACKED_ICE);

    private final Plugin plugin;
    private final Logger log;
    private final Path partiesFile;
    private final Path spawnsFile;
    private final int radius;
    private final int minDistance;
    private final Executor main;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();

    /** Party id to its spot. */
    private final Map<String, double[]> partySpots = new LinkedHashMap<>();
    /** Every spot given out, x and z, to keep new ones apart. */
    private final List<double[]> spots = new ArrayList<>();
    /** Spots handed out in the spawn event, made the respawn point once the player is in. */
    private final Map<UUID, Location> respawns = new java.util.concurrent.ConcurrentHashMap<>();

    Spawns(Plugin plugin, Path partiesFile, int radius, int minDistance) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.partiesFile = partiesFile;
        this.spawnsFile = plugin.getDataFolder().toPath().resolve("spawns.json");
        this.radius = radius;
        this.minDistance = minDistance;
        this.main = task -> Bukkit.getScheduler().runTask(plugin, task);
        load();
    }

    @EventHandler
    void onSpawn(AsyncPlayerSpawnLocationEvent e) {
        if (!e.isNewPlayer()) return;
        JsonObject parties = readParties();
        if (parties == null || !parties.has("launched") || !parties.get("launched").getAsBoolean()) return;
        UUID id = e.getConnection().getProfile().getId();
        String name = e.getConnection().getProfile().getName();
        if (id == null) return;
        String party = partyOf(parties, id);
        World world = e.getSpawnLocation().getWorld();
        Location spot;
        synchronized (this) {
            double[] known = party == null ? null : partySpots.get(party);
            if (known != null) {
                spot = new Location(world, known[0], known[1], known[2]);
            } else {
                spot = pick(world);
                if (spot == null) {
                    log.warning("No safe spot found for " + name + "; they start at the world spawn.");
                    return;
                }
                double[] xyz = {spot.getX(), spot.getY(), spot.getZ()};
                spots.add(xyz);
                if (party != null) partySpots.put(party, xyz);
                save();
            }
        }
        Location start = near(world, spot);
        start.setYaw(ThreadLocalRandom.current().nextFloat() * 360 - 180);
        e.setSpawnLocation(start);
        respawns.put(id, spot);
        log.info(name + (party == null ? "" : " (party " + party.substring(0, 8) + ")") + " starts at "
                + start.getBlockX() + " " + start.getBlockY() + " " + start.getBlockZ() + ".");
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        Location spot = respawns.remove(e.getPlayer().getUniqueId());
        if (spot != null) e.getPlayer().setRespawnLocation(spot, true);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        respawns.remove(e.getPlayer().getUniqueId());
    }

    private JsonObject readParties() {
        try {
            if (!Files.isRegularFile(partiesFile)) return null;
            JsonElement root = JsonParser.parseString(Files.readString(partiesFile));
            return root.isJsonObject() ? root.getAsJsonObject() : null;
        } catch (IOException | RuntimeException e) {
            log.warning("Could not read " + partiesFile + ": " + e.getMessage());
            return null;
        }
    }

    static String partyOf(JsonObject parties, UUID player) {
        if (!parties.has("parties")) return null;
        String key = player.toString();
        for (JsonElement p : parties.getAsJsonArray("parties")) {
            JsonObject party = p.getAsJsonObject();
            if (party.has("members") && party.getAsJsonObject("members").has(key)) return party.get("id").getAsString();
        }
        return null;
    }

    /** A random safe spot on land, away from the others; looser about distance the longer it looks. Off the main thread. */
    private Location pick(World world) {
        var border = world.getWorldBorder();
        double cx = border.getCenter().getX(), cz = border.getCenter().getZ();
        int half = (int) Math.max(64, Math.min(radius, border.getSize() / 2 - 64));
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 160; attempt++) {
            double apart = attempt < 80 ? minDistance : attempt < 120 ? minDistance / 2.0 : 0;
            int x = (int) cx + r.nextInt(-half, half + 1), z = (int) cz + r.nextInt(-half, half + 1);
            if (crowded(x, z, apart)) continue;
            try {
                Location found = world.getChunkAtAsync(x >> 4, z >> 4)
                        .thenApplyAsync(chunk -> safe(world, x, z), main)
                        .get(20, TimeUnit.SECONDS);
                if (found != null) return found;
            } catch (Exception ex) {
                log.warning("Looking for a spawn spot at " + x + " " + z + " failed: " + ex);
            }
        }
        return null;
    }

    /** A safe spot a few blocks from the party's, so its members don't arrive inside each other. Off the main thread. */
    private Location near(World world, Location spot) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < 8; i++) {
            double a = r.nextDouble(Math.PI * 2), d = r.nextDouble(1.5, 4);
            int x = (int) Math.floor(spot.getX() + Math.cos(a) * d), z = (int) Math.floor(spot.getZ() + Math.sin(a) * d);
            try {
                Location found = world.getChunkAtAsync(x >> 4, z >> 4).thenApplyAsync(c -> safe(world, x, z), main).get(10, TimeUnit.SECONDS);
                if (found != null && Math.abs(found.getY() - spot.getY()) <= 3) return found;
            } catch (Exception ignored) {
                // Try another.
            }
        }
        return spot.clone();
    }

    private boolean crowded(int x, int z, double apart) {
        for (double[] s : spots) {
            double dx = s[0] - x, dz = s[2] - z;
            if (dx * dx + dz * dz < apart * apart) return true;
        }
        return false;
    }

    /** Solid dry ground above sea level, not in an ocean or river, with room to stand. Main thread. */
    static Location safe(World world, int x, int z) {
        Block top = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        Material m = top.getType();
        if (!m.isSolid() || BAD.contains(m) || top.getY() < world.getSeaLevel()) return null;
        Block feet = top.getRelative(BlockFace.UP), head = feet.getRelative(BlockFace.UP);
        if (!feet.isPassable() || !head.isPassable() || feet.isLiquid() || head.isLiquid()) return null;
        String biome = world.getBiome(x, top.getY(), z).getKey().getKey();
        if (biome.contains("ocean") || biome.contains("river")) return null;
        return top.getLocation().add(0.5, 1, 0.5);
    }

    private void load() {
        if (!Files.isRegularFile(spawnsFile)) return;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(spawnsFile)).getAsJsonObject();
            if (root.has("parties")) {
                for (var en : root.getAsJsonObject("parties").entrySet()) partySpots.put(en.getKey(), gson.fromJson(en.getValue(), double[].class));
            }
            if (root.has("spots")) {
                for (JsonElement s : root.getAsJsonArray("spots")) spots.add(gson.fromJson(s, double[].class));
            }
        } catch (IOException | RuntimeException e) {
            log.severe("Could not read " + spawnsFile + ": " + e.getMessage());
        }
    }

    private void save() {
        JsonObject root = new JsonObject();
        root.add("parties", gson.toJsonTree(partySpots));
        root.add("spots", gson.toJsonTree(spots));
        try {
            Files.createDirectories(spawnsFile.getParent());
            Path tmp = spawnsFile.resolveSibling("spawns.json.tmp");
            Files.writeString(tmp, gson.toJson(root));
            Files.move(tmp, spawnsFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.severe("Could not write " + spawnsFile + ": " + e.getMessage());
        }
    }
}
