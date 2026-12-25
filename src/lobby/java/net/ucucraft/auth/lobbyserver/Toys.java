package net.ucucraft.auth.lobbyserver;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.item.ItemDropEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerStabEvent;
import net.minestom.server.event.player.PlayerSwapItemEvent;
import net.minestom.server.event.player.PlayerTickEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import net.minestom.server.event.trait.PlayerEvent;
import net.minestom.server.event.Event;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.EnchantmentList;
import net.minestom.server.item.enchant.Enchantment;
import net.minestom.server.sound.SoundEvent;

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
    private final ItemStack spear, wind, compass;
    private final Motion motion;
    private final Parkour parkour;
    private final Consumer<UUID> play;
    /** When each player may use each toy again, by "slot uuid". */
    private final Map<String, Long> ready = new ConcurrentHashMap<>();

    Toys(Texts texts, Motion motion, Parkour parkour, Consumer<UUID> play) {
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
        p.getInventory().setItemStack(SPEAR, spear);
        p.getInventory().setItemStack(WIND, wind);
        p.getInventory().setItemStack(COMPASS, compass);
    }

    void listen(EventNode<Event> events) {
        events.addListener(InventoryPreClickEvent.class, e -> e.setCancelled(true));
        events.addListener(ItemDropEvent.class, e -> e.setCancelled(true));
        events.addListener(PlayerSwapItemEvent.class, e -> e.setCancelled(true));
        events.addListener(PlayerUseItemEvent.class, e -> {
            Material m = e.getItemStack().material();
            if (m == Material.COMPASS) {
                e.setCancelled(true);
                if (ready(e, COMPASS, COMPASS_MILLIS)) play.accept(e.getPlayer().getUuid());
            } else if (m == Material.WIND_CHARGE) {
                e.setCancelled(true);
                if (ready(e, WIND, WIND_MILLIS)) blow(e.getPlayer());
                // The client has already taken one away.
                e.getPlayer().getInventory().sendSlotRefresh(WIND, wind);
            }
        });
        events.addListener(PlayerStabEvent.class, e -> {
            if (e.getItemStack().material() == Material.NETHERITE_SPEAR && charge(e.getPlayer()).stab()) lunge(e.getPlayer());
        });
        events.addListener(PlayerTickEvent.class, e -> charge(e.getPlayer()).tick(e.getPlayer().getItemInMainHand().material()));
        events.addListener(PlayerDisconnectEvent.class, e -> {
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
        new WindCharge(p, motion).setInstance(p.getInstance(), eye);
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
