package net.ucucraft.auth.lobbyserver;

import java.util.Comparator;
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
import net.minestom.server.entity.damage.Damage;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.entity.EntityAttackEvent;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerHandAnimationEvent;
import net.minestom.server.event.player.PlayerTickEvent;
import net.minestom.server.event.player.PlayerUseItemEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.play.EntityAnimationPacket;
import net.minestom.server.sound.SoundEvent;

/**
 * Everyone against everyone with swords on the ice island. Stepping on the plate by the plaza, or
 * landing on the island, puts a player in; the feather, leaving the lobby or nothing else gets them
 * out. Whoever loses starts again at once. Vanilla's rules ({@link SwordRules}), since Minestom has
 * none; whoever is pushed off the edge counts for the last one who hit them.
 */
final class Arena {

    static final String ID = "arena";
    private static final int PROTECTED_TICKS = 40, CREDIT_TICKS = 200, HEAL_AFTER_TICKS = 100, HEAL_EVERY_TICKS = 40;
    /** This far below the floor counts as fallen. */
    private static final int FALL = 7;

    private static final class Fighter {
        long swung, hurt = -1000, protectedUntil;
        double lastDamage;
        Player hitBy;
        boolean falling;
        int streak;
    }

    private final HubPlan.Arena plan;
    private final Texts texts;
    private final Records records;
    private final Boards boards;
    private final Pos exit;
    private final Consumer<Player> enters, leaves;
    private final Map<Player, Fighter> fighters = new ConcurrentHashMap<>();
    private final ItemStack sword, feather;

    /** enters is told before a player gets the sword, leaves after they have given it back. */
    Arena(HubPlan.Arena plan, Texts texts, Records records, Boards boards, Pos exit, Consumer<Player> enters, Consumer<Player> leaves) {
        this.plan = plan;
        this.texts = texts;
        this.records = records;
        this.boards = boards;
        this.exit = exit;
        this.enters = enters;
        this.leaves = leaves;
        sword = ItemStack.of(Material.DIAMOND_SWORD).withCustomName(texts.item("arena-sword")).withLore(texts.item("arena-sword-lore")).with(DataComponents.UNBREAKABLE);
        feather = ItemStack.of(Material.FEATHER).withCustomName(texts.item("arena-leave")).withLore(texts.item("arena-leave-lore"));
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
        if (to.y() < HubPlan.TOP - FALL) beaten(p, f, true);
        return true;
    }

    private void enter(Player p) {
        enters.accept(p);
        Fighter f = new Fighter();
        fighters.put(p, f);
        p.getInventory().clear();
        p.getInventory().setItemStack(0, sword);
        p.getInventory().setItemStack(8, feather);
        p.setHeldItemSlot((byte) 0);
        p.setEquipment(EquipmentSlot.HELMET, ItemStack.of(Material.DIAMOND_HELMET).with(DataComponents.UNBREAKABLE));
        p.setEquipment(EquipmentSlot.CHESTPLATE, ItemStack.of(Material.DIAMOND_CHESTPLATE).with(DataComponents.UNBREAKABLE));
        p.setEquipment(EquipmentSlot.LEGGINGS, ItemStack.of(Material.DIAMOND_LEGGINGS).with(DataComponents.UNBREAKABLE));
        p.setEquipment(EquipmentSlot.BOOTS, ItemStack.of(Material.DIAMOND_BOOTS).with(DataComponents.UNBREAKABLE));
        start(p, f);
        p.sendMessage(texts.of(fighters.size() == 1 ? "arena-alone" : "arena-start"));
    }

