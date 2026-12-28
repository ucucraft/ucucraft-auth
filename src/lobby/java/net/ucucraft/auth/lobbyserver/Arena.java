package net.ucucraft.auth.lobbyserver;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.entity.damage.Damage;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.entity.EntityAttackEvent;
import net.minestom.server.event.item.PlayerCancelItemUseEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerHandAnimationEvent;
import net.minestom.server.event.player.PlayerTickEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.inventory.PlayerInventory;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.play.CollectItemPacket;
import net.minestom.server.network.packet.server.play.EntityAnimationPacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.network.packet.server.play.SetCooldownPacket;
import net.minestom.server.particle.Particle;
import net.minestom.server.sound.SoundEvent;
import net.minestom.server.utils.inventory.PlayerInventoryUtils;

/**
 * Everyone against everyone on a large island of ice, with the usual axe kit: plain diamond armour,
 * sword and axe, a shield, a bow, a crossbow and eight arrows. Stepping on the plate by the plaza, or
 * landing on the island, puts a player in; only the feather or leaving the lobby gets them out.
 * Whoever loses starts again at once. Vanilla's rules ({@link AxeRules}), since Minestom has none;
 * whoever is pushed off the edge counts for the last one who hit them.
 */
final class Arena {

    /** Its name in the records and the texts. */
    static final String ID = "axe";
    private static final int PROTECTED_TICKS = 40, CREDIT_TICKS = 200;
    /** This far below the floor counts as fallen. */
    private static final int FALL = 7;
    private static final String SHIELD = "minecraft:shield";

    private static final class Fighter {
        long swung, hurt = -1000, protectedUntil;
        /** When hitBy last hit them. */
        long credit = -1000;
        /** No shield before this tick. */
        long shieldAt;
        double lastDamage;
        Player hitBy;
        boolean falling;
        int streak;
        /** What was in the hand when the last tick ended: as in vanilla, a hit in the tick of a swap still has its strength. */
        Material held = Material.AIR;
    }

    private final HubPlan.Arena plan;
    private final Texts texts;
    private final Records records;
    private final Boards boards;
    private final Pos exit;
    private final Consumer<Player> enters, leaves;
    private final Map<Player, Fighter> fighters = new ConcurrentHashMap<>();
    /** The kit by the slot each item starts in. */
    private final Map<Integer, ItemStack> kit = new LinkedHashMap<>();
    /** Each player's own slots for the kit, until the proxy restarts. */
    private final Map<UUID, Map<Material, Integer>> layouts = new ConcurrentHashMap<>();

    /** enters is told before a player gets the kit, leaves after they have given it back. */
    Arena(HubPlan.Arena plan, Texts texts, Records records, Boards boards, Consumer<Player> enters, Consumer<Player> leaves) {
        this.plan = plan;
        this.texts = texts;
        this.records = records;
        this.boards = boards;
        HubPlan.Cell out = plan.exit();
        this.exit = new Pos(out.x() + 0.5, out.y(), out.z() + 0.5, 180, 0);
        this.enters = enters;
        this.leaves = leaves;
        kit.put(0, ItemStack.of(Material.DIAMOND_SWORD));
        kit.put(1, ItemStack.of(Material.DIAMOND_AXE));
        kit.put(2, ItemStack.of(Material.BOW));
        kit.put(3, ItemStack.of(Material.CROSSBOW));
        kit.put(4, ItemStack.of(Material.ARROW, AxeRules.ARROWS));
        kit.put(8, ItemStack.of(Material.FEATHER).withCustomName(texts.item("arena-leave")).withLore(texts.item("arena-leave-lore")));
        kit.put(PlayerInventoryUtils.OFFHAND_SLOT, ItemStack.of(Material.SHIELD));
    }

    boolean in(Player p) {
        return fighters.containsKey(p);
    }

