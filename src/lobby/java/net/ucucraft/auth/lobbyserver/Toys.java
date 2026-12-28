package net.ucucraft.auth.lobbyserver;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.item.ItemDropEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.event.player.PlayerStabEvent;
import net.minestom.server.event.player.PlayerTickEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import net.minestom.server.event.trait.PlayerEvent;
import net.minestom.server.event.Event;
import net.minestom.server.inventory.PlayerInventory;
import net.minestom.server.inventory.click.Click;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.EnchantmentList;
import net.minestom.server.item.enchant.Enchantment;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.sound.SoundEvent;
import net.minestom.server.utils.inventory.PlayerInventoryUtils;

/** What everyone holds in the hub: a lunge spear, wind charges that never run out, and the compass to the game. */
final class Toys {

    private static final int SPEAR = 0, WIND = 1, COMPASS = 8;
    private static final int LUNGE = 3;
    /** Vanilla's lunge: 0.458 blocks a tick for each level, along the ground. */
    private static final double LUNGE_PUSH = 0.458 * LUNGE;
    private static final long WIND_MILLIS = 450, COMPASS_MILLIS = 1000;
    private static final List<SoundEvent> LUNGE_SOUNDS = List.of(SoundEvent.ITEM_SPEAR_LUNGE_1, SoundEvent.ITEM_SPEAR_LUNGE_2, SoundEvent.ITEM_SPEAR_LUNGE_3);

    /**
     * The attack charge as vanilla keeps it: it grows every tick and starts over after a stab or once
     * a tick ends with another item in hand. How long it takes comes from the item held when the last
     * tick ended, so swapping to the spear and stabbing within one tick uses the quick charge of the
     * item before (attribute swapping).
     */
    private static final class Charge {
        /** Ticks to charge: 20 / attack speed, 4 for a hand and 4 - 3.13 for the netherite spear. */
        private static final double HAND = 5, SPEAR = 20 / (4 - 3.13043475151062);
        /** Vanilla lets a stab come this many ticks early. */
        private static final int EARLY = 5;
        private int ticks;
        private Material held = Material.AIR;

        synchronized void tick(Material now) {
            ticks++;
            if (now != held) ticks = 0;
            held = now;
        }

        synchronized boolean stab() {
            if (ticks + EARLY < (held == Material.NETHERITE_SPEAR ? SPEAR : HAND)) return false;
            ticks = 0;
            return true;
        }
    }

    private final Map<UUID, Charge> charges = new ConcurrentHashMap<>();
    /** Each player's own slots for the items, until the proxy restarts. */
    private final Map<UUID, Map<Material, Integer>> layouts = new ConcurrentHashMap<>();
    private final ItemStack spear, wind, compass;
    private final Motion motion;
    private final Parkour parkour;
    private final Predicate<Player> busy;
    /** Whether the first one's wind moves the second, and what to do when it did. */
    private final BiPredicate<Player, Player> reaches;
    private final BiConsumer<Player, Player> pushed;
    /** What the compass does. */
    private final Consumer<Player> play;
    /** When each player may use each toy again, by "slot uuid". */
    private final Map<String, Long> ready = new ConcurrentHashMap<>();

    /** busy players hold other things, which these leave alone; their wind charges work as reaches says. */
    Toys(Texts texts, Motion motion, Parkour parkour, Predicate<Player> busy, BiPredicate<Player, Player> reaches,
         BiConsumer<Player, Player> pushed, Consumer<Player> play) {
        this.busy = busy;
        this.reaches = reaches;
        this.pushed = pushed;
        this.motion = motion;
        this.parkour = parkour;
        this.play = play;
        spear = ItemStack.of(Material.NETHERITE_SPEAR).withCustomName(texts.item("spear")).withLore(texts.item("spear-lore"))
            .with(DataComponents.UNBREAKABLE).with(DataComponents.ENCHANTMENTS, new EnchantmentList(Enchantment.LUNGE, LUNGE));
        wind = ItemStack.of(Material.WIND_CHARGE, 64).withCustomName(texts.item("wind")).withLore(texts.item("wind-lore"));
        compass = ItemStack.of(Material.COMPASS).withCustomName(texts.item("compass")).withLore(texts.item("compass-lore"))
            .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
    }

    void give(Player p) {
        p.getInventory().clear();
        Map<Material, Integer> layout = layouts.getOrDefault(p.getUuid(), Map.of());
        for (ItemStack item : kit().values()) {
            Integer slot = layout.get(item.material());
            if (slot != null) p.getInventory().setItemStack(slot, item);
        }
        restore(p);
    }

    /** The items by the slot they start in. */
    private Map<Integer, ItemStack> kit() {
        return Map.of(SPEAR, spear, WIND, wind, COMPASS, compass);
    }

    /** Where this item lies, or -1. Crafting and armour slots don't count. */
    private static int find(PlayerInventory inventory, Material material) {
        for (int slot = 0; slot < PlayerInventoryUtils.CRAFT_RESULT; slot++)
            if (inventory.getItemStack(slot).material() == material) return slot;
        int offhand = PlayerInventoryUtils.OFFHAND_SLOT;
        return inventory.getItemStack(offhand).material() == material ? offhand : -1;
    }

