package net.ucucraft.auth.lobbyserver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.sound.SoundEvent;

/** The compass's menu of game servers. With a single one the compass goes straight there. */
final class ServerMenu {

    /** An open menu: the servers by slot. */
    private static final class Window extends Inventory {
        private final Map<Integer, String> servers;

        Window(Component title, Map<Integer, String> servers) {
            super(InventoryType.CHEST_3_ROW, title);
            this.servers = servers;
        }
    }

    private final Texts texts;
    private final Function<UUID, List<Map<String, Object>>> menu;
    private final BiConsumer<UUID, String> play;

    ServerMenu(Texts texts, Function<UUID, List<Map<String, Object>>> menu, BiConsumer<UUID, String> play) {
        this.texts = texts;
        this.menu = menu;
        this.play = play;
    }

    void open(Player p) {
        List<Map<String, Object>> servers = menu.apply(p.getUuid());
        if (servers.size() < 2) {
            play.accept(p.getUuid(), "");
            return;
        }
        int[] slots = MenuSlots.of(servers.size());
        Map<Integer, String> ids = new HashMap<>();
        for (int i = 0; i < slots.length; i++) ids.put(slots[i], String.valueOf(servers.get(i).get("id")));
        Window window = new Window(texts.of("menu"), Map.copyOf(ids));
        for (int i = 0; i < slots.length; i++) window.setItemStack(slots[i], icon(servers.get(i)));
        p.openInventory(window);
    }

    private ItemStack icon(Map<String, Object> server) {
        Material material = Material.fromKey(String.valueOf(server.get("icon")));
        boolean open = Boolean.TRUE.equals(server.get("open"));
        List<Component> lore = new ArrayList<>();
        if (server.get("lore") instanceof List<?> lines) for (Object line : lines) lore.add(Texts.line(line.toString()));
        if (!lore.isEmpty()) lore.add(Component.empty());
        lore.add(texts.item(open ? "menu-go" : "menu-closed"));
        return ItemStack.of(material == null ? Material.COMPASS : material)
            .withCustomName(Texts.line(String.valueOf(server.get("title")))).withLore(lore)
            .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, open);
    }

    void listen(EventNode<Event> events) {
        events.addListener(InventoryPreClickEvent.class, e -> {
            Player p = e.getPlayer();
            if (!(p.getOpenInventory() instanceof Window window)) return;
            e.setCancelled(true);
            // Only clicks in the menu itself: the player's own slots have the same numbers.
            String server = e.getInventory() == window ? window.servers.get(e.getSlot()) : null;
            if (server == null) return;
            boolean open = menu.apply(p.getUuid()).stream().anyMatch(s -> server.equals(s.get("id")) && Boolean.TRUE.equals(s.get("open")));
            p.playSound(Sound.sound(open ? SoundEvent.UI_BUTTON_CLICK : SoundEvent.BLOCK_CHEST_LOCKED, Sound.Source.MASTER, .6f, 1f));
            if (open) p.closeInventory();
            // The proxy says no by itself when the server is closed.
            play.accept(p.getUuid(), server);
        });
    }
}
