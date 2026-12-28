package org.dynmap.modsupport.gregtech;

import static org.dynmap.modsupport.GWM_Util.objectToInt;
import static org.dynmap.renderer.CustomRenderer.getSidePatch;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.ToIntBiFunction;
import java.util.function.ToIntFunction;

import org.dynmap.modsupport.SimpleColorMultiplier;
import org.dynmap.renderer.CustomRendererData;
import org.dynmap.renderer.MapDataContext;
import org.dynmap.renderer.RenderPatch;
import org.dynmap.renderer.RenderPatchFactory;

/**
 * Machine and pipe faces captured from the client. The files in assets/gwm/gregtech have tab-separated columns.
 * Lists use commas and faces run down, up, north, south, west, east.
 * <ul>
 * <li>layers: ID, lighting or dye effect with optional /u or /v flip, texture resource.
 * Glow skips lighting, shade keeps directional shading at full brightness.</li>
 * <li>stacks: ID, layers from back to front, optional list of 16 dye overlays inserted after layer two.</li>
 * <li>patterns: ID, poses (main facing/facing/allowed), six local stack indices when idle, six when active.
 * An empty main facing means the field is absent.</li>
 * <li>machines: ID, meta name, pattern ID, stack IDs, optional hatch marker to replace the first layer.</li>
 * <li>casings: page times 128 plus index, six stack IDs.</li>
 * <li>pipes: ID, meta name, thickness in thousandths, side and end stack IDs, unpainted RGB,
 * optional fixed RGB for the first layer of two-layer stacks.</li>
 * <li>covers: item registry name, metadata, six machine stack IDs, six pipe stack IDs, optional material RGB.</li>
 * </ul>
 */
final class GregTechModels {
    private final RenderPatch[] cube = new RenderPatch[6];
    private final List<int[][]> stacks = new ArrayList<>();
    private final Map<Integer, int[][]> casings = new HashMap<>();
    private final Map<Integer, Machine> machines = new HashMap<>();
    private final Map<Integer, GregTechPipe> pipes = new HashMap<>();
    private final Map<Integer, GregTechCover> covers = new HashMap<>();

    private static final class Machine {
        final Map<String, int[][]> poses;
        final int[] stacks;
        final boolean hatch;

        Machine(Map<String, int[][]> poses, int[] stacks, boolean hatch) {
            this.poses = poses;
            this.stacks = stacks;
            this.hatch = hatch;
        }
    }

    GregTechModels(RenderPatchFactory factory, IntFunction<String> metaName, ToIntFunction<String> itemId,
        ToIntBiFunction<String, String> tile) {
        for (int face = 0; face < 6; face++) cube[face] = getSidePatch(factory, face, face == 0 ? 180 : 0, face);
        List<Integer> layers = new ArrayList<>();
        read("layers", row -> {
            if (row.length != 3 || Integer.parseInt(row[0]) != layers.size()) throw new IllegalArgumentException();
            layers.add(tile.applyAsInt(row[1], row[2]));
        });
        read("stacks", row -> {
            if (row.length < 2 || row.length > 3 || Integer.parseInt(row[0]) != stacks.size()) throw new IllegalArgumentException();
            int[] base = Arrays.stream(indices(row[1], layers.size())).map(layers::get).toArray();
            int[][] colors = new int[row.length == 3 ? 17 : 1][];
            colors[0] = base;
            if (row.length == 3) {
                int[] overlays = indices(row[2], layers.size());
                if (overlays.length != 16) throw new IllegalArgumentException();
                for (int i = 1; i <= 16; i++) {
                    int[] painted = colors[i] = Arrays.copyOf(base, base.length + 1);
                    System.arraycopy(base, 2, painted, 3, base.length - 2);
                    painted[2] = layers.get(overlays[i - 1]);
                }
            }
            stacks.add(colors);
        });
        read("casings", row -> {
            int[] faces = indices(row[1], stacks.size());
            if (row.length != 2 || faces.length != 6) throw new IllegalArgumentException();
            int[][] tiles = new int[6][];
            for (int f = 0; f < 6; f++) tiles[f] = stacks.get(faces[f])[0];
            if (casings.put(Integer.parseInt(row[0]), tiles) != null) throw new IllegalArgumentException();
        });
        Map<Integer, Map<String, int[][]>> patterns = new HashMap<>();
        read("patterns", row -> {
            Map<String, int[][]> poses = patterns.computeIfAbsent(Integer.parseInt(row[0]), id -> new HashMap<>());
            int[][] pair = { indices(row[2], Integer.MAX_VALUE), indices(row[3], Integer.MAX_VALUE) };
            if (row.length != 4 || pair[0].length != 6 || pair[1].length != 6) throw new IllegalArgumentException();
            for (String key : row[1].split(",")) {
                if (!key.matches("[0-5]?/[0-5]/(true|false)") || poses.put(key, pair) != null) throw new IllegalArgumentException();
            }
        });
        read("machines", row -> {
            int id = Integer.parseInt(row[0]);
            boolean hatch = row.length == 5 && row[4].equals("hatch");
            if (row.length != 4 && !hatch) throw new IllegalArgumentException();
            Machine machine = new Machine(patterns.get(Integer.parseInt(row[2])), indices(row[3], stacks.size()), hatch);
            for (int[][] pair : machine.poses.values()) {
                for (int[] faces : pair) {
                    for (int face : faces) if (face >= machine.stacks.length) throw new IllegalArgumentException();
                }
            }
            if (!row[1].equals(metaName.apply(id))) return;
            if (machines.put(id, machine) != null) throw new IllegalArgumentException();
        });
        Map<Integer, RenderPatch[][]> sizes = new HashMap<>();
        Map<Integer, RenderPatch[][]> plates = new HashMap<>();
        read("pipes", row -> {
            int id = Integer.parseInt(row[0]);
            GregTechPipe pipe = new GregTechPipe(row, stacks, factory, sizes, plates);
            if (!row[1].equals(metaName.apply(id))) return;
            if (machines.containsKey(id) || pipes.put(id, pipe) != null) throw new IllegalArgumentException();
        });
        Map<String, Integer> items = new HashMap<>();
        read("covers", row -> {
            int meta = Integer.parseInt(row[1]);
            if (meta < 0 || meta >= 32767) throw new IllegalArgumentException();
            GregTechCover cover = new GregTechCover(row, stacks);
            int item = items.computeIfAbsent(row[0], itemId::applyAsInt);
            if (item <= 0) return;
            if (covers.put(item | meta << 16, cover) != null) throw new IllegalArgumentException();
        });
    }

