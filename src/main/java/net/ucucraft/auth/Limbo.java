package net.ucucraft.auth;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Hides what an impostor could learn before logging in: the inventory is cleared and the player
 * waits at spawn, so neither the items nor the coordinates of someone else's base show. Both are
 * written to limbo/&lt;uuid&gt;.yml before anything changes, so a crash loses nothing; an existing file
 * is never overwritten, because then it already holds the real state.
 */
final class Limbo {
    private final Plugin plugin;
    private final File dir;

    Limbo(Plugin plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "limbo");
    }

    void enter(Player player, boolean hideInventory, boolean hideLocation, Location waitAt) {
        if (!hideInventory && !hideLocation) return;
        File file = file(player.getUniqueId());
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        if (hideInventory && !y.contains("inventory")) {
            ItemStack[] contents = Arrays.stream(player.getInventory().getContents())
                .map(i -> i == null ? ItemStack.empty() : i).toArray(ItemStack[]::new);
            y.set("inventory", Base64.getEncoder().encodeToString(ItemStack.serializeItemsAsBytes(contents)));
        }
        if (hideLocation && waitAt != null && !y.contains("location.world")) {
            Location l = player.getLocation();
            y.set("location.world", l.getWorld().getName());
            y.set("location.x", l.getX());
            y.set("location.y", l.getY());
            y.set("location.z", l.getZ());
            y.set("location.yaw", l.getYaw());
            y.set("location.pitch", l.getPitch());
        }
        if (!save(y, file)) return; // Without a copy on disk, change nothing.
        if (hideInventory) player.getInventory().clear();
        if (hideLocation && waitAt != null) player.teleport(waitAt);
    }

    /**
     * Gives back what {@link #enter} took. On quit only the inventory comes back, so the player's own
     * save holds their items; the location stays in the file and is restored at the next login.
     */
    void leave(Player player, boolean quitting) {
        File file = file(player.getUniqueId());
        if (!file.isFile()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        String inventory = y.getString("inventory");
        if (inventory != null) {
            try {
                player.getInventory().setContents(ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(inventory)));
                y.set("inventory", null);
            } catch (RuntimeException e) {
                plugin.getLogger().severe("Could not give " + player.getName() + " their inventory back; it stays in " + file + ": " + e);
            }
        }
        if (!quitting && y.contains("location.world")) {
            var world = Bukkit.getWorld(y.getString("location.world", ""));
            if (world != null && player.teleport(new Location(world, y.getDouble("location.x"), y.getDouble("location.y"),
                    y.getDouble("location.z"), (float) y.getDouble("location.yaw"), (float) y.getDouble("location.pitch"))))
                y.set("location", null);
        }
        if (y.getKeys(false).isEmpty()) {
            if (!file.delete()) plugin.getLogger().warning("Could not delete " + file);
        } else {
            save(y, file);
        }
    }

    private File file(UUID id) {
        return new File(dir, id + ".yml");
    }

    private boolean save(YamlConfiguration y, File file) {
        try {
            y.save(file);
            return true;
        } catch (IOException e) {
            plugin.getLogger().severe("Could not write " + file + ": " + e.getMessage());
            return false;
        }
    }
}
