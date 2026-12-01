package dev.combatdata.core;

import java.util.List;

/**
 * Blocks around the fight at one moment: a box from (ox, oy, oz) of size sx * sy * sz. blocks[i] indexes palette
 * (block state strings like "minecraft:oak_stairs[facing=east]"); index 0 is always air. Index order: x fastest,
 * then z, then y. Later changes come as {@link BlockChangeEvent}s.
 */
public record TerrainEvent(long t, int ox, int oy, int oz, int sx, int sy, int sz, List<String> palette, int[] blocks)
        implements Event {
    @Override
    public Event withT(long newT) {
        return new TerrainEvent(newT, ox, oy, oz, sx, sy, sz, palette, blocks);
    }

    public int index(int x, int y, int z) {
        return ((y - oy) * sz + (z - oz)) * sx + (x - ox);
    }

    public boolean contains(int x, int y, int z) {
        return x >= ox && y >= oy && z >= oz && x < ox + sx && y < oy + sy && z < oz + sz;
    }

    public String at(int x, int y, int z) {
        if (!contains(x, y, z)) return null;
        int p = blocks[index(x, y, z)];
        return p <= 0 || p >= palette.size() ? null : palette.get(p);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof TerrainEvent e && e.t == t && e.ox == ox && e.oy == oy && e.oz == oz && e.sx == sx
                && e.sy == sy && e.sz == sz && e.palette.equals(palette) && java.util.Arrays.equals(e.blocks, blocks);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(t, ox, oy, oz, sx, sy, sz, palette) * 31 + java.util.Arrays.hashCode(blocks);
    }
}