    /** Whether the arena has dealt with this move, and the hub should not. */
    boolean moved(Player p, Pos to, boolean onGround) {
        Fighter f = fighters.get(p);
        if (f == null) {
            if (!onGround || !plan.entry().holds(to.x(), to.y(), to.z()) && !plan.holds(to.x(), to.y(), to.z())) return false;
            enter(p);
            return true;
        }
        f.falling = !onGround && to.y() < p.getPosition().y();
        if (to.y() < HubPlan.TOP - FALL || onGround && plan.outside(to.x(), to.z())) beaten(p, f, true);
        return true;
    }

    private void enter(Player p) {
        enters.accept(p);
        Fighter f = new Fighter();
        fighters.put(p, f);
        p.getInventory().clear();
        p.setHeldItemSlot((byte) 0);
        start(p, f);
        p.sendMessage(texts.of(fighters.size() == 1 ? "arena-alone" : "axe-start"));
    }

    // ------------------------------------------------------------------ the kit

    /** The whole kit anew, each item where the player last had it. */
    private void give(Player p) {
        remember(p);
        PlayerInventory inventory = p.getInventory();
        inventory.clear();
        Map<Material, Integer> layout = layouts.getOrDefault(p.getUuid(), Map.of());
        // First what has a place of its own, then the rest around it.
        for (ItemStack item : kit.values()) {
            Integer slot = layout.get(item.material());
            if (slot != null && inventory.getItemStack(slot).isAir()) inventory.setItemStack(slot, item);
        }
        kit.forEach((slot, item) -> {
            if (Toys.find(inventory, item.material()) >= 0) return;
            int free = inventory.getItemStack(slot).isAir() ? slot : Toys.find(inventory, Material.AIR);
            inventory.setItemStack(free, item);
        });
        p.setEquipment(EquipmentSlot.HELMET, ItemStack.of(Material.DIAMOND_HELMET));
        p.setEquipment(EquipmentSlot.CHESTPLATE, ItemStack.of(Material.DIAMOND_CHESTPLATE));
        p.setEquipment(EquipmentSlot.LEGGINGS, ItemStack.of(Material.DIAMOND_LEGGINGS));
        p.setEquipment(EquipmentSlot.BOOTS, ItemStack.of(Material.DIAMOND_BOOTS));
    }

    /** Where the player keeps each item; what they have none of keeps the place it had. */
    private void remember(Player p) {
        Map<Material, Integer> layout = new HashMap<>(layouts.getOrDefault(p.getUuid(), Map.of()));
        for (ItemStack item : kit.values()) {
            int slot = Toys.find(p.getInventory(), item.material());
            if (slot >= 0) layout.put(item.material(), slot);
        }
        layouts.put(p.getUuid(), layout);
    }

    private static int arrows(Player p) {
        int slot = Toys.find(p.getInventory(), Material.ARROW);
        return slot < 0 ? 0 : p.getInventory().getItemStack(slot).amount();
    }

    private void setArrows(Player p, int amount) {
        PlayerInventory inventory = p.getInventory();
        int slot = Toys.find(inventory, Material.ARROW);
        if (slot < 0) {
            slot = layouts.getOrDefault(p.getUuid(), Map.of()).getOrDefault(Material.ARROW, 4);
            if (!inventory.getItemStack(slot).isAir()) slot = Toys.find(inventory, Material.AIR);
        } else if (amount == 0) {
            remember(p);
        }
        if (slot >= 0) inventory.setItemStack(slot, amount == 0 ? ItemStack.AIR : ItemStack.of(Material.ARROW, amount));
    }

    // ------------------------------------------------------------------ in and out

    /** Puts the player where the others are farthest, healed, with the whole kit and safe for a moment. */
    private void start(Player p, Fighter f) {
        List<Pos> others = fighters.keySet().stream().filter(o -> o != p).map(Player::getPosition).toList();
        Pos middle = new Pos(plan.x() + 0.5, HubPlan.TOP + 1, plan.z() + 0.5);
        Pos at = plan.starts().stream().map(c -> new Pos(c.x() + 0.5, c.y(), c.z() + 0.5))
            .max(Comparator.comparingDouble(s -> others.stream().mapToDouble(s::distanceSquared).min().orElse(Math.random()))).orElseThrow();
        f.hitBy = null;
        f.falling = false;
        f.lastDamage = 0;
        f.hurt = -1000;
        f.swung = p.getAliveTicks();
        f.protectedUntil = p.getAliveTicks() + PROTECTED_TICKS;
        lower(p);
        if (f.shieldAt != 0) p.sendPacket(new SetCooldownPacket(SHIELD, 0));
        f.shieldAt = 0;
        give(p);
        p.setGlowing(true);
        p.heal();
        p.setLevel(f.streak);
        p.setVelocity(Vec.ZERO);
        p.teleport(at.withLookAt(middle));
    }

