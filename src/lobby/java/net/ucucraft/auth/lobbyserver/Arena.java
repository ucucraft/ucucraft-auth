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
import net.minestom.server.item.component.EnchantmentList;
import net.minestom.server.item.enchant.Enchantment;
import net.minestom.server.network.packet.server.play.EntityAnimationPacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;
import net.minestom.server.sound.SoundEvent;

/**
 * Everyone against everyone on an island of ice, with swords or with maces and wind charges. Stepping on the plate by the plaza, or
 * landing on the island, puts a player in; the feather, leaving the lobby or nothing else gets them
 * out. Whoever loses starts again at once. Vanilla's rules ({@link SwordRules}, {@link MaceRules}), since Minestom has
 * none; whoever is pushed off the edge counts for the last one who hit them.
 */
final class Arena {

    /** Their names in the records and the texts. */
    static final String SWORD = "arena", MACE = "mace";
    private static final int PROTECTED_TICKS = 40, CREDIT_TICKS = 200;
    /** This far below the floor counts as fallen. */
    private static final int FALL = 7;

    private static final class Fighter {
        long swung, hurt = -1000, protectedUntil;
        /** When hitBy last hit or pushed them. */
        long credit = -1000;
        /** Blocks fallen since they last stood or rose. */
        double fallen;
        double lastDamage;
        Player hitBy;
        boolean falling;
        int streak;
    }

    private final HubPlan.Arena plan;
    private final String id;
    private final boolean mace;
    private final Motion motion;
    private final Texts texts;
    private final Records records;
    private final Boards boards;
    private final Pos exit;
    private final Consumer<Player> enters, leaves;
    private final Map<Player, Fighter> fighters = new ConcurrentHashMap<>();
    private final ItemStack weapon, feather;

    /** enters is told before a player gets the weapon, leaves after they have given it back. */
    Arena(HubPlan.Arena plan, String id, Texts texts, Records records, Boards boards, Motion motion, Consumer<Player> enters, Consumer<Player> leaves) {
        this.plan = plan;
        this.id = id;
        this.mace = id.equals(MACE);
        this.motion = motion;
        this.texts = texts;
        this.records = records;
        this.boards = boards;
        HubPlan.Cell out = plan.exit();
        this.exit = new Pos(out.x() + 0.5, out.y(), out.z() + 0.5, 150 * Integer.signum(out.x()), 0);
        this.enters = enters;
        this.leaves = leaves;
        weapon = mace ? ItemStack.of(Material.MACE).with(DataComponents.UNBREAKABLE)
            .with(DataComponents.ENCHANTMENTS, new EnchantmentList(Enchantment.DENSITY, MaceRules.DENSITY).with(Enchantment.WIND_BURST, MaceRules.WIND_BURST).with(Enchantment.UNBREAKING, 3))
            : ItemStack.of(Material.DIAMOND_SWORD).with(DataComponents.UNBREAKABLE)
            .with(DataComponents.ENCHANTMENTS, new EnchantmentList(Enchantment.SHARPNESS, SwordRules.SHARPNESS).with(Enchantment.UNBREAKING, 3));
        feather = ItemStack.of(Material.FEATHER).withCustomName(texts.item("arena-leave")).withLore(texts.item("arena-leave-lore"));
    }

    private static ItemStack armour(Material piece, int protection) {
        return ItemStack.of(piece).with(DataComponents.UNBREAKABLE)
            .with(DataComponents.ENCHANTMENTS, new EnchantmentList(Enchantment.PROTECTION, protection).with(Enchantment.UNBREAKING, 3));
    }

    boolean in(Player p) {
        return fighters.containsKey(p);
    }

    /** Whether others may move this fighter: not in the first moments. */
    boolean open(Player p) {
        Fighter f = fighters.get(p);
        return f != null && f.protectedUntil == 0;
    }

    /** One fighter's wind moved another, who may now go over the edge. */
    void pushed(Player by, Player p) {
        Fighter f = fighters.get(p);
        if (f != null && by != p && in(by)) credit(by, p, f);
    }