    boolean contains(int id) {
        return machines.containsKey(id) || pipes.containsKey(id);
    }

    CustomRendererData get(int id, MapDataContext context, int[] dyes) {
        CustomRendererData base = uncovered(id, context, dyes);
        if (base == null) return null;
        Object saved = context.getBlockTileEntityField("gt.covers");
        if (!(saved instanceof List)) return base;
        GregTechCover[] sides = null;
        for (Object entry : (List<?>) saved) {
            if (!(entry instanceof Map)) continue;
            Map<?, ?> tag = (Map<?, ?>) entry;
            Object side = tag.get("s");
            if (!(side instanceof Byte)) continue;
            int face = (Byte) side;
            GregTechCover cover = covers.get(tag.get("id"));
            if (face < 0 || face >= 6 || cover == null) continue;
            if (sides == null) sides = new GregTechCover[6];
            sides[face] = cover;
        }
        if (sides == null) return base;
        GregTechPipe pipe = pipes.get(id);
        return pipe == null ? GregTechCover.overlay(base, sides, false) : pipe.cover(base, sides, context);
    }

    private CustomRendererData uncovered(int id, MapDataContext context, int[] dyes) {
        Machine machine = machines.get(id);
        if (machine == null) {
            GregTechPipe pipe = pipes.get(id);
            return pipe == null ? null : pipe.get(context, color(context), dyes);
        }
        Object front = context.getBlockTileEntityField("mMainFacing");
        Object facing = context.getBlockTileEntityField("mFacing");
        // GregTech saves the inverse of isAllowedToWork in mWorks
        boolean allowed = objectToInt(context.getBlockTileEntityField("mWorks"), 0) == 0;
        int[][] pair = machine.poses.get((front == null ? "" : front) + "/" + facing + "/" + allowed);
        if (pair == null) return null;
        int[] faces = pair[objectToInt(context.getBlockTileEntityField("mActive"), 0) == 0 ? 0 : 1];
        int color = color(context);
        int[][] casing = machine.hatch ? casings.get(casing(context)) : null;
        int[][] tiles = new int[6][];
        for (int f = 0; f < 6; f++) {
            int[][] stack = stacks.get(machine.stacks[faces[f]]);
            int[] layers = stack[stack.length == 1 ? 0 : color];
            if (casing == null) tiles[f] = layers;
            else if (layers.length == 1) tiles[f] = casing[f];
            else {
                int[] base = casing[f];
                tiles[f] = Arrays.copyOf(base, base.length + layers.length - 1);
                System.arraycopy(layers, 1, tiles[f], base.length, layers.length - 1);
            }
        }
        return new CustomRendererData(cube, new SimpleColorMultiplier(color == 0 ? 0xffffff : dyes[color - 1]), f -> tiles[f]);
    }

    private static int color(MapDataContext context) {
        int color = objectToInt(context.getBlockTileEntityField("mColor"), 0);
        return color < 0 || color > 16 ? 0 : color;
    }

    private static int casing(MapDataContext context) {
        Object index = context.getBlockTileEntityField("textureIndex");
        String page = index == null ? "mTexturePage" : "texturePage";
        if (index == null) index = context.getBlockTileEntityField("mMachineBlock");
        return objectToInt(context.getBlockTileEntityField(page), 0) << 7 | (objectToInt(index, 0) & 127);
    }

    static int[] indices(String list, int limit) {
        int[] ids = Arrays.stream(list.split(",", -1)).mapToInt(Integer::parseInt).toArray();
        for (int id : ids) if (id < 0 || id >= limit) throw new IllegalArgumentException();
        return ids;
    }

    private static void read(String name, Consumer<String[]> parse) {
        String path = "/assets/gwm/gregtech/" + name + ".txt";
        InputStream file = GregTechModels.class.getResourceAsStream(path);
        if (file == null) throw new IllegalArgumentException("Missing " + path);
        try (BufferedReader in = new BufferedReader(new InputStreamReader(file, StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                try {
                    parse.accept(line.split("\t", -1));
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("Invalid row in " + path + ": " + line, e);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