    private void leave(Player p) {
        Fighter f = fighters.remove(p);
        if (f == null) return;
        remember(p);
        lower(p);
        if (f.shieldAt != 0) p.sendPacket(new SetCooldownPacket(SHIELD, 0));
        p.getInventory().clear();
        p.setGlowing(false);
        p.heal();
        p.setLevel(0);
        p.setVelocity(Vec.ZERO);
        p.teleport(exit);
        leaves.accept(p);
    }

    void listen(EventNode<Event> events) {
        events.addListener(EntityAttackEvent.class, e -> {
            if (e.getEntity() instanceof Player a && e.getTarget() instanceof Player b) hit(a, b);
        });
        // The client sends the hit before the swing, so the hit still sees the charge.
        events.addListener(PlayerHandAnimationEvent.class, e -> {
            Fighter f = fighters.get(e.getPlayer());
            if (f != null) f.swung = e.getPlayer().getAliveTicks();
        });
        events.addListener(PlayerUseItemEvent.class, this::use);
        events.addListener(PlayerCancelItemUseEvent.class, e -> released(e.getPlayer(), e.getItemStack().material(), e.getHand(), e.getUseDuration()));
        events.addListener(PlayerTickEvent.class, e -> tick(e.getPlayer()));
        events.addListener(PlayerDisconnectEvent.class, e -> giveUp(e.getPlayer(), false));
    }

    /** Leaving in the middle of a fight gives the point to the other one. */
    private void giveUp(Player p, boolean stays) {
        Fighter f = fighters.get(p);
        if (f == null) return;
        Player by = credited(p, f);
        if (by != null) score(by, p, "arena-fled");
        if (stays) leave(p);
        else fighters.remove(p);
    }

    private void tick(Player p) {
        Fighter f = fighters.get(p);
        if (f == null) return;
        long now = p.getAliveTicks();
        Material held = p.getItemInMainHand().material();
        if (held != f.held) f.swung = now;
        f.held = held;
        if (f.protectedUntil != 0 && now >= f.protectedUntil) unprotect(p, f);
        if (now % AxeRules.HEAL_TICKS == 0 && p.getHealth() < 20) p.setHealth(Math.min(20, p.getHealth() + 1));
    }

    private static void unprotect(Player p, Fighter f) {
        f.protectedUntil = 0;
        p.setGlowing(false);
    }

    // ------------------------------------------------------------------ bow, crossbow and shield

    private void use(PlayerUseItemEvent e) {
        Player p = e.getPlayer();
        Fighter f = fighters.get(p);
        if (f == null) return;
        Material item = e.getItemStack().material();
        if (item == Material.FEATHER) {
            giveUp(p, true);
        } else if (item == Material.SHIELD) {
            if (p.getAliveTicks() < f.shieldAt) e.setItemUseTime(0);
        } else if (item == Material.BOW) {
            if (arrows(p) == 0) e.setItemUseTime(0);
        } else if (item == Material.CROSSBOW) {
            List<ItemStack> loaded = e.getItemStack().get(DataComponents.CHARGED_PROJECTILES);
            if (loaded != null && !loaded.isEmpty()) {
                e.setItemUseTime(0);
                p.setItemInHand(e.getHand(), ItemStack.of(Material.CROSSBOW));
                shoot(p, f, AxeRules.CROSSBOW, true, SoundEvent.ITEM_CROSSBOW_SHOOT);
            } else if (arrows(p) == 0) {
                e.setItemUseTime(0);
            }
        }
    }

