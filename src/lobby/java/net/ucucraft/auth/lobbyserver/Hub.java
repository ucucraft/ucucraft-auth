package net.ucucraft.auth.lobbyserver;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.instance.generator.Generator;
import net.minestom.server.particle.Particle;
import net.minestom.server.registry.HolderSet;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.DimensionType;
import net.minestom.server.world.attribute.AmbientParticle;
import net.minestom.server.world.attribute.EnvironmentAttribute;
import net.minestom.server.world.biome.Biome;

/** Builds {@link HubPlan} under a clear winter night: its blocks, the sky and the floating signs. */
final class Hub implements Generator {

    private final Map<HubPlan.Cell, Block> blocks = new HashMap<>();
    private final HubPlan plan;
    private final RegistryKey<Biome> biome;

    Hub(HubPlan plan) {
        this.plan = plan;
        biome = MinecraftServer.getBiomeRegistry().register("ucucraft:lobby", Biome.builder().temperature(0).precipitation(false)
            .setAttribute(EnvironmentAttribute.AMBIENT_PARTICLES, List.of(new AmbientParticle(Particle.SNOWFLAKE, 0.006f))).build());
        Map<String, Block> states = new HashMap<>();
        plan.blocks.forEach((cell, name) -> blocks.put(cell, states.computeIfAbsent(name, Hub::block)));
    }

    /** The logo's dark blue for a sky, with stars, over blocks lit as by day. */
    static RegistryKey<DimensionType> dimension() {
        var types = MinecraftServer.getDimensionTypeRegistry();
        return types.register("ucucraft:lobby", DimensionType.builder(types.get(DimensionType.OVERWORLD)).fixedTime(true).timelines(HolderSet.empty())
            .setAttribute(EnvironmentAttribute.SKY_COLOR, TextColor.color(0x16233F))
            .setAttribute(EnvironmentAttribute.FOG_COLOR, TextColor.color(0x2A4468))
            .setAttribute(EnvironmentAttribute.CLOUD_COLOR, ShadowColor.shadowColor(0))
            .setAttribute(EnvironmentAttribute.SUNRISE_SUNSET_COLOR, ShadowColor.shadowColor(0))
            .setAttribute(EnvironmentAttribute.SUN_ANGLE, 180f)
            .setAttribute(EnvironmentAttribute.MOON_ANGLE, 40f)
            .setAttribute(EnvironmentAttribute.STAR_BRIGHTNESS, 0.7f)
            .setAttribute(EnvironmentAttribute.SKY_LIGHT_COLOR, TextColor.color(0xE4EFFF))
            .setAttribute(EnvironmentAttribute.SKY_LIGHT_FACTOR, 0.95f)
            .build());
    }

    private static Block block(String name) {
        Block b = name.indexOf('[') < 0 ? Block.fromKey(name) : Block.fromState(name);
        if (b == null) throw new IllegalStateException("No such block: " + name);
        return b;
    }

    @Override
    public void generate(GenerationUnit unit) {
        unit.modifier().fillBiome(biome);
        var start = unit.absoluteStart();
        var end = unit.absoluteEnd();
        blocks.forEach((c, b) -> {
            if (c.x() >= start.blockX() && c.x() < end.blockX() && c.y() >= start.blockY() && c.y() < end.blockY()
                    && c.z() >= start.blockZ() && c.z() < end.blockZ()) unit.modifier().setBlock(c.x(), c.y(), c.z(), b);
        });
    }

    void decorate(Instance world, Texts texts) {
        // Low, to leave the view of the logo open.
        sign(world, new Pos(0.5, HubPlan.TOP + 1.5, 0.5), texts.of("subtitle"), 0.9);
        for (HubPlan.Course course : plan.courses()) {
            HubPlan.Pad first = course.pads().getFirst(), last = course.pads().getLast();
            sign(world, new Pos(first.x() + 0.5, first.y() + 4, first.z() + 0.5), texts.of(course.id() + "-sign"), 1.2);
            sign(world, new Pos(last.x() + 0.5, last.y() + 4, last.z() + 0.5), texts.of("finish-sign"), 1.5);
        }
        for (HubPlan.Arena arena : plan.arenas()) {
            String id = arena == plan.mace ? Arena.MACE : Arena.SWORD;
            sign(world, new Pos(arena.entry().x() + 0.5, HubPlan.TOP + 6.5, arena.entry().z() + 0.5), texts.of(id + "-sign"), 1.2);
            sign(world, new Pos(arena.x() + 0.5, HubPlan.TOP + 9, arena.z() + 0.5), texts.of(id + "-title"), 5);
        }
    }

    static Entity sign(Instance world, Pos at, Component text, double scale) {
        Entity e = new Entity(EntityType.TEXT_DISPLAY);
        e.setNoGravity(true);
        e.editEntityMeta(TextDisplayMeta.class, m -> {
            m.setText(text);
            m.setLineWidth(400);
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
