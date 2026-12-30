package org.dynmap.modsupport.gregtech;

import static org.dynmap.modsupport.GWM_Util.objectToInt;
import static org.dynmap.renderer.CustomRenderer.getSidePatch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.dynmap.modsupport.SimpleColorMultiplier;
import org.dynmap.renderer.CustomColorMultiplier;
import org.dynmap.renderer.CustomRendererData;
import org.dynmap.renderer.MapDataContext;
import org.dynmap.renderer.RenderPatch;
import org.dynmap.renderer.RenderPatchFactory;
import org.dynmap.renderer.RenderPatchFactory.SideVisible;

final class GregTechPipe {
    private final RenderPatch[][] meshes;
    private final int[] side, end;
    private final SimpleColorMultiplier tint, core;

    GregTechPipe(String[] row, List<int[][]> stacks, RenderPatchFactory factory, Map<Integer, RenderPatch[][]> sizes) {
        if (row.length != 6 && row.length != 7) throw new IllegalArgumentException();
        int width = Integer.parseInt(row[2]);
        if (width <= 0 || width > 1000) throw new IllegalArgumentException();
        side = stack(stacks, row[3]);
        end = stack(stacks, row[4]);
        tint = color(row[5]);
        core = row.length == 7 ? color(row[6]) : null;
        if (core != null && end.length != 2) throw new IllegalArgumentException();
        meshes = sizes.computeIfAbsent(width, w -> meshes(factory, w));
    }

    private static int[] stack(List<int[][]> stacks, String value) {
        int id = Integer.parseInt(value);
        if (id < 0 || id >= stacks.size()) throw new IllegalArgumentException();
        int[][] stack = stacks.get(id);
        if (stack.length != 1 || stack[0].length > 2) throw new IllegalArgumentException();
        return stack[0];
    }

    private static SimpleColorMultiplier color(String rgb) {
        if (!rgb.matches("[0-9a-f]{6}")) throw new IllegalArgumentException();
        // TexturePack treats zero as no multiplier, so keep black opaque
        return new SimpleColorMultiplier(0xff000000 | Integer.parseInt(rgb, 16));
    }

    CustomRendererData get(MapDataContext context, int dye, int[] dyes) {
        int mask = objectToInt(context.getBlockTileEntityField("mConnections"), 0) & 63;
        SimpleColorMultiplier color = dye == 0 ? tint : new SimpleColorMultiplier(dyes[dye - 1]);
        return new CustomRendererData(meshes[mask], color, face -> layers(mask, face)) {
            @Override
            public CustomColorMultiplier getCustomColorMultiplier(int face, int layer) {
                // A cable exposes its core only at the ends. Some pipes have a fixed background on every face
                if (core != null && layer == 0 && layers(mask, face).length == 2) return core;
                return color;
            }
        };
    }

    private int[] layers(int mask, int face) {
        // BaseMetaPipeEntity.getTextureUncovered treats a single connection as a pair for textures only
        return mask == 0 || (mask & (1 << face)) != 0 || mask == (1 << (face ^ 1)) ? end : side;
    }

    private static RenderPatch[][] meshes(RenderPatchFactory factory, int width) {
        double low = (1000 - width) / 2000.0, high = 1 - low;
        // Index the bounds by ForgeDirection so opposite faces are adjacent
        double[] bounds = { low, high, low, high, low, high };
        RenderPatch[] center = box(factory, bounds);
        RenderPatch[][] meshes = new RenderPatch[64][];
        Arrays.fill(meshes, center);
        if (low == 0) return meshes;

        RenderPatch[][] arms = new RenderPatch[6][];
        for (int face = 0; face < 6; face++) {
            double[] arm = bounds.clone();
            arm[face ^ 1] = arm[face];
            arm[face] = face & 1;
            arms[face] = box(factory, arm);
        }
        for (int mask = 1; mask < 64; mask++) {
            // GregTech draws a straight run as one continuous box
            if (mask == 3 || mask == 12 || mask == 48) {
                int axis = Integer.numberOfTrailingZeros(mask);
                double[] run = bounds.clone();
                run[axis] = 0;
                run[axis + 1] = 1;
                meshes[mask] = box(factory, run);
                continue;
            }
            List<RenderPatch> patches = new ArrayList<>();
            for (int face = 0; face < 6; face++) {
                if ((mask & (1 << face)) == 0) patches.add(center[face]);
                else {
                    for (int f = 0; f < 6; f++) if (f != (face ^ 1)) patches.add(arms[face][f]);
                }
            }
            meshes[mask] = patches.toArray(new RenderPatch[0]);
        }
        return meshes;
    }

    private static RenderPatch[] box(RenderPatchFactory factory, double[] bounds) {
        double y = bounds[0], top = bounds[1], z = bounds[2], south = bounds[3], x = bounds[4], east = bounds[5];
        // The client mirrors bottom U within this box, so U = minX + maxX - X
        double u = x + east;
        return new RenderPatch[] {
            factory.getPatch(u, y, 1, u - 1, y, 1, u, y, 0, x, east, 1 - south, 1 - z, SideVisible.TOP, 0),
            getSidePatch(factory, 1, 1 - top, x, east, z, south, 0, 1),
            getSidePatch(factory, 2, z, x, east, y, top, 0, 2),
            getSidePatch(factory, 3, 1 - south, x, east, y, top, 0, 3),
            getSidePatch(factory, 4, x, z, south, y, top, 0, 4),
            getSidePatch(factory, 5, 1 - east, z, south, y, top, 0, 5)
        };
    }
}
