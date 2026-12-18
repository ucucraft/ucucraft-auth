package net.ucucraft.auth.lobbyserver;

import net.minestom.server.coordinate.Point;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.instance.generator.Generator;
import net.minestom.server.instance.generator.UnitModifier;

/**
 * The built-in lobby: a small grassy island with a sandy shore in an open sea, centred on 0 0.
 * Used when no lobby world folder is set up.
 */
final class Island implements Generator {

    static final int WATER = 62;
    static final int TOP = 64;
    private static final int FLOOR = 40;
    private static final double RADIUS = 18;
    private static final double SHORE = 6;

    @Override
    public void generate(GenerationUnit unit) {
        UnitModifier m = unit.modifier();
        Point start = unit.absoluteStart(), end = unit.absoluteEnd();
        for (int x = start.blockX(); x < end.blockX(); x++) {
            for (int z = start.blockZ(); z < end.blockZ(); z++) {
                double d = Math.sqrt((x + 0.5) * (x + 0.5) + (z + 0.5) * (z + 0.5)) + wobble(x, z);
                m.setBlock(x, FLOOR - 1, z, Block.BEDROCK);
                int ground;
                Block top;
                if (d < RADIUS) {
                    ground = TOP - (int) Math.round(Math.max(0, d - RADIUS + 4) / 2);
                    top = Block.GRASS_BLOCK;
                } else if (d < RADIUS + SHORE) {
                    ground = WATER + 1 - (int) Math.round((d - RADIUS) / 2);
                    top = Block.SAND;
                } else {
                    ground = Math.max(FLOOR + 2, WATER - 4 - (int) ((d - RADIUS - SHORE) / 3));
                    top = Block.SAND;
                }
                for (int y = FLOOR; y < ground; y++) {
                    m.setBlock(x, y, z, top == Block.GRASS_BLOCK && y >= ground - 3 ? Block.DIRT
                            : top == Block.SAND && y >= ground - 3 ? Block.SANDSTONE : Block.STONE);
                }
                m.setBlock(x, ground, z, top);
                for (int y = ground + 1; y <= WATER; y++) m.setBlock(x, y, z, Block.WATER);
            }
        }
    }

    private static double wobble(int x, int z) {
        double a = Math.atan2(z, x);
        return Math.sin(a * 3) * 1.6 + Math.cos(a * 5 + 1) * 1.1;
    }
}
