package org.dynmap.hdmap.renderer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.dynmap.hdmap.PatchSpill.Reach;
import org.dynmap.renderer.CustomRenderer;
import org.dynmap.renderer.MapDataContext;
import org.dynmap.renderer.RenderPatch;
import org.dynmap.renderer.RenderPatchFactory;
import org.dynmap.renderer.RenderPatchFactory.SideVisible;

/**
 * Draws a block with a model captured from the client, chosen by the saved fields of the tile entity.
 * The models are in {@code assets/gwm/tiles/<family>.txt}, one patch per line with these columns separated by tabs:
 * <ol>
 * <li>poses with this patch, separated by commas. A pose is the values of the fields separated by slashes, with ~ for a field
 * that is not saved</li>
 * <li>patch index for the textures of the block</li>
 * <li>limit of U + V: 100 for a parallelogram, 1 for a triangle</li>
 * <li>X, Y, Z, texture U and texture V for each of the origin, the U end and the V end</li>
 * <li>visible side: T for top, B for bottom, D for both</li>
 * </ol>
 * A pose without a model is drawn as the first one in the file.
 */
public final class CapturedTileRenderer extends CustomRenderer {
    private static final int COLUMNS = 19;
    private static final Map<String, Map<String, Reach>> FAMILIES = new ConcurrentHashMap<>();

    private String[] fields;
    private Map<String, Reach> models;
    private Reach fallback;
    private int maxPatches;
    private int maxReach;

    @Override
    public boolean initializeRenderer(RenderPatchFactory factory, int blockId, int dataMask, Map<String, String> args) {
        if (!super.initializeRenderer(factory, blockId, dataMask, args)) return false;
        String family = args.get("family");
        if (family == null || !args.containsKey("fields")) return false;
        fields = args.get("fields").split("/");
        Map<String, Reach> named = FAMILIES.computeIfAbsent(family, name -> load(name, factory));
        models = named;
        fallback = named.values().iterator().next();
        for (Reach model : named.values()) {
            maxPatches = Math.max(maxPatches, model.patches.length);
            maxReach = Math.max(maxReach, model.distance());
        }
        return true;
    }

    @Override
    public int getMaximumReach() {
        return maxReach;
    }

    /** Return the largest number of patches a ray can hit, which sizes the hit buffers of the raytracer. */
    @Override
    public int getMaximumTextureCount() {
        return maxPatches;
    }

    @Override
    public String[] getTileEntityFieldsNeeded() {
        return fields;
    }

    @Override
    public RenderPatch[] getRenderPatchList(MapDataContext context) {
        return getReach(context).patches;
    }

    @Override
    public Reach getReach(MapDataContext context) {
        StringBuilder pose = new StringBuilder();
        for (String field : fields) {
            Object value = context.getBlockTileEntityField(field);
            if (pose.length() > 0) pose.append('/');
            pose.append(value == null ? "~" : value);
        }
        return models.getOrDefault(pose.toString(), fallback);
    }

    private static Map<String, Reach> load(String family, RenderPatchFactory factory) {
        String path = "/assets/gwm/tiles/" + family + ".txt";
        InputStream file = CapturedTileRenderer.class.getResourceAsStream(path);
        if (file == null) throw new IllegalArgumentException("Missing " + path);
        Map<String, List<RenderPatch>> patches = new LinkedHashMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(file, StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                String[] row = line.split("\t");
                RenderPatch patch = row.length == COLUMNS ? parse(row, factory) : null;
                if (patch == null) throw new IllegalArgumentException("Invalid patch in " + path + ": " + line);
                for (String pose : row[0].split(",")) patches.computeIfAbsent(pose, key -> new ArrayList<>()).add(patch);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, Reach> models = new LinkedHashMap<>();
        patches.forEach((pose, list) -> models.put(pose, new Reach(list.toArray(new RenderPatch[0]))));
        return models;
    }

    /** Return the patch in a line of the file, or null when a coordinate is out of range. */
    private static RenderPatch parse(String[] row, RenderPatchFactory factory) {
        double[] p = new double[COLUMNS - 1];
        for (int i = 2; i < p.length; i++) p[i] = Double.parseDouble(row[i]);
        SideVisible side = row[18].equals("T") ? SideVisible.TOP : row[18].equals("B") ? SideVisible.BOTTOM : SideVisible.BOTH;
        return factory.getPatchExplTexCoords(p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12],
            p[13], p[14], p[15], p[16], p[17], p[2], side, Integer.parseInt(row[1]));
    }
}
