package net.ucucraft.auth.lobbyserver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerTickEvent;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.sound.SoundEvent;

/**
 * The compass's menu of game servers, with a single one of which it goes straight there, and the menu
 * of places to start from, which the proxy asks for before a player's first visit to a game server.
 */
final class ServerMenu {

    /** An open menu: the ids of the servers or starting places by slot. */
    private static final class Window extends Inventory {
        private final Map<Integer, String> ids;
        private final boolean starts;

        Window(Component title, Map<Integer, String> ids, boolean starts) {
            super(InventoryType.CHEST_3_ROW, title);
            this.ids = ids;
            this.starts = starts;
        }
    }

    private final Texts texts;
    private final Function<UUID, List<Map<String, Object>>> menu;
    private final BiConsumer<UUID, String> play;
    private final Supplier<List<Map<String, Object>>> places;
    private final BiConsumer<UUID, String> start;
    /** Players to show the starting places to once they are in the world. */
    private final Set<UUID> waiting = ConcurrentHashMap.newKeySet();

    ServerMenu(Texts texts, Function<UUID, List<Map<String, Object>>> menu, BiConsumer<UUID, String> play,
            Supplier<List<Map<String, Object>>> places, BiConsumer<UUID, String> start) {
        this.texts = texts;
        this.menu = menu;
        this.play = play;
        this.places = places;
        this.start = start;
    }

    void open(Player p) {
        List<Map<String, Object>> servers = menu.apply(p.getUuid());
        if (servers.size() < 2) {
            play.accept(p.getUuid(), "");
            return;
        }
        show(p, servers, false);
    }

    /** Shows the starting places now, or once the player is in the world. Any thread. */
    void offerStarts(UUID id) {
        waiting.add(id);
    }

    private void show(Player p, List<Map<String, Object>> entries, boolean starts) {
        int[] slots = MenuSlots.of(entries.size());
        Map<Integer, String> ids = new HashMap<>();
        for (int i = 0; i < slots.length; i++) ids.put(slots[i], String.valueOf(entries.get(i).get("id")));
        Window window = new Window(texts.of(starts ? "start-menu" : "menu"), Map.copyOf(ids), starts);
        for (int i = 0; i < slots.length; i++) window.setItemStack(slots[i], icon(entries.get(i), starts));
        p.openInventory(window);
    }

    private ItemStack icon(Map<String, Object> server, boolean start) {
        Material material = Material.fromKey(String.valueOf(server.get("icon")));
        boolean open = Boolean.TRUE.equals(server.get("open"));
        List<Component> lore = new ArrayList<>();
        if (server.get("lore") instanceof List<?> lines) for (Object line : lines) lore.add(Texts.line(line.toString()));
        if (!lore.isEmpty()) lore.add(Component.empty());
        lore.add(texts.item(start ? "start-go" : open ? "menu-go" : "menu-closed"));
        return ItemStack.of(material == null ? Material.COMPASS : material)
            .withCustomName(Texts.line(String.valueOf(server.get("title")))).withLore(lore)
            .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, open && !start);
    }

    void listen(EventNode<Event> events) {
        // A second in the world first: a menu sent with the spawn is lost behind the loading screen.
        events.addListener(PlayerTickEvent.class, e -> {
            Player p = e.getPlayer();
            if (p.getAliveTicks() >= 20 && waiting.remove(p.getUuid())) show(p, places.get(), true);
        });
        events.addListener(PlayerDisconnectEvent.class, e -> waiting.remove(e.getPlayer().getUuid()));
        events.addListener(InventoryPreClickEvent.class, e -> {
            Player p = e.getPlayer();
            if (!(p.getOpenInventory() instanceof Window window)) return;
            e.setCancelled(true);
            // Only clicks in the menu itself: the player's own slots have the same numbers.
            String server = e.getInventory() == window ? window.ids.get(e.getSlot()) : null;
            if (server == null) return;
            if (window.starts) {
                p.playSound(Sound.sound(SoundEvent.UI_BUTTON_CLICK, Sound.Source.MASTER, .6f, 1f));
                p.closeInventory();
                start.accept(p.getUuid(), server);
                return;
            }
            boolean open = menu.apply(p.getUuid()).stream().anyMatch(s -> server.equals(s.get("id")) && Boolean.TRUE.equals(s.get("open")));
            p.playSound(Sound.sound(open ? SoundEvent.UI_BUTTON_CLICK : SoundEvent.BLOCK_CHEST_LOCKED, Sound.Source.MASTER, .6f, 1f));
            if (open) p.closeInventory();
            // The proxy says no by itself when the server is closed.
            play.accept(p.getUuid(), server);
        });
    }
}