    private void released(Player p, Material item, PlayerHand hand, long ticks) {
        Fighter f = fighters.get(p);
        if (f == null || arrows(p) == 0) return;
        if (item == Material.BOW) {
            double draw = AxeRules.draw(ticks);
            if (draw < 0.1) return;
            setArrows(p, arrows(p) - 1);
            shoot(p, f, draw * AxeRules.BOW, draw >= 1, SoundEvent.ENTITY_ARROW_SHOOT);
        } else if (item == Material.CROSSBOW && ticks >= AxeRules.LOAD_TICKS) {
            setArrows(p, arrows(p) - 1);
            p.setItemInHand(hand, ItemStack.of(Material.CROSSBOW).with(DataComponents.CHARGED_PROJECTILES, List.of(ItemStack.of(Material.ARROW))));
            sound(p, SoundEvent.ITEM_CROSSBOW_LOADING_END);
        }
    }

    private void shoot(Player p, Fighter f, double power, boolean critical, SoundEvent sound) {
        if (f.protectedUntil != 0) unprotect(p, f);
        new Arrow(p, this, power, critical).shoot();
        sound(p, sound);
    }

    /** The fighter an arrow at this place touches: vanilla's box with 0.3 more around it. */
    Player target(Player shooter, Pos at) {
        for (Player p : fighters.keySet()) {
            Pos o = p.getPosition();
            if (p != shooter && Math.abs(at.x() - o.x()) < 0.6 && Math.abs(at.z() - o.z()) < 0.6 && at.y() > o.y() - 0.3 && at.y() < o.y() + 2.1) return p;
        }
        return null;
    }

    /** Whether the arrow went in; else it falls down. */
    boolean shot(Player by, Player p, Vec way, double damage) {
        Fighter to = fighters.get(p);
        if (to == null || !in(by) || to.protectedUntil != 0) return false;
        if (blocks(p, to, -way.x(), -way.z())) {
            blocked(p, to, false);
            return false;
        }
        if (!strike(by, p, to, damage, false, way)) return false;
        sound(p, SoundEvent.ENTITY_ARROW_HIT);
        by.playSound(Sound.sound(SoundEvent.ENTITY_ARROW_HIT_PLAYER, Sound.Source.PLAYER, 0.2f, 0.45f));
        return true;
    }

    void landed(Pos at) {
        for (Player p : fighters.keySet()) p.playSound(Sound.sound(SoundEvent.ENTITY_ARROW_HIT, Sound.Source.PLAYER, 1f, 1.2f), at);
    }

    /** Whether a fighter beside the arrow took it. Nobody holds more than the kit has. */
    boolean pickUp(Arrow arrow) {
        Pos at = arrow.getPosition();
        for (Player p : fighters.keySet()) {
            Pos o = p.getPosition();
            if (Math.abs(at.x() - o.x()) > 1.55 || Math.abs(at.z() - o.z()) > 1.55 || at.y() < o.y() - 1 || at.y() > o.y() + 2.3) continue;
            int have = arrows(p);
            if (have >= AxeRules.ARROWS) continue;
            setArrows(p, have + 1);
            p.sendPacketToViewersAndSelf(new CollectItemPacket(arrow.getEntityId(), p.getEntityId(), 1));
            sound(p, SoundEvent.ENTITY_ITEM_PICKUP);
            return true;
        }
        return false;
    }

    /** Whether the raised shield is between the player and what comes from this direction. */
    private static boolean blocks(Player p, Fighter f, double dx, double dz) {
        PlayerHand hand = p.getItemUseHand();
        return hand != null && p.getItemInHand(hand).material() == Material.SHIELD && p.getAliveTicks() >= f.shieldAt
            && p.getCurrentItemUseTime() >= AxeRules.RAISE_TICKS && AxeRules.faces(p.getPosition().yaw(), dx, dz);
    }