    private static void credit(Player by, Player p, Fighter f) {
        f.hitBy = by;
        f.credit = p.getAliveTicks();
    }

    /** Whether the arena has dealt with this move, and the hub should not. */
    boolean moved(Player p, Pos to, boolean onGround) {
        Fighter f = fighters.get(p);
        if (f == null) {
            if (!onGround || !plan.entry().holds(to.x(), to.y(), to.z()) && !plan.holds(to.x(), to.y(), to.z())) return false;
            enter(p);
            return true;
        }
        double down = p.getPosition().y() - to.y();
        f.falling = !onGround && down > 0;
        f.fallen = f.falling ? f.fallen + down : 0;
        motion.moved(p, to, onGround);
        if (to.y() < HubPlan.TOP - FALL || onGround && plan.outside(to.x(), to.z())) beaten(p, f, true);
        return true;
    }

    private void enter(Player p) {
        enters.accept(p);
        Fighter f = new Fighter();
        fighters.put(p, f);
        p.getInventory().clear();
        p.getInventory().setItemStack(0, weapon);
        if (mace) p.getInventory().setItemStack(1, ItemStack.of(Material.WIND_CHARGE, 64));
        p.getInventory().setItemStack(8, feather);
        p.setHeldItemSlot((byte) 0);
        p.setEquipment(EquipmentSlot.HELMET, armour(Material.DIAMOND_HELMET, SwordRules.PROTECTION));
        p.setEquipment(EquipmentSlot.CHESTPLATE, armour(Material.DIAMOND_CHESTPLATE, SwordRules.PROTECTION));
        p.setEquipment(EquipmentSlot.LEGGINGS, armour(Material.DIAMOND_LEGGINGS, SwordRules.PROTECTION));
        p.setEquipment(EquipmentSlot.BOOTS, armour(Material.DIAMOND_BOOTS, SwordRules.PROTECTION));
        start(p, f);
        p.sendMessage(texts.of(fighters.size() == 1 ? "arena-alone" : id + "-start"));
    }

    /** Puts the player where the others are farthest, healed and safe for a moment. */
    private void start(Player p, Fighter f) {
        List<Pos> others = fighters.keySet().stream().filter(o -> o != p).map(Player::getPosition).toList();
        Pos middle = new Pos(plan.x() + 0.5, HubPlan.TOP + 1, plan.z() + 0.5);
        Pos at = plan.starts().stream().map(c -> new Pos(c.x() + 0.5, c.y(), c.z() + 0.5))
            .max(Comparator.comparingDouble(s -> others.stream().mapToDouble(s::distanceSquared).min().orElse(Math.random()))).orElseThrow();
        f.hitBy = null;
        f.fallen = 0;
        motion.forget(p);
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
        if (now % SwordRules.HEAL_TICKS == 0 && p.getHealth() < 20) p.setHealth(Math.min(20, p.getHealth() + 1));
    }

    private static void unprotect(Player p, Fighter f) {
        f.protectedUntil = 0;
        p.setGlowing(false);
    }

