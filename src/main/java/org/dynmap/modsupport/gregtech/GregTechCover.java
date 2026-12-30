package org.dynmap.modsupport.gregtech;

import java.util.Arrays;
import java.util.List;

import org.dynmap.renderer.CustomColorMultiplier;
import org.dynmap.renderer.CustomRendererData;

final class GregTechCover {
    private final int[][] machine;
    final int[][] pipe;
    final CustomColorMultiplier tint;

    GregTechCover(String[] row, List<int[][]> stacks) {
        if (row.length != 4 && row.length != 5) throw new IllegalArgumentException();
        machine = faces(row[2], stacks);
        pipe = faces(row[3], stacks);
        tint = row.length == 5 ? GregTechPipe.color(row[4]) : null;
    }

    private static int[][] faces(String field, List<int[][]> stacks) {
        int[] ids = GregTechModels.indices(field, stacks.size());
        if (ids.length != 6) throw new IllegalArgumentException();
        int[][] faces = new int[6][];
        for (int f = 0; f < 6; f++) faces[f] = stacks.get(ids[f])[0];
        return faces;
    }

    static CustomRendererData overlay(CustomRendererData base, GregTechCover[] covers, boolean isPipe) {
        int[][] tiles = new int[6][];
        for (int f = 0; f < 6; f++) {
            int[] face = base.getCustomTextureMapper().getTextureLayersForPatchId(f);
            GregTechCover cover = covers[f];
            if (cover == null) tiles[f] = face;
            else {
                int[] extra = (isPipe ? cover.pipe : cover.machine)[f];
                tiles[f] = Arrays.copyOf(face, face.length + extra.length);
                System.arraycopy(extra, 0, tiles[f], face.length, extra.length);
            }
        }
        return new CustomRendererData(base.getCustomMesh(), null, f -> tiles[f]) {
            @Override
            public CustomColorMultiplier getCustomColorMultiplier(int face, int layer) {
                if (layer >= base.getCustomTextureMapper().getTextureLayersForPatchId(face).length) return covers[face].tint;
                return base.getCustomColorMultiplier(face, layer);
            }
        };
    }
}