    /** Puts the player where the others are farthest, healed and safe for a moment. */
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
        p.setGlowing(true);
        p.heal();
        p.setLevel(f.streak);
        p.setVelocity(Vec.ZERO);
        p.teleport(at.withLookAt(middle));
    }

    private void leave(Player p) {
        if (fighters.remove(p) == null) return;
        reset(p);
        p.setVelocity(Vec.ZERO);
        p.teleport(exit);
        leaves.accept(p);
    }

    private static void reset(Player p) {
        p.getInventory().clear();
        p.setGlowing(false);
        p.heal();
        p.setLevel(0);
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
        events.addListener(PlayerUseItemEvent.class, e -> {
            if (e.getItemStack().material() == Material.FEATHER && in(e.getPlayer())) giveUp(e.getPlayer(), true);
        });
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
        if (f.protectedUntil != 0 && now >= f.protectedUntil) unprotect(p, f);
        if (now - f.hurt > HEAL_AFTER_TICKS && now % HEAL_EVERY_TICKS == 0 && p.getHealth() < 20) p.setHealth(Math.min(20, p.getHealth() + 1));
    }

    private static void unprotect(Player p, Fighter f) {
        f.protectedUntil = 0;
        p.setGlowing(false);
    }

    private void hit(Player a, Player b) {
        Fighter from = fighters.get(a), to = fighters.get(b);
        if (from == null || to == null || a == b || a.getItemInMainHand().material() != Material.DIAMOND_SWORD || distance(a, b) > SwordRules.REACH) return;
        double charge = SwordRules.charge(a.getAliveTicks() - from.swung);
        from.swung = a.getAliveTicks();
        if (from.protectedUntil != 0) unprotect(a, from);
        if (to.protectedUntil != 0) {
            sound(b, SoundEvent.ENTITY_PLAYER_ATTACK_NODAMAGE);
            return;
        }
        boolean strong = SwordRules.strong(charge), sprint = strong && a.isSprinting(), critical = strong && !sprint && from.falling;
        double damage = SwordRules.damage(charge, critical);
        boolean again = b.getAliveTicks() - to.hurt < SwordRules.HURT_TICKS;
        if (again && damage <= to.lastDamage) {
            sound(b, SoundEvent.ENTITY_PLAYER_ATTACK_NODAMAGE);
            return;
        }
        double dealt = SwordRules.afterArmour(again ? damage - to.lastDamage : damage);
        to.lastDamage = damage;
        to.hitBy = a;
        if (!again) to.hurt = b.getAliveTicks();
        if (critical) b.sendPacketToViewersAndSelf(new EntityAnimationPacket(b.getEntityId(), EntityAnimationPacket.Animation.CRITICAL_EFFECT));
        sound(b, critical ? SoundEvent.ENTITY_PLAYER_ATTACK_CRIT : sprint ? SoundEvent.ENTITY_PLAYER_ATTACK_KNOCKBACK
            : strong ? SoundEvent.ENTITY_PLAYER_ATTACK_STRONG : SoundEvent.ENTITY_PLAYER_ATTACK_WEAK);
        if (b.getHealth() <= dealt) {
            beaten(b, to, false);
            return;
        }
        b.damage(Damage.fromPlayer(a, (float) dealt));
        if (!again || sprint) push(a, b, sprint);
        if (sprint) a.setSprinting(false);
    }

    private static void push(Player a, Player b, boolean sprint) {
        Vec away = b.getPosition().sub(a.getPosition()).asVec().withY(0);
        if (away.lengthSquared() < 1e-4) away = a.getPosition().direction().withY(0);
        if (away.lengthSquared() < 1e-4) away = new Vec(1, 0, 0);
        double[] push = SwordRules.knockback(sprint, b.isOnGround());
        b.setVelocity(away.normalize().mul(push[0]).withY(push[1]).mul(20));
    }

    /** From the eyes of one to the nearest point of the other. */
    private static double distance(Player a, Player b) {
        Pos eye = a.getPosition().add(0, a.getEyeHeight(), 0), o = b.getPosition();
        double x = Math.max(0, Math.abs(eye.x() - o.x()) - 0.3), z = Math.max(0, Math.abs(eye.z() - o.z()) - 0.3);
        double y = Math.max(0, Math.max(o.y() - eye.y(), eye.y() - o.y() - 1.8));
        return Math.sqrt(x * x + y * y + z * z);
    }

    /** Who hit this player last, if not long ago and still here. */
    private Player credited(Player p, Fighter f) {
        return f.hitBy != null && in(f.hitBy) && p.getAliveTicks() - f.hurt < CREDIT_TICKS ? f.hitBy : null;
    }

    private void beaten(Player p, Fighter f, boolean fell) {
        Player by = fell ? credited(p, f) : f.hitBy;
        p.getInstance().playSound(Sound.sound(SoundEvent.BLOCK_GLASS_BREAK, Sound.Source.PLAYER, 1f, 0.8f), p.getPosition());
        if (by != null) score(by, p, fell ? "arena-pushed" : "arena-beat");
        else tell(texts.of("arena-fell", "player", p.getUsername()));
        f.streak = 0;
        start(p, f);
    }

    private void score(Player winner, Player loser, String message) {
        Fighter f = fighters.get(winner);
        f.streak++;
        winner.heal();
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