    /** The shield took it all. An axe puts the shield out of use for a while, and the next hit counts in full. */
    private static void blocked(Player p, Fighter f, boolean axe) {
        long now = p.getAliveTicks();
        if (now - f.hurt >= AxeRules.HURT_TICKS) {
            f.hurt = now;
            f.lastDamage = 0;
        }
        sound(p, SoundEvent.ITEM_SHIELD_BLOCK);
        if (!axe) return;
        f.shieldAt = now + AxeRules.DISABLED_TICKS;
        lower(p);
        p.sendPacket(new SetCooldownPacket(SHIELD, AxeRules.DISABLED_TICKS));
        sound(p, SoundEvent.ITEM_SHIELD_BREAK);
    }

    /** Stops using whatever the player is using. */
    private static void lower(Player p) {
        PlayerHand hand = p.getItemUseHand();
        if (hand == null) return;
        p.refreshActiveHand(false, hand == PlayerHand.OFF, false);
        p.clearItemUse();
    }

    // ------------------------------------------------------------------ hits

    private static AxeRules.Weapon weapon(Material m) {
        return m == Material.DIAMOND_SWORD ? AxeRules.Weapon.SWORD : m == Material.DIAMOND_AXE ? AxeRules.Weapon.AXE : AxeRules.Weapon.OTHER;
    }

    private void hit(Player a, Player b) {
        Fighter from = fighters.get(a), to = fighters.get(b);
        if (from == null || to == null || a == b || distance(a, b) > AxeRules.REACH) return;
        AxeRules.Weapon weapon = weapon(from.held), now = weapon(a.getItemInMainHand().material());
        double charge = weapon.charge(a.getAliveTicks() - from.swung);
        from.swung = a.getAliveTicks();
        if (from.protectedUntil != 0) unprotect(a, from);
        if (to.protectedUntil != 0) {
            sound(b, SoundEvent.ENTITY_PLAYER_ATTACK_NODAMAGE);
            return;
        }
        Pos at = b.getPosition();
        Vec way = at.sub(a.getPosition()).asVec();
        if (blocks(b, to, -way.x(), -way.z())) {
            blocked(b, to, now == AxeRules.Weapon.AXE);
            return;
        }
        boolean strong = AxeRules.strong(charge), sprint = strong && a.isSprinting(), critical = strong && !sprint && from.falling;
        boolean sweep = now == AxeRules.Weapon.SWORD && strong && !sprint && !critical && a.isOnGround();
        if (!strike(a, b, to, weapon.damage(charge, critical), sprint, way)) {
            sound(b, SoundEvent.ENTITY_PLAYER_ATTACK_NODAMAGE);
            return;
        }
        if (critical) b.sendPacketToViewersAndSelf(new EntityAnimationPacket(b.getEntityId(), EntityAnimationPacket.Animation.CRITICAL_EFFECT));
        sound(b, critical ? SoundEvent.ENTITY_PLAYER_ATTACK_CRIT : sprint ? SoundEvent.ENTITY_PLAYER_ATTACK_KNOCKBACK
            : sweep ? SoundEvent.ENTITY_PLAYER_ATTACK_SWEEP : strong ? SoundEvent.ENTITY_PLAYER_ATTACK_STRONG : SoundEvent.ENTITY_PLAYER_ATTACK_WEAK);
        if (sprint) a.setSprinting(false);
        if (sweep) sweep(a, b, at, charge);
    }

    /** A charged hit without a sprint also catches those right beside the target. */
    private void sweep(Player a, Player b, Pos at, double charge) {
        Vec ahead = a.getPosition().direction().withY(0);
        Pos blade = a.getPosition().add(ahead.x(), 1, ahead.z());
        a.sendPacketToViewersAndSelf(new ParticlePacket(Particle.SWEEP_ATTACK, blade, Vec.ZERO, 0, 1));
        fighters.forEach((p, f) -> {
            Pos o = p.getPosition();
            if (p == a || p == b || f.protectedUntil != 0 || o.distanceSquared(a.getPosition()) >= 9) return;
            // Their boxes, 0.6 wide and 1.8 high, with one block more around the target's.
            if (Math.abs(o.x() - at.x()) >= 1.6 || Math.abs(o.z() - at.z()) >= 1.6 || Math.abs(o.y() - at.y()) >= 2.05) return;
            Vec way = o.sub(a.getPosition()).asVec();
            if (blocks(p, f, -way.x(), -way.z())) blocked(p, f, false);
            else strike(a, p, f, AxeRules.sweep(charge), false, way);
        });
    }

