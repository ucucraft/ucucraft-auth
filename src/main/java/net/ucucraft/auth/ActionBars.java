package net.ucucraft.auth;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Sends action bar messages under the UCUCraft sharing rule: the player metadata key
 * {@value #KEY} holds the epoch millisecond until which this message should stay, and the
 * Weather season line waits while any plugin's value is in the future.
 */
public final class ActionBars {
    public static final String KEY = "ucucraft-actionbar";
    private static final long HOLD_MILLIS = 3000;

    private ActionBars() {}

    /** Sends on behalf of the plugin whose jar holds this class. */
    public static void send(Player player, Component text) {
        send(JavaPlugin.getProvidingPlugin(ActionBars.class), player, text, HOLD_MILLIS);
    }

    public static void send(Plugin plugin, Player player, Component text) {
        send(plugin, player, text, HOLD_MILLIS);
    }

    public static void send(Plugin plugin, Player player, Component text, long holdMillis) {
        player.setMetadata(KEY, new FixedMetadataValue(plugin, System.currentTimeMillis() + holdMillis));
        player.sendActionBar(text);
    }

    /** Whether any plugin's action bar message is still meant to show. */
    public static boolean busy(Player player) {
        long now = System.currentTimeMillis();
        for (var value : player.getMetadata(KEY)) if (value.asLong() > now) return true;
        return false;
    }

    /** Clears this plugin's message and gives the action bar back at once. */
    public static void clear(Plugin plugin, Player player) {
        player.removeMetadata(KEY, plugin);
        player.sendActionBar(Component.empty());
    }
}
