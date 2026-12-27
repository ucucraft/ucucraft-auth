package net.ucucraft.auth.lobbyserver;

import java.util.HashMap;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.entity.metadata.other.EndCrystalMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.instance.generator.Generator;
import net.minestom.server.world.biome.Biome;

/** Builds {@link HubPlan} in an End world: its blocks, the crystals and the floating signs. */
final class Hub implements Generator {

    private final Map<HubPlan.Cell, Block> blocks = new HashMap<>();
    private final HubPlan plan;

    Hub(HubPlan plan) {
        this.plan = plan;
        Map<String, Block> states = new HashMap<>();
        plan.blocks.forEach((cell, name) -> blocks.put(cell, states.computeIfAbsent(name, Hub::block)));
    }

    private static Block block(String name) {
        Block b = name.indexOf('[') < 0 ? Block.fromKey(name) : Block.fromState(name);
        if (b == null) throw new IllegalStateException("No such block: " + name);
        return b;
    }

    @Override
    public void generate(GenerationUnit unit) {
        // The End's biome too: the overworld's would paint its blue sky over the End's.
        unit.modifier().fillBiome(Biome.THE_END);
        var start = unit.absoluteStart();
        var end = unit.absoluteEnd();
        blocks.forEach((c, b) -> {
            if (c.x() >= start.blockX() && c.x() < end.blockX() && c.y() >= start.blockY() && c.y() < end.blockY()
                    && c.z() >= start.blockZ() && c.z() < end.blockZ()) unit.modifier().setBlock(c.x(), c.y(), c.z(), b);
        });
    }

    void decorate(Instance world, Texts texts) {
        for (HubPlan.Cell c : plan.crystals) crystal(world, new Pos(c.x() + 0.5, c.y(), c.z() + 0.5));
        crystal(world, new Pos(0.5, HubPlan.TOP + 3, 0.5));
        sign(world, new Pos(0.5, HubPlan.TOP + 6.5, 0.5), texts.of("title"), 2.5);
        sign(world, new Pos(0.5, HubPlan.TOP + 5.6, 0.5), texts.of("subtitle"), 1.2);
        for (HubPlan.Course course : plan.courses()) {
            HubPlan.Pad first = course.pads().getFirst(), last = course.pads().getLast();
            sign(world, new Pos(first.x() + 0.5, first.y() + 4, first.z() + 0.5), texts.of(course.id() + "-sign"), 1.2);
            sign(world, new Pos(last.x() + 0.5, last.y() + 4, last.z() + 0.5), texts.of("finish-sign"), 1.5);
        }
        HubPlan.Arena arena = plan.arena;
        sign(world, new Pos(arena.entry().x() + 0.5, HubPlan.TOP + 6.5, arena.entry().z() + 0.5), texts.of("arena-sign"), 1.2);
        sign(world, new Pos(arena.x() + 0.5, HubPlan.TOP + 9, arena.z() + 0.5), texts.of("arena-title"), 5);
    }

    private static void crystal(Instance world, Pos at) {
        Entity e = new Entity(EntityType.END_CRYSTAL);
        e.setNoGravity(true);
        e.editEntityMeta(EndCrystalMeta.class, m -> m.setShowingBottom(false));
        e.setInstance(world, at);
    }

    static Entity sign(Instance world, Pos at, Component text, double scale) {
        Entity e = new Entity(EntityType.TEXT_DISPLAY);
        e.setNoGravity(true);
        e.editEntityMeta(TextDisplayMeta.class, m -> {
            m.setText(text);
            m.setScale(new Vec(scale));
            m.setShadow(true);
            m.setBackgroundColor(0);
            m.setBrightness(15, 15);
            m.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.CENTER);
        });
        e.setInstance(world, at);
        return e;
    }
}