    /** Remembers how the player arranged the items, for the next time they get them. */
    void remember(Player p) {
        putBack(p);
        Map<Material, Integer> layout = new HashMap<>();
        for (ItemStack item : kit().values()) {
            int slot = find(p.getInventory(), item.material());
            if (slot >= 0) layout.put(item.material(), slot);
        }
        layouts.put(p.getUuid(), layout);
    }

    /** Closing the inventory puts what the cursor holds back into it, as in vanilla; Minestom leaves it there. */
    private static void putBack(Player p) {
        PlayerInventory inventory = p.getInventory();
        ItemStack held = inventory.getCursorItem();
        int free = find(inventory, Material.AIR);
        if (held.isAir() || free < 0) return;
        inventory.setCursorItem(ItemStack.AIR);
        inventory.setItemStack(free, held);
    }

    /** Puts every item the player doesn't have in its first slot, or a free one: the start, or an item lost on the way. */
    private void restore(Player p) {
        PlayerInventory inventory = p.getInventory();
        kit().forEach((slot, item) -> {
            if (inventory.getCursorItem().material() == item.material() || find(inventory, item.material()) >= 0) return;
            int free = slot;
            if (!inventory.getItemStack(free).isAir()) free = find(inventory, Material.AIR);
            if (free >= 0) inventory.setItemStack(free, item);
        });
    }

    /** Items may move about the inventory, hotbar and offhand, but not into crafting or armour slots or out. */
    private static boolean allowed(InventoryPreClickEvent e) {
        List<Integer> slots = e.getClick() instanceof Click.Drag drag ? drag.slots() : List.of(e.getSlot());
        return !(e.getClick() instanceof Click.DropSlot) && !(e.getClick() instanceof Click.DropCursor)
            && slots.stream().noneMatch(s -> s >= PlayerInventoryUtils.CRAFT_RESULT && s < PlayerInventoryUtils.OFFHAND_SLOT);
    }

    void listen(EventNode<Event> events) {
        events.addListener(InventoryPreClickEvent.class, e -> {
            if (!allowed(e)) e.setCancelled(true);
        });
        events.addListener(PlayerPacketEvent.class, e -> {
            if (e.getPacket() instanceof ClientCloseWindowPacket) putBack(e.getPlayer());
        });
        events.addListener(ItemDropEvent.class, e -> e.setCancelled(true));
        events.addListener(PlayerUseItemEvent.class, e -> {
            Material m = e.getItemStack().material();
            if (m == Material.COMPASS) {
                e.setCancelled(true);
                if (ready(e, COMPASS, COMPASS_MILLIS)) play.accept(e.getPlayer());
            } else if (m == Material.WIND_CHARGE) {
                e.setCancelled(true);
                if (ready(e, WIND, WIND_MILLIS)) blow(e.getPlayer());
                // The client has already taken one away.
                int slot = e.getHand() == PlayerHand.OFF ? PlayerInventoryUtils.OFFHAND_SLOT : e.getPlayer().getHeldSlot();
                e.getPlayer().getInventory().sendSlotRefresh(slot, e.getItemStack());
            }
        });
        events.addListener(PlayerStabEvent.class, e -> {
            if (e.getItemStack().material() == Material.NETHERITE_SPEAR && charge(e.getPlayer()).stab()) lunge(e.getPlayer());
        });
        events.addListener(PlayerTickEvent.class, e -> {
            Player p = e.getPlayer();
            charge(p).tick(p.getItemInMainHand().material());
            if (p.getAliveTicks() % 20 == 0 && !busy.test(p)) restore(p);
        });
        events.addListener(PlayerDisconnectEvent.class, e -> {
            if (!busy.test(e.getPlayer())) remember(e.getPlayer());
            charges.remove(e.getPlayer().getUuid());
            for (int slot : new int[] {WIND, COMPASS}) ready.remove(slot + " " + e.getPlayer().getUuid());
            motion.forget(e.getPlayer());
        });
    }

    private Charge charge(Player p) {
        return charges.computeIfAbsent(p.getUuid(), id -> new Charge());
    }

    private boolean ready(PlayerEvent e, int slot, long wait) {
        long now = System.currentTimeMillis();
        String key = slot + " " + e.getPlayer().getUuid();
        if (now < ready.getOrDefault(key, 0L)) return false;
        ready.put(key, now + wait);
        return true;
    }

    private void blow(Player p) {
        parkour.usedToy(p);
        Pos eye = p.getPosition().add(0, p.getEyeHeight(), 0);
        new WindCharge(p, motion, o -> !reaches.test(p, o), o -> pushed.accept(p, o)).setInstance(p.getInstance(), eye);
        p.getInstance().playSound(Sound.sound(SoundEvent.ENTITY_WIND_CHARGE_THROW, Sound.Source.PLAYER, 0.5f, 0.5f), p.getPosition());
    }

    private void lunge(Player p) {
        parkour.usedToy(p);
        Vec look = p.getPosition().direction();
        motion.push(p, new Vec(look.x() * LUNGE_PUSH, 0, look.z() * LUNGE_PUSH));
        SoundEvent sound = LUNGE_SOUNDS.get(ThreadLocalRandom.current().nextInt(LUNGE_SOUNDS.size()));
        p.getInstance().playSound(Sound.sound(sound, Sound.Source.PLAYER, 1f, 1f), p.getPosition());
    }
}
