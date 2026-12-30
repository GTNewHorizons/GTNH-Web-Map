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
    private final RenderPatch[][] plates;
    private final int[] side, end;
    private final SimpleColorMultiplier tint, core;

    GregTechPipe(String[] row, List<int[][]> stacks, RenderPatchFactory factory, Map<Integer, RenderPatch[][]> sizes,
        Map<Integer, RenderPatch[][]> plateSizes) {
        if (row.length != 6 && row.length != 7) throw new IllegalArgumentException();
        int width = Integer.parseInt(row[2]);
        if (width <= 0 || width > 1000) throw new IllegalArgumentException();
        side = stack(stacks, row[3]);
        end = stack(stacks, row[4]);
        tint = color(row[5]);
        core = row.length == 7 ? color(row[6]) : null;
        if (core != null && end.length != 2) throw new IllegalArgumentException();
        meshes = sizes.computeIfAbsent(width, w -> meshes(factory, w));
        plates = width == 1000 ? null : plateSizes.computeIfAbsent(width, w -> plates(factory, w));
    }

    private static int[] stack(List<int[][]> stacks, String value) {
        int id = Integer.parseInt(value);
        if (id < 0 || id >= stacks.size()) throw new IllegalArgumentException();
        int[][] stack = stacks.get(id);
        if (stack.length != 1 || stack[0].length > 2) throw new IllegalArgumentException();
        return stack[0];
    }

    static SimpleColorMultiplier color(String rgb) {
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

    CustomRendererData cover(CustomRendererData base, GregTechCover[] covers, MapDataContext context) {
        if (plates == null) return GregTechCover.overlay(base, covers, true);
        int mask = objectToInt(context.getBlockTileEntityField("mConnections"), 0);
        List<RenderPatch> mesh = new ArrayList<>(Arrays.asList(base.getCustomMesh()));
        for (int s = 0; s < 6; s++) {
            if (covers[s] == null) continue;
            RenderPatch[] plate = plates[s];
            for (int f = 0; f < 6; f++) {
                if (f / 2 != s / 2 && covers[f] == null) mesh.add(plate[f]);
            }
            mesh.add(plate[s ^ 1]);
            if ((mask & (1 << s)) == 0) mesh.add(plate[s]);
            else for (int i = 6; i < 10; i++) mesh.add(plate[i]);
        }
        return new CustomRendererData(mesh.toArray(new RenderPatch[0]), null, id -> id < 6
            ? base.getCustomTextureMapper().getTextureLayersForPatchId(id) : covers[id / 6 - 1].pipe[id % 6]) {
            @Override
            public CustomColorMultiplier getCustomColorMultiplier(int id, int layer) {
                return id < 6 ? base.getCustomColorMultiplier(id, layer) : covers[id / 6 - 1].tint;
            }
        };
    }

    private static RenderPatch[][] plates(RenderPatchFactory factory, int width) {
        double low = (1000 - width) / 2000.0, depth = Math.min(0.125, low);
        RenderPatch[][] plates = new RenderPatch[6][10];
        for (int s = 0; s < 6; s++) {
            int offset = 6 * (s + 1);
            double[] bounds = { 0, 1, 0, 1, 0, 1 };
            bounds[s ^ 1] = (s & 1) == 0 ? depth : 1 - depth;
            for (int f = 0; f < 6; f++) plates[s][f] = patch(factory, bounds, f, offset + f);
            // Two full strips and two shorter strips around the connected pipe
            int vertical = s < 2 ? 2 : 0, horizontal = s < 4 ? 4 : 2;
            for (int i = 0; i < 4; i++) {
                double[] panel = bounds.clone();
                if (i >= 2) {
                    panel[vertical] = low;
                    panel[vertical + 1] = 1 - low;
                }
                int axis = i < 2 ? vertical : horizontal;
                if ((i & 1) == 0) panel[axis + 1] = low;
                else panel[axis] = 1 - low;
                plates[s][6 + i] = patch(factory, panel, s, offset + s);
            }
        }
        return plates;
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
        RenderPatch[] box = new RenderPatch[6];
        for (int f = 0; f < 6; f++) box[f] = patch(factory, bounds, f, f);
        return box;
    }

    private static RenderPatch patch(RenderPatchFactory factory, double[] bounds, int face, int texture) {
        int horizontal = face < 4 ? 4 : 2, vertical = face < 2 ? 2 : 0;
        double a = bounds[horizontal], b = bounds[horizontal + 1], c = bounds[vertical], d = bounds[vertical + 1];
        double plane = bounds[face];
        if (face != 0) return getSidePatch(factory, face, (face & 1) == 0 ? plane : 1 - plane, a, b, c, d, 0, texture);
        // The client mirrors bottom U within this box, so U = minX + maxX - X
        double u = a + b;
        return factory.getPatch(u, plane, 1, u - 1, plane, 1, u, plane, 0, a, b, 1 - d, 1 - c, SideVisible.TOP, texture);
    }
}
