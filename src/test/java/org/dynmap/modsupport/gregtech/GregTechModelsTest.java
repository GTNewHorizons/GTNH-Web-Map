package org.dynmap.modsupport.gregtech;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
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
import org.dynmap.renderer.RenderPatch;
import org.dynmap.utils.PatchDefinition;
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
        for (String table : new String[] { "machines.txt", "pipes.txt" }) {
            for (String line : Files.readAllLines(TABLES.resolve(table))) {
                String[] row = line.split("\t");
                assertNull(names.put(Integer.parseInt(row[0]), row[1]));
            }
        }
        models = new GregTechModels(new PatchDefinitionFactory(), names::get,
            name -> name.equals("gregtech:gt.metaitem.01") ? 1234 : -1, (flags, resource) -> {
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
        GregTechModels changed = new GregTechModels(new PatchDefinitionFactory(), id -> "different.machine",
            name -> -1, (flags, resource) -> 0);
        assertNull(changed.get(50, context("mFacing", 2), null));
        assertNull(changed.get(1206, context("mConnections", 5), null));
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

    @Test
    public void capturedPipesShareMeshesAndKeepUnpaintedOverlays() {
        CustomRendererData cable = draw(1206, "mConnections", 5);
        assertArrayEquals(new String[] { "dye wire", "dye INSULATION_TINY" }, face(cable, 0));
        assertArrayEquals(new String[] { "dye INSULATION_FULL" }, face(cable, 1));
        CustomRendererData copper = draw(5110, "mConnections", 5, "mColor", (byte) 1);
        assertSame(cable.getCustomMesh(), copper.getCustomMesh());
        assertArrayEquals(new String[] { "dye pipeTiny" }, face(copper, 2));
        assertArrayEquals(new String[] { "dye pipeSide" }, face(copper, 3));
        assertEquals(0x202020, copper.getCustomColorMultiplier(2, 0).getColorMultiplier(null));
        assertArrayEquals(new String[] { "dye pipeTiny", "plain PIPE_RESTRICTOR" }, face(draw(5594, "mColor", 1), 0));
        assertEquals(0xff5050fa, draw(1200, "mColor", 17).getCustomColorMultiplier(0, 0).getColorMultiplier(null));
        assertEquals(0xff000000, draw(4976).getCustomColorMultiplier(0, 0).getColorMultiplier(null));
        assertSame(draw(5115).getCustomMesh(), draw(5115, "mConnections", 63).getCustomMesh());
    }

    @Test
    public void pipeMasksSelectTheExposedFacesAndBothEndsOfASingleConnection() {
        GregTechPipe pipe = pipe("250\t0\t1\t404040\t5050fa");
        for (int mask = 0; mask < 64; mask++) {
            CustomRendererData data = pipe.get(context("mConnections", (byte) mask), 0, null);
            int count = Integer.bitCount(mask);
            boolean straight = mask == 3 || mask == 12 || mask == 48;
            assertEquals(straight ? 6 : 6 + 4 * count, data.getCustomMesh().length);
            for (int face = 0; face < 6; face++) {
                boolean end = count == 0 || (mask & (1 << face)) != 0 || (count == 1 && Integer.numberOfTrailingZeros(mask) / 2 == face / 2);
                assertArrayEquals(end ? new int[] { 11, 12 } : new int[] { 10 },
                    data.getCustomTextureMapper().getTextureLayersForPatchId(face));
            }
        }
        assertSame(pipe.get(context("mConnections", (byte) -1), 0, null).getCustomMesh(),
            pipe.get(context("mConnections", 63), 0, null).getCustomMesh());
    }

    @Test
    public void paintReplacesInsulationButLeavesTheConductorAlone() {
        GregTechPipe cable = pipe("250\t0\t1\t404040\t5050fa");
        MapDataContext down = context("mConnections", (byte) 1);
        CustomRendererData bare = cable.get(down, 0, null);
        assertEquals(0xff404040, bare.getCustomColorMultiplier(2, 0).getColorMultiplier(null));
        CustomRendererData painted = cable.get(down, 1, new int[] { 0x202020 });
        assertEquals(0xff5050fa, painted.getCustomColorMultiplier(0, 0).getColorMultiplier(null));
        assertEquals(0x202020, painted.getCustomColorMultiplier(0, 1).getColorMultiplier(null));
        assertEquals(0x202020, painted.getCustomColorMultiplier(2, 0).getColorMultiplier(null));
    }

    @Test
    public void westArmMirrorsBottomTextureWithinItsOwnBounds() {
        GregTechPipe pipe = pipe("250\t0\t1\t404040\t5050fa");
        RenderPatch[] mesh = pipe.get(context("mConnections", 16), 0, null).getCustomMesh();
        PatchDefinition bottom = (PatchDefinition) Arrays.stream(mesh)
            .filter(p -> p.getTextureIndex() == 0 && ((PatchDefinition) p).umin == 0).findFirst().get();
        assertEquals(0.375, bottom.y0, 0);
        assertEquals(0.375, bottom.umax, 0);
        assertEquals(0.375, bottom.x0, 0);
        assertEquals(-0.625, bottom.xu, 0);
    }

    @Test
    public void invalidPipeRowsAreRejected() {
        for (String row : new String[] { "0\t0\t1\tffffff", "1001\t0\t1\tffffff", "250\t0\t2\tffffff",
            "250\t0\t1\tfff", "250\t0\t0\t404040\t5050fa", "250\t0\t1" }) {
            assertThrows(row, IllegalArgumentException.class, () -> pipe(row));
        }
    }

    @Test
    public void machinePaintAndCoverTintStayOnTheirOwnLayers() {
        CustomRendererData data = draw(1, "mFacing", 2, "mColor", 1, "gt.covers", Arrays.asList(cover(2, 17489), cover(3, 32610)));
        assertArrayEquals(new String[] { "dye MACHINE_BRONZE_SIDE", "dye block1" }, face(data, 2));
        assertEquals(0x202020, data.getCustomColorMultiplier(2, 0).getColorMultiplier(null));
        assertEquals(0xffff8448, data.getCustomColorMultiplier(2, 1).getColorMultiplier(null));
        assertArrayEquals(new String[] { "dye MACHINE_BRONZE_SIDE", "plain OVERLAY_PUMP" }, face(data, 3));
        assertNull(data.getCustomColorMultiplier(3, 1));
    }

    @Test
    public void pipePlateOpensOnlyAtAConnectionAndOmitsSharedEdges() {
        CustomRendererData closed = draw(5110, "gt.covers", Arrays.asList(cover(3, 32610)));
        assertEquals(12, closed.getCustomMesh().length);
        assertEquals(1, patches(closed, 27));
        assertArrayEquals(new String[] { "plain MACHINE_LV_SIDE", "plain OVERLAY_PUMP" }, face(closed, 27));
        assertArrayEquals(new String[] { "plain MACHINE_LV_TOP", "plain OVERLAY_PUMP" }, face(closed, 25));
        CustomRendererData open = draw(5110, "mConnections", 8, "gt.covers", Arrays.asList(cover(3, 32610), cover(1, 17489)));
        assertEquals(4, patches(open, 27));
        assertEquals(1, patches(open, 26));
        assertEquals(0, patches(open, 25));
        assertEquals(0, patches(open, 15));
        assertEquals(0xffff8448, open.getCustomColorMultiplier(13, 0).getColorMultiplier(null));
    }

    @Test
    public void fullWidthPipeKeepsItsMeshAndUsesThePipeCoverStack() {
        CustomRendererData covered = draw(5115, "gt.covers", Arrays.asList(cover(1, 32610)));
        assertSame(draw(5115).getCustomMesh(), covered.getCustomMesh());
        assertArrayEquals(new String[] { "dye pipeQuadruple", "plain MACHINE_LV_TOP", "plain OVERLAY_PUMP" }, face(covered, 1));
    }

    @Test
    public void absentUnknownAndMalformedCoversKeepTheBarePipe() {
        CustomRendererData bare = draw(5110);
        CustomRendererData ignored = draw(5110, "gt.covers", Arrays.asList(cover(3, 32577), cover(6, 32610), "bad", null));
        assertSame(bare.getCustomMesh(), ignored.getCustomMesh());
        assertSame(bare.getCustomTextureMapper().getTextureLayersForPatchId(3),
            ignored.getCustomTextureMapper().getTextureLayersForPatchId(3));
    }

    private static long patches(CustomRendererData data, int id) {
        return Arrays.stream(data.getCustomMesh()).filter(p -> p.getTextureIndex() == id).count();
    }

    private static Map<String, Object> cover(int side, int meta) {
        Map<String, Object> tag = new HashMap<>();
        tag.put("s", (byte) side);
        tag.put("id", 1234 | meta << 16);
        return tag;
    }

    private static GregTechPipe pipe(String fields) {
        return new GregTechPipe(("1\tpipe\t" + fields).split("\t"), Arrays.asList(new int[][] { { 10 } },
            new int[][] { { 11, 12 } }), new PatchDefinitionFactory(), new HashMap<>(), new HashMap<>());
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
