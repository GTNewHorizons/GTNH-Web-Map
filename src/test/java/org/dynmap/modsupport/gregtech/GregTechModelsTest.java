package org.dynmap.modsupport.gregtech;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.dynmap.renderer.CustomRendererData;
import org.dynmap.renderer.MapDataContext;
import org.dynmap.utils.PatchDefinitionFactory;
import org.junit.BeforeClass;
import org.junit.Test;

public class GregTechModelsTest {
    private static final Path TABLES = Paths.get("src/main/resources/assets/gwm/gregtech");
    private static final Map<Integer, String> textures = new HashMap<>();
    private static final Map<Integer, String> names = new HashMap<>();
    private static GregTechModels models;

    @BeforeClass
    public static void load() throws IOException {
        for (String line : Files.readAllLines(TABLES.resolve("machines.txt"))) {
            String[] row = line.split("\t");
            assertNull(names.put(Integer.parseInt(row[0]), row[1]));
        }
        models = new GregTechModels(new PatchDefinitionFactory(), names::get, (flags, resource) -> {
            int tile = MachineTexture.load(flags, resource);
            textures.put(tile, flags + " " + resource.substring(resource.lastIndexOf('/') + 1, resource.length() - 4));
            return tile;
        });
    }

    @Test
    public void mainFacingAndOutputMoveIndependently() {
        CustomRendererData furnace = draw(103, "mMainFacing", 2, "mFacing", (short) 5, "mActive", (byte) 1);
        assertArrayEquals(new String[] { "dye MACHINE_BRONZEBRICKS_SIDE", "plain OVERLAY_FRONT_STEAM_FURNACE_ACTIVE",
            "glow OVERLAY_FRONT_STEAM_FURNACE_ACTIVE_GLOW" }, face(furnace, 2));
        assertEquals("plain OVERLAY_PIPE_OUT", face(furnace, 5)[1]);
        assertEquals("plain OVERLAY_FRONT_STEAM_FURNACE", face(draw(103, "mMainFacing", 2, "mFacing", 4), 2)[1]);
        assertEquals("plain OVERLAY_ENERGY_IN_LV", face(draw(20, "mFacing", 2, "mWorks", (byte) 0), 2)[1]);
        assertEquals("plain OVERLAY_ENERGY_OUT_LV", face(draw(20, "mFacing", 2, "mWorks", (byte) 1), 2)[1]);
    }

    @Test
    public void paintLeavesTheMultiblockCasingAlone() {
        CustomRendererData hatch = draw(50, "mFacing", 2, "texturePage", 1, "textureIndex", 0, "mColor", (byte) 1);
        assertArrayEquals(new String[] { "plain MACHINE_COIL_CUPRONICKEL_BACKGROUND", "plain OVERLAY_PIPE_IN",
            "plain OVERLAY_PIPE_COLOR_BLACK", "plain FLUID_IN_SIGN" }, face(hatch, 2));
        assertEquals("dye MACHINE_ULV_SIDE", face(draw(50, "mFacing", 2), 2)[0]);
        CustomRendererData beam = draw(3014, "mFacing", 2, "textureIndex", 1, "mColor", (byte) 1);
        assertArrayEquals(new String[] { "plain MACHINE_LV_SIDE", "dye OVERLAY_BO_SIDES", "plain BO_CONN" }, face(beam, 2));
        assertEquals(0x202020, beam.getCustomColorMultiplier(2, 1).getColorMultiplier(null));
        CustomRendererData maintenance = draw(90, "mFacing", 2, "mWorks", 1, "textureIndex", 52);
        assertArrayEquals(new String[] { "plain/v MACHINE_CASING_FUSION_GLASS_YELLOW", "glow/v MACHINE_CASING_FUSION_GLASS_YELLOW_GLOW",
            "plain/v OVERLAY_MAINTENANCE", "plain/v OVERLAY_DUCTTAPE" }, face(maintenance, 2));
    }

    @Test
    public void reassignedIdDoesNotUseTheCapture() {
        GregTechModels changed = new GregTechModels(new PatchDefinitionFactory(), id -> "different.machine", (flags, resource) -> 0);
        assertNull(changed.get(50, context("mFacing", 2), null));
    }

    @Test
    public void everyMachineResolvesAllItsPoses() throws IOException {
        Map<String, String> poses = new HashMap<>();
        for (String line : Files.readAllLines(TABLES.resolve("patterns.txt"))) {
            String[] row = line.split("\t");
            poses.merge(row[0], row[1], (a, b) -> a + "," + b);
        }
        assertFalse(names.isEmpty());
        for (String line : Files.readAllLines(TABLES.resolve("machines.txt"))) {
            String[] row = line.split("\t");
            for (String pose : poses.get(row[2]).split(",")) {
                String[] fields = pose.split("/");
                for (int active = 0; active < 2; active++) {
                    CustomRendererData data = draw(Integer.parseInt(row[0]), "mMainFacing", fields[0].isEmpty() ? null : Integer.valueOf(fields[0]),
                        "mFacing", Short.valueOf(fields[1]), "mWorks", Boolean.parseBoolean(fields[2]) ? 0 : 1, "mActive", active);
                    assertNotNull(data);
                    for (int f = 0; f < 6; f++) {
                        for (int tile : data.getCustomTextureMapper().getTextureLayersForPatchId(f)) assertTrue(textures.containsKey(tile));
                    }
                }
            }
        }
    }

    private static String[] face(CustomRendererData data, int face) {
        return Arrays.stream(data.getCustomTextureMapper().getTextureLayersForPatchId(face)).mapToObj(textures::get).toArray(String[]::new);
    }

    private static CustomRendererData draw(int id, Object... fields) {
        return models.get(id, context(fields), new int[] { 0x202020 });
    }

    private static MapDataContext context(Object... saved) {
        Map<Object, Object> fields = new HashMap<>();
        for (int i = 0; i < saved.length; i += 2) fields.put(saved[i], saved[i + 1]);
        return (MapDataContext) Proxy.newProxyInstance(GregTechModelsTest.class.getClassLoader(),
            new Class<?>[] { MapDataContext.class }, (proxy, method, args) -> fields.get(args[0]));
    }
}
