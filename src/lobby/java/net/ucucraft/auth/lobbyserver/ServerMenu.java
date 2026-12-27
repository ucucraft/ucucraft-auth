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
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.inventory.InventoryCloseEvent;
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
        /** Closing it means staying where they were. */
        private boolean keep;

        Window(InventoryType type, Component title, Map<Integer, String> ids, boolean starts) {
            super(type, title);
            this.ids = ids;
            this.starts = starts;
        }
    }

    private final Texts texts;
    private final Function<UUID, List<Map<String, Object>>> menu;
    private final BiConsumer<UUID, String> play;
    private final Supplier<List<Map<String, Object>>> places;
    private final BiConsumer<UUID, String> start;
    private final Function<UUID, Boolean> mayKeep;
    /** The middle of the bottom row, under the map; and the middle of the bottom row of the menu without it. */
    private static final int KEEP_ON_MAP = 49, KEEP = 22;
    /** The id behind the button to stay. */
    private static final String STAY = "";
    /** Players to show the starting places to once they are in the world. */
    private final Set<UUID> waiting = ConcurrentHashMap.newKeySet();

    ServerMenu(Texts texts, Function<UUID, List<Map<String, Object>>> menu, BiConsumer<UUID, String> play,
            Supplier<List<Map<String, Object>>> places, BiConsumer<UUID, String> start, Function<UUID, Boolean> mayKeep) {
        this.mayKeep = mayKeep;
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
        show(p, servers);
    }

    /** Shows the starting places now, or once the player is in the world. Any thread. */
    void offerStarts(UUID id) {
        waiting.add(id);
    }

    /** The places to start from: on the map when they have slots there, in a row otherwise. */
    private void showStarts(Player p) {
        List<Map<String, Object>> entries = places.get();
        if (entries.isEmpty()) return;
        boolean map = entries.stream().allMatch(e -> e.get("slots") instanceof List<?> l && !l.isEmpty());
        boolean keep = Boolean.TRUE.equals(mayKeep.apply(p.getUuid()));
        Map<Integer, String> ids = new HashMap<>();
        Map<Integer, ItemStack> items = new HashMap<>();
        int[] row = MenuSlots.of(entries.size());
        for (int i = 0; i < (map ? entries.size() : row.length); i++) {
            Map<String, Object> entry = entries.get(i);
            ItemStack icon = icon(entry, true);
            List<?> slots = map ? (List<?>) entry.get("slots") : List.of(row[i]);
            for (int n = 0; n < slots.size(); n++) {
                int slot = ((Number) slots.get(n)).intValue();
                ids.put(slot, String.valueOf(entry.get("id")));
                // The rest of the region answers the same, with the picture showing through.
                items.put(slot, n == 0 ? icon : icon.with(DataComponents.ITEM_MODEL, "ucucraft:blank").with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, false));
            }
        }
        if (keep) {
            int slot = map ? KEEP_ON_MAP : KEEP;
            ids.put(slot, STAY);
            items.put(slot, ItemStack.of(Material.RECOVERY_COMPASS).withCustomName(texts.item("start-keep")).withLore(texts.item("start-keep-lore")));
        }
        Component title = texts.of("start-menu");
        if (map) title = Component.text().append(Component.text("\ue001\ue000\ue002", NamedTextColor.WHITE).font(MAP_FONT)).append(title).build();
        Window window = new Window(map ? InventoryType.CHEST_6_ROW : InventoryType.CHEST_3_ROW, title, Map.copyOf(ids), true);
        window.keep = keep;
        items.forEach(window::setItemStack);
        p.openInventory(window);
    }

    private static final Key MAP_FONT = Key.key("ucucraft", "start_map");

    private void show(Player p, List<Map<String, Object>> entries) {
        int[] slots = MenuSlots.of(entries.size());
        Map<Integer, String> ids = new HashMap<>();
        for (int i = 0; i < slots.length; i++) ids.put(slots[i], String.valueOf(entries.get(i).get("id")));
        Window window = new Window(InventoryType.CHEST_3_ROW, texts.of("menu"), Map.copyOf(ids), false);
        for (int i = 0; i < slots.length; i++) window.setItemStack(slots[i], icon(entries.get(i), false));
        p.openInventory(window);
    }

    private ItemStack icon(Map<String, Object> server, boolean start) {
        Material material = Material.fromKey(String.valueOf(server.get("icon")));
        boolean open = Boolean.TRUE.equals(server.get("open"));
        List<Component> lore = new ArrayList<>();
        if (server.get("lore") instanceof List<?> lines) for (Object line : lines) lore.add(Texts.line(line.toString()));
        if (!lore.isEmpty()) lore.add(Component.empty());
        boolean recommended = start && Boolean.TRUE.equals(server.get("recommended"));
        if (recommended) lore.addFirst(texts.item("start-recommended"));
        lore.add(texts.item(start ? "start-go" : open ? "menu-go" : "menu-closed"));
        return ItemStack.of(material == null ? Material.COMPASS : material)
            .withCustomName(Texts.line(String.valueOf(server.get("title")))).withLore(lore)
            .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, start ? recommended : open);
    }

    void listen(EventNode<Event> events) {
        // A second in the world first: a menu sent with the spawn is lost behind the loading screen.
        events.addListener(PlayerTickEvent.class, e -> {
            Player p = e.getPlayer();
            if (p.getAliveTicks() >= 20 && waiting.remove(p.getUuid())) showStarts(p);
        });
        events.addListener(PlayerDisconnectEvent.class, e -> waiting.remove(e.getPlayer().getUuid()));
        // Only the client's own closing: leaving the lobby closes menus too.
        events.addListener(InventoryCloseEvent.class, e -> {
            if (!(e.getInventory() instanceof Window window) || !window.keep || !e.isFromClient()) return;
            window.keep = false;
            start.accept(e.getPlayer().getUuid(), STAY);
        });
        events.addListener(InventoryPreClickEvent.class, e -> {
            Player p = e.getPlayer();
            if (!(p.getOpenInventory() instanceof Window window)) return;
            e.setCancelled(true);
            // Only clicks in the menu itself: the player's own slots have the same numbers.
            String server = e.getInventory() == window ? window.ids.get(e.getSlot()) : null;
            if (server == null) return;
            if (window.starts) {
                window.keep = false;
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