    private void hit(Player a, Player b) {
        Fighter from = fighters.get(a), to = fighters.get(b);
        if (from == null || to == null || a == b || a.getItemInMainHand().material() != weapon.material() || distance(a, b) > SwordRules.REACH) return;
        long ticks = a.getAliveTicks() - from.swung;
        double charge = mace ? MaceRules.charge(ticks) : SwordRules.charge(ticks), fallen = from.fallen;
        from.swung = a.getAliveTicks();
        if (from.protectedUntil != 0) unprotect(a, from);
        if (to.protectedUntil != 0) {
            sound(b, SoundEvent.ENTITY_PLAYER_ATTACK_NODAMAGE);
            return;
        }
        Pos at = b.getPosition();
        boolean strong = SwordRules.strong(charge), sprint = strong && a.isSprinting(), critical = strong && !sprint && from.falling;
        boolean sweep = !mace && strong && !sprint && !critical && a.isOnGround();
        if (!strike(a, b, to, mace ? MaceRules.damage(charge, fallen, critical) : SwordRules.damage(charge, critical), sprint)) {
            sound(b, SoundEvent.ENTITY_PLAYER_ATTACK_NODAMAGE);
            return;
        }
        if (critical) b.sendPacketToViewersAndSelf(new EntityAnimationPacket(b.getEntityId(), EntityAnimationPacket.Animation.CRITICAL_EFFECT));
        sound(b, critical ? SoundEvent.ENTITY_PLAYER_ATTACK_CRIT : sprint ? SoundEvent.ENTITY_PLAYER_ATTACK_KNOCKBACK
            : sweep ? SoundEvent.ENTITY_PLAYER_ATTACK_SWEEP : strong ? SoundEvent.ENTITY_PLAYER_ATTACK_STRONG : SoundEvent.ENTITY_PLAYER_ATTACK_WEAK);
        if (sprint) a.setSprinting(false);
        if (sweep) sweep(a, b, at, charge);
        if (mace && MaceRules.smash(fallen)) smash(a, b, from, at, fallen);
    }

    /** Wind Burst sends the one who smashed up again, and the ground shakes the others off their feet. */
    private void smash(Player a, Player b, Fighter from, Pos at, double fallen) {
        from.fallen = 0;
        from.falling = false;
        motion.launch(a, MaceRules.BURST);
        Instance world = a.getInstance();
        SoundEvent hit = fallen > MaceRules.HEAVY ? SoundEvent.ITEM_MACE_SMASH_GROUND_HEAVY : SoundEvent.ITEM_MACE_SMASH_GROUND;
        world.playSound(Sound.sound(hit, Sound.Source.PLAYER, 1f, 1f), at);
        world.playSound(Sound.sound(SoundEvent.ENTITY_WIND_CHARGE_WIND_BURST, Sound.Source.PLAYER, 1f, 1f), at);
        world.sendGroupedPacket(new ParticlePacket(Particle.GUST_EMITTER_SMALL, at, Vec.ZERO, 0, 1));
        fighters.forEach((p, f) -> {
            if (p == a || p == b || f.protectedUntil != 0) return;
            Vec away = p.getPosition().sub(at).asVec();
            double push = MaceRules.shock(away.length(), fallen);
            if (push <= 0 || away.isZero()) return;
            Vec along = away.normalize().mul(push);
            motion.push(p, new Vec(along.x(), 0.7, along.z()));
            credit(a, p, f);
        });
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
            if (Math.abs(o.x() - at.x()) < 1.6 && Math.abs(o.z() - at.z()) < 1.6 && Math.abs(o.y() - at.y()) < 2.05) strike(a, p, f, SwordRules.sweep(charge), false);
        });
    }

    /** Whether the hit counts: right after another one only a harder one does, and only by the difference. */
    private boolean strike(Player a, Player b, Fighter to, double damage, boolean sprint) {
        boolean again = b.getAliveTicks() - to.hurt < SwordRules.HURT_TICKS;
        if (again && damage <= to.lastDamage) return false;
        double dealt = SwordRules.afterArmour(again ? damage - to.lastDamage : damage);
        to.lastDamage = damage;
        credit(a, b, to);
        if (!again) to.hurt = b.getAliveTicks();
        if (b.getHealth() <= dealt) {
            beaten(b, to, false);
            return true;
        }
        b.damage(Damage.fromPlayer(a, (float) dealt));
        if (!again || sprint) push(a, b, sprint);
        return true;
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

    private void score(Player winner, Player loser, String message) {
        Fighter f = fighters.get(winner);
        f.streak++;
        winner.heal();
        winner.setLevel(f.streak);
        winner.playSound(Sound.sound(SoundEvent.BLOCK_AMETHYST_BLOCK_CHIME, Sound.Source.PLAYER, 1f, 1.2f));
        records.point(id, winner.getUuid(), winner.getUsername());
        boards.update(id);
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
