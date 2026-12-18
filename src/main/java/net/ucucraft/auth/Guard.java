package net.ucucraft.auth;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.Locale;
import java.util.Set;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;

/** Keeps a player who has not logged in yet from doing anything but log in. */
final class Guard implements Listener {
    /** Commands open before login. /auth itself narrows to the login subcommands. */
    static final Set<String> OPEN = Set.of("login", "l", "register", "reg", "auth");
    private final AuthPlugin plugin;

    Guard(AuthPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean held(Object who) {
        return who instanceof Player p && plugin.waiting(p.getUniqueId());
    }

    private void stop(Player p, Cancellable event) {
        if (!plugin.waiting(p.getUniqueId())) return;
        event.setCancelled(true);
    }

    static String label(String message) {
        String m = message.startsWith("/") ? message.substring(1) : message;
        int space = m.indexOf(' ');
        String label = (space < 0 ? m : m.substring(0, space)).toLowerCase(Locale.ROOT);
        return label.startsWith("ucucraftauth:") ? label.substring("ucucraftauth:".length()) : label;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onCommand(PlayerCommandPreprocessEvent e) {
        if (!plugin.waiting(e.getPlayer().getUniqueId()) || OPEN.contains(label(e.getMessage()))) return;
        e.setCancelled(true);
        plugin.remind(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onChat(AsyncChatEvent e) {
        if (!plugin.waiting(e.getPlayer().getUniqueId())) return;
        e.setCancelled(true);
        plugin.remindLater(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onMove(PlayerMoveEvent e) {
        if (!plugin.waiting(e.getPlayer().getUniqueId())) return;
        var from = e.getFrom();
        var to = e.getTo();
        // Looking around is fine; walking is not.
        if (from.getX() != to.getX() || from.getZ() != to.getZ() || to.getY() > from.getY()) {
            var back = from.clone();
            back.setYaw(to.getYaw());
            back.setPitch(to.getPitch());
            e.setTo(back);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST) void onInteract(PlayerInteractEvent e) { stop(e.getPlayer(), e); }
    @EventHandler(priority = EventPriority.LOWEST) void onInteractEntity(PlayerInteractEntityEvent e) { stop(e.getPlayer(), e); }
    @EventHandler(priority = EventPriority.LOWEST) void onBreak(BlockBreakEvent e) { stop(e.getPlayer(), e); }
    @EventHandler(priority = EventPriority.LOWEST) void onPlace(BlockPlaceEvent e) { stop(e.getPlayer(), e); }
    @EventHandler(priority = EventPriority.LOWEST) void onDrop(PlayerDropItemEvent e) { stop(e.getPlayer(), e); }
    @EventHandler(priority = EventPriority.LOWEST) void onSwap(PlayerSwapHandItemsEvent e) { stop(e.getPlayer(), e); }

    @EventHandler(priority = EventPriority.LOWEST)
    void onPickup(EntityPickupItemEvent e) {
        if (held(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onOpen(InventoryOpenEvent e) {
        if (held(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onClick(InventoryClickEvent e) {
        if (held(e.getWhoClicked())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onDamage(EntityDamageEvent e) {
        if (held(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onAttack(EntityDamageByEntityEvent e) {
        if (held(e.getDamager())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onTarget(EntityTargetLivingEntityEvent e) {
        if (held(e.getTarget())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onHunger(FoodLevelChangeEvent e) {
        if (held(e.getEntity())) e.setCancelled(true);
    }
}
