package org.dynmap.hdmap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.dynmap.renderer.RenderPatch;
import org.dynmap.utils.PatchDefinition;
import org.dynmap.utils.Vector3D;

/** Index of the cells that patches of nearby blocks reach, so a ray passing such a cell can hit them. */
public final class PatchSpill {
    /** Candidate patches grouped by cell offset from the block. The ray still checks the exact hit. */
    public static final class Reach {
        public final RenderPatch[] patches;
        private Owner cells;
        private int distance;

        public Reach(RenderPatch[] patches) {
            this.patches = patches;
            if (patches == null) return;
            Map<Vector3D, List<RenderPatch>> groups = new HashMap<>();
            // Even an empty home cell must reject hits in other cells
            groups.put(new Vector3D(), new ArrayList<>());
            for (RenderPatch patch : patches) {
                if (patch != null) add((PatchDefinition) patch, groups);
            }
            if (distance > 0) {
                groups.forEach((offset, group) -> cells = new Owner((int) offset.x, (int) offset.y, (int) offset.z,
                    group.toArray(new RenderPatch[0]), cells));
            }
        }

        private void add(PatchDefinition p, Map<Vector3D, List<RenderPatch>> groups) {
            int minX = Integer.MAX_VALUE, minY = minX, minZ = minX;
            int maxX = Integer.MIN_VALUE, maxY = maxX, maxZ = maxX;
            // Clip both horizontal edges of the UV rectangle to the diagonal u + v limit
            for (double u : new double[] { p.umin, Math.min(p.umax, p.uplusvmax - p.vmin), Math.min(p.umax, p.uplusvmax - p.vmax) }) {
                for (double v : new double[] { p.vmin, Math.min(p.vmax, p.uplusvmax - u) }) {
                    if (u < p.umin - EPSILON || v < p.vmin - EPSILON || u + v > p.uplusvmax + EPSILON) continue;
                    int x = cell(p.x0 + u * p.u.x + v * p.v.x);
                    int y = cell(p.y0 + u * p.u.y + v * p.v.y);
                    int z = cell(p.z0 + u * p.u.z + v * p.v.z);
                    distance = Math.max(distance, Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z))));
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    minZ = Math.min(minZ, z);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                    maxZ = Math.max(maxZ, z);
                }
            }
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        groups.computeIfAbsent(new Vector3D(x, y, z), key -> new ArrayList<>()).add(p);
                    }
                }
            }
        }

        /** Return the largest distance in cells, or 0 when the block keeps to its own cell. */
        public int distance() {
            return distance;
        }
    }

    /** A block in the index, or a relative cell offset while describing a model's reach. */
    static final class Owner {
        int x, y, z;
        final RenderPatch[] patches;
        final Owner next;

        Owner(int x, int y, int z, RenderPatch[] patches, Owner next) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.patches = patches;
            this.next = next;
        }

        boolean isAt(Owner other) {
            return x == other.x && y == other.y && z == other.z;
        }
    }

    private static final double EPSILON = 2e-6;

    private final int minChunkX, minChunkZ, chunksX, chunksZ, height;
    private final Owner[][] sections;
    private boolean empty = true;

    /** Create an empty index of the given chunks, with the height in sections. */
    public PatchSpill(int minChunkX, int minChunkZ, int chunksX, int chunksZ, int height) {
        this.minChunkX = minChunkX;
        this.minChunkZ = minChunkZ;
        this.chunksX = chunksX;
        this.chunksZ = chunksZ;
        this.height = height;
        sections = new Owner[chunksX * chunksZ * height][];
    }

    /** Return the cell of a coordinate relative to its block. A point between two cells belongs to the one closer to the block. */
    static int cell(double offset) {
        if (offset < -EPSILON) return (int) Math.floor(offset + EPSILON);
        if (offset > 1 + EPSILON) return (int) Math.ceil(offset - 1 - EPSILON);
        return 0;
    }

    public void add(int x, int y, int z, Reach reach) {
        for (Owner cell = reach.cells; cell != null; cell = cell.next) {
            int cx = x + cell.x, cy = y + cell.y, cz = z + cell.z;
            int sectionIndex = sectionIndex(cx >> 4, cy >> 4, cz >> 4);
            if (sectionIndex < 0) continue;
            if (sections[sectionIndex] == null) {
                sections[sectionIndex] = new Owner[16 * 16 * 16];
                empty = false;
            }
            Owner[] section = sections[sectionIndex];
            int index = index(cx, cy, cz);
            section[index] = new Owner(x, y, z, cell.patches, section[index]);
        }
    }

    public boolean isEmpty() {
        return empty;
    }

    /** Owners by cell, or null if no model reaches this section. */
    Owner[] getSection(int sx, int sy, int sz) {
        int section = sectionIndex(sx, sy, sz);
        return section < 0 ? null : sections[section];
    }

    private int sectionIndex(int sx, int sy, int sz) {
        int x = sx - minChunkX, z = sz - minChunkZ;
        if (x < 0 || x >= chunksX || z < 0 || z >= chunksZ || sy < 0 || sy >= height) return -1;
        return (z * chunksX + x) * height + sy;
    }

    static int index(int x, int y, int z) {
        return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
    }
}
