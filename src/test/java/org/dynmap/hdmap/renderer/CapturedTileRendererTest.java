package org.dynmap.hdmap.renderer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.dynmap.renderer.MapDataContext;
import org.dynmap.renderer.RenderPatch;
import org.dynmap.utils.PatchDefinitionFactory;
import org.junit.Test;

public class CapturedTileRendererTest {
    private static final Pattern MODEL = Pattern.compile("customblock:id=([^,]+),(.*),class=.*CapturedTileRenderer,fields=(.+),family=(.+)");

    @Test
    public void savedFieldsChooseTheModel() {
        CapturedTileRenderer drawers = renderer("Dir/Rot", "StorageDrawers-full");
        RenderPatch[] north = draw(drawers, "Dir", (byte) 2, "Rot", (byte) 0);
        assertNotSame(north, draw(drawers, "Dir", (byte) 3, "Rot", (byte) 0));
        assertNotSame(draw(drawers, "Dir", 0, "Rot", 1), draw(drawers, "Dir", 0, "Rot", 2));
        assertArrayEquals("a rotation that is not saved counts as 0", north, draw(drawers, "Dir", (byte) 2));
    }

    @Test
    public void unknownPoseIsDrawnAsTheFirstOne() {
        CapturedTileRenderer generator = renderer("rotation", "ExtraUtilities-generator");
        RenderPatch[] first = draw(generator, "rotation", (byte) 0);
        assertSame(first, draw(generator, "rotation", (byte) 9));
        assertSame(first, draw(generator));
    }

    @Test
    public void everyPatchOfABundledModelHasATexture() throws IOException {
        int models = 0;
        for (Path file : files("src/main/resources/renderdata")) {
            if (!file.toString().endsWith("-models.txt")) continue;
            for (String line : Files.readAllLines(file)) {
                Matcher model = MODEL.matcher(line);
                if (!model.matches()) continue;
                models++;
                int patches = 0;
                for (String patch : Files.readAllLines(Paths.get("src/main/resources/assets/gwm/tiles", model.group(4) + ".txt"))) {
                    patches = Math.max(patches, Integer.parseInt(patch.split("\t")[1]) + 1);
                }
                renderer(model.group(3), model.group(4));
                List<String> textures = Files.readAllLines(Paths.get(file.toString().replace("-models.txt", "-texture.txt")));
                for (String data : model.group(2).split(",")) {
                    String block = "block:id=" + model.group(1) + "," + data + ",";
                    String last = ",patch" + (patches - 1) + "=";
                    assertTrue(file + " " + block + last, textures.stream().anyMatch(t -> t.startsWith(block) && t.contains(last)));
                }
            }
        }
        assertTrue(models > 0);
    }

    private static List<Path> files(String directory) throws IOException {
        try (Stream<Path> files = Files.list(Paths.get(directory))) {
            return files.collect(Collectors.toList());
        }
    }

    private static CapturedTileRenderer renderer(String fields, String family) {
        Map<String, String> args = new HashMap<>();
        args.put("fields", fields);
        args.put("family", family);
        CapturedTileRenderer renderer = new CapturedTileRenderer();
        assertTrue(renderer.initializeRenderer(new PatchDefinitionFactory(), 1, 1, args));
        return renderer;
    }

    private static RenderPatch[] draw(CapturedTileRenderer renderer, Object... saved) {
        Map<Object, Object> fields = saved.length == 0 ? Collections.emptyMap() : new HashMap<>();
        for (int i = 0; i < saved.length; i += 2) fields.put(saved[i], saved[i + 1]);
        return renderer.getRenderPatchList((MapDataContext) Proxy.newProxyInstance(CapturedTileRendererTest.class.getClassLoader(),
            new Class<?>[] { MapDataContext.class }, (proxy, method, args) -> {
                if (method.getName().equals("getBlockTileEntityField")) return fields.get(args[0]);
                throw new AssertionError(method);
            }));
    }
}