    /** Whether the hit counts: right after another one only a harder one does, and only by the difference. */
    private boolean strike(Player a, Player b, Fighter to, double damage, boolean sprint, Vec way) {
        boolean again = b.getAliveTicks() - to.hurt < AxeRules.HURT_TICKS;
        if (again && damage <= to.lastDamage) return false;
        double dealt = AxeRules.afterArmour(again ? damage - to.lastDamage : damage);
        to.lastDamage = damage;
        to.hitBy = a;
        to.credit = b.getAliveTicks();
        if (!again) to.hurt = b.getAliveTicks();
        if (b.getHealth() <= dealt) {
            beaten(b, to, false);
            return true;
        }
        b.damage(Damage.fromPlayer(a, (float) dealt));
        if (!again || sprint) push(a, b, sprint, way);
        return true;
    }

    private static void push(Player a, Player b, boolean sprint, Vec way) {
        Vec away = way.withY(0);
        if (away.lengthSquared() < 1e-4) away = a.getPosition().direction().withY(0);
        if (away.lengthSquared() < 1e-4) away = new Vec(1, 0, 0);
        double[] push = AxeRules.knockback(sprint, b.isOnGround());
        b.setVelocity(away.normalize().mul(push[0]).withY(push[1]).mul(20));
    }

    /** From the eyes of one to the nearest point of the other. */
    private static double distance(Player a, Player b) {
        Pos eye = a.getPosition().add(0, a.getEyeHeight(), 0), o = b.getPosition();
        double x = Math.max(0, Math.abs(eye.x() - o.x()) - 0.3), z = Math.max(0, Math.abs(eye.z() - o.z()) - 0.3);
        double y = Math.max(0, Math.max(o.y() - eye.y(), eye.y() - o.y() - 1.8));
        return Math.sqrt(x * x + y * y + z * z);
    }

    // ------------------------------------------------------------------ wins

    /** Who hit this player last, if not long ago and still here. */
    private Player credited(Player p, Fighter f) {
        return f.hitBy != null && in(f.hitBy) && p.getAliveTicks() - f.credit < CREDIT_TICKS ? f.hitBy : null;
    }

    private void beaten(Player p, Fighter f, boolean fell) {
        Player by = fell ? credited(p, f) : f.hitBy;
        p.getInstance().playSound(Sound.sound(SoundEvent.BLOCK_GLASS_BREAK, Sound.Source.PLAYER, 1f, 0.8f), p.getPosition());
        if (by != null) score(by, p, fell ? "arena-pushed" : "arena-beat");
        else tell(texts.of("arena-fell", "player", p.getUsername()));
        f.streak = 0;
        start(p, f);
    }

    /** The winner is healed and has all arrows again. */
    private void score(Player winner, Player loser, String message) {
        Fighter f = fighters.get(winner);
        f.streak++;
        winner.heal();
        setArrows(winner, AxeRules.ARROWS);
        winner.setLevel(f.streak);
        winner.playSound(Sound.sound(SoundEvent.BLOCK_AMETHYST_BLOCK_CHIME, Sound.Source.PLAYER, 1f, 1.2f));
        records.point(ID, winner.getUuid(), winner.getUsername());
        boards.update(ID);
        tell(texts.of(message, "player", winner.getUsername(), "other", loser.getUsername()));
        if (f.streak % 5 == 0) {
            Component streak = texts.of("arena-streak", "player", winner.getUsername(), "n", String.valueOf(f.streak));
            winner.getInstance().sendMessage(streak);
        }
    }

    private void tell(Component message) {
        for (Player p : fighters.keySet()) p.sendMessage(message);
    }

    private static void sound(Player at, SoundEvent sound) {
        Instance world = at.getInstance();
        if (world != null) world.playSound(Sound.sound(sound, Sound.Source.PLAYER, 1f, 1f), at.getPosition());
    }
}
