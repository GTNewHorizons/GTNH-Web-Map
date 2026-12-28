package org.dynmap.hdmap;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.dynmap.ConfigurationNode;
import org.dynmap.DynmapCore;
import org.dynmap.DynmapWorld;
import org.dynmap.renderer.CustomRenderer;
import org.dynmap.renderer.CustomRendererData;
import org.dynmap.renderer.MapDataContext;
import org.dynmap.renderer.RenderPatch;
import org.dynmap.renderer.RenderPatchFactory.SideVisible;
import org.dynmap.utils.BlockStep;
import org.dynmap.utils.MapChunkCache;
import org.dynmap.utils.MapIterator;
import org.dynmap.utils.TileFlags.TileCoord;
import org.dynmap.utils.VisibilityLimit;
import org.junit.Before;
import org.junit.Test;

public class PatchSpillTest {
    private static final int STONE = 1, WIDE = 100, TALL = 101, FLAT = 102, HALF = 103;
    private static final int TILE = 104, DRAWER = 105, MAPPED = 106;

    private final Map<List<Integer>, Integer> blocks = new HashMap<>();
    private final Map<List<Integer>, Integer> poses = new HashMap<>();
    private final List<String> hits = new ArrayList<>();
    private final ConfigurationNode config = new ConfigurationNode();
    private boolean nether;
    private final int[] position = new int[3];

    @Before
    public void loadModels() {
        String models = "patch:id=wide,Ox=-1,Oy=0.5,Ux=1.5,Uy=0.5,Vx=-1,Vy=0.5,Vz=1,visibility=both\n"
            + "patch:id=flat,Oy=0.75,Ux=1,Uy=0.75,Vx=0,Vy=0.75,Vz=1,visibility=both\n"
            + "patchblock:id=" + WIDE + ",data=1,patch0=wide\n"
            + "customblock:id=" + WIDE + ",data=0,class=" + MappedTile.class.getName() + "\n"
            + "customblock:id=" + TALL + ",data=0,class=" + MappedTile.class.getName() + "\n"
            + "patchblock:id=" + FLAT + ",data=0,patch0=flat\n"
            + "customblock:id=" + TILE + ",data=0,class=org.dynmap.hdmap.renderer.CapturedTileRenderer,fields=Pose,family=spill-test\n"
            + "customblock:id=" + DRAWER + ",data=0,class=org.dynmap.hdmap.renderer.CapturedTileRenderer,fields=Dir/Rot,family=StorageDrawers-full\n"
            + "customblock:id=" + MAPPED + ",data=0,class=" + MappedTile.class.getName() + "\n"
            + "block:id=" + HALF + ",data=0,scale=2\nlayer:0\n**\n**\n";
        HDBlockModels.loadModelFile(new ByteArrayInputStream(models.getBytes(StandardCharsets.US_ASCII)), "test-models.txt",
            config, new DynmapCore(), "test");
    }

    @Test
    public void onlyOptedInRenderersAreIndexed() {
        assertNull(HDBlockModels.getSpillRenderer(FLAT, 0));
        assertNull(HDBlockModels.getSpillRenderer(WIDE, 1));
        assertEquals(1, HDBlockModels.getSpillRenderer(WIDE, 0).getMaximumReach());
    }

    @Test
    public void sectionScanRetainsOffsetsAndFiltersPosesWithoutSpillRenderers() {
        IntStream.Builder found = IntStream.builder();
        int[] ids = { WIDE, 0, FLAT, WIDE, 65536, TALL };
        HDBlockModels.collectSpillingBlocks(ids, new short[] { 0, 0, 0, 1, 0, 0 }, 4096, found);
        assertArrayEquals(new int[] { 4096, 4101 }, found.build().toArray());
    }

    @Test
    public void nullMeshDoesNotReachAnotherCell() {
        assertEquals(0, new MappedTile().getReach(world()).distance());
    }

    @Test
    public void clippedTriangleReachesTheCellAtItsLowerRightCorner() {
        RenderPatch triangle = HDBlockModels.getPatchDefinitionFactory().getPatch(
            0, 0.5, 0, 2, 0.5, 0, 0, 0.5, 1, 0, 1, 0.25, 1, 1, SideVisible.BOTH, 0);
        PatchSpill spill = new PatchSpill(0, 0, 2, 2, 4);
        spill.add(15, 15, 15, new PatchSpill.Reach(new RenderPatch[] { triangle }));
        assertSame(triangle, spill.getSection(1, 0, 0)[PatchSpill.index(16, 15, 15)].patches[0]);
    }

    @Test
    public void tileUpdatesCoverBothEdgesOfTheReachAtEachScale() {
        config.put("name", "test");
        config.put("inclination", 90.0);
        config.put("azimuth", 90.0);
        config.put("scale", 16);
        IsoHDPerspective view = new IsoHDPerspective(new DynmapCore(), config);
        assertTrue(view.getTileCoords(null, 17, 16, 33).contains(new TileCoord(-4, -2)));
        assertTrue(view.getTileCoords(null, 17, 16, 33, 1).contains(new TileCoord(-2, -1)));
        assertTrue(view.getTileCoords(null, 14, 16, 30, 14, 16, 30).contains(new TileCoord(-5, -3)));
        assertTrue(view.getTileCoords(null, 14, 16, 30, 14, 16, 30, 1).contains(new TileCoord(-3, -2)));
    }

    @Test
    public void firstAirCellBelowTheCeilingCanContainAnotherBlocksPatch() {
        nether = true;
        place(15, 40, 16, STONE);
        place(16, 39, 16, WIDE);
        assertHits(15.5, 16.5, "16,39,16");
    }

    @Test
    public void eachCellGetsOnlyThePatchesThatReachIt() {
        RenderPatch east = HDBlockModels.getPatchDefinitionFactory().getPatch(
            1.25, 0.5, 0, 1.75, 0.5, 0, 1.25, 0.5, 1, 100, SideVisible.BOTH, 7);
        RenderPatch above = HDBlockModels.getPatchDefinitionFactory().getPatch(
            0, 1.5, 0, 1, 1.5, 0, 0, 1.5, 1, 100, SideVisible.BOTH, 9);
        PatchSpill.Reach reach = new PatchSpill.Reach(new RenderPatch[] { east, above });
        PatchSpill spill = new PatchSpill(0, 0, 2, 2, 4);
        spill.add(15, 15, 15, reach);

        assertEquals(0, spill.getSection(0, 0, 0)[PatchSpill.index(15, 15, 15)].patches.length);
        PatchSpill.Owner right = spill.getSection(1, 0, 0)[PatchSpill.index(16, 15, 15)];
        PatchSpill.Owner top = spill.getSection(0, 1, 0)[PatchSpill.index(15, 16, 15)];
        assertEquals(1, right.patches.length);
        assertSame(east, right.patches[0]);
        assertEquals(1, top.patches.length);
        assertSame(above, top.patches[0]);
        assertNull(spill.getSection(1, 1, 0));
    }

    @Test
    public void neighboringCellUsesTheCapturedPatchAndItsOwnersFields() {
        place(16, 16, 16, TILE);
        poses.put(Arrays.asList(16, 16, 16), 1);
        assertHits(15.5, 16.5, "16,16,16 patch 7 pose 1");
    }

    @Test
    public void onlyTheExtendedPoseReachesTheNextCell() {
        place(16, 16, 16, TILE);
        place(16, 16, 17, TILE);
        poses.put(Arrays.asList(16, 16, 16), 1);
        poses.put(Arrays.asList(16, 16, 17), 0);
        assertHits(14.5, 16.5, "16,16,16 patch 7 pose 1");
        assertHits(15.5, 17.5);
        assertHits(16.5, 17.5, "16,16,17 patch 3 pose 0");
        assertEquals(2, HDBlockModels.getMaxReach());
    }

    @Test
    public void repeatedPosesShareReachAndLocalPosesAddNoOwner() {
        CustomRenderer renderer = HDBlockModels.getSpillRenderer(TILE, 0);
        MapIterator iter = world();
        poses.put(Arrays.asList(16, 16, 16), 1);
        poses.put(Arrays.asList(16, 16, 17), 1);
        iter.initialize(16, 16, 16);
        PatchSpill.Reach reach = renderer.getReach(iter);
        iter.initialize(16, 16, 17);
        assertSame(reach, renderer.getReach(iter));

        poses.put(Arrays.asList(16, 16, 17), 0);
        PatchSpill spill = new PatchSpill(0, 0, 2, 2, 4);
        spill.add(16, 16, 17, renderer.getReach(iter));
        assertTrue(spill.isEmpty());
        assertNull(spill.getSection(1, 1, 1));
        spill.add(16, 16, 16, reach);
        assertFalse(spill.isEmpty());
    }

    @Test
    public void rendererWithNoExtendedPosesIsSkipped() {
        assertNotNull(HDBlockModels.getModelsForScale(16).getCustomBlockModel(DRAWER, 0).render);
        assertNull(HDBlockModels.getSpillRenderer(DRAWER, 0));
    }

    /** Two tiles share a mesh but map the patch to different textures. */
    public static class MappedTile extends CustomRenderer {
        private final RenderPatch[] patches = {
            HDBlockModels.getPatchDefinitionFactory().getPatch(-1, 0.5, 0, 0, 0.5, 0, -1, 0.5, 1, 100, SideVisible.BOTH, 0) };

        private final RenderPatch[] wide = {
            HDBlockModels.getPatchDefinitionFactory().getPatch(-1, 0.5, 0, 1.5, 0.5, 0, -1, 0.5, 1, 100, SideVisible.BOTH, 0) };
        private final RenderPatch[] tall = {
            HDBlockModels.getPatchDefinitionFactory().getPatch(0, 1.5, 0, 1, 1.5, 0, 0, 1.5, 1, 100, SideVisible.BOTH, 0) };

        @Override public int getMaximumReach() { return 1; }
        @Override public String[] getTileEntityFieldsNeeded() { return new String[] { "Pose" }; }
        @Override public RenderPatch[] getRenderPatchList(MapDataContext context) {
            switch (context.getBlockTypeID()) {
                case WIDE: return wide;
                case TALL: return tall;
                case MAPPED: return patches;
                default: return null;
            }
        }

        @Override
        public CustomRendererData getRenderData(MapDataContext context) {
            if (context.getBlockTypeID() != MAPPED) return super.getRenderData(context);
            int texture = (int) context.getBlockTileEntityField("Pose");
            return new CustomRendererData(patches, null, patch -> new int[] { texture });
        }
    }

    @Test
    public void neighboringHitUsesTheOwnersTextureMapper() {
        place(15, 16, 16, MAPPED);
        place(16, 16, 16, MAPPED);
        poses.put(Arrays.asList(15, 16, 16), 23);
        poses.put(Arrays.asList(16, 16, 16), 42);
        assertHits(15.5, 16.5, "16,16,16 texture 42");
    }

    @Test
    public void rayBesideTheBlockHitsItsModel() {
        place(16, 16, 16, WIDE);
        assertHits(15.5, 16.5, "16,16,16");
        assertHits(16.5, 16.5, "16,16,16");
        assertHits(17.25, 16.5, "16,16,16");
        assertHits(17.75, 16.5);
        assertHits(14.5, 16.5);
    }

    @Test
    public void modelAppearsInAnEmptySection() {
        place(16, 15, 16, TALL);
        assertHits(16.5, 16.5, "16,15,16");
    }

    @Test
    public void rayFindsOwnersAfterCrossingHorizontalChunkBoundaries() {
        // Keep the starting sections nonempty so the ray crosses each boundary one block at a time
        place(1, 20, 24, FLAT);
        place(24, 20, 24, FLAT);
        place(17, 16, 16, WIDE);
        place(17, 16, 15, WIDE);
        assertRayHits(14, 16.5, 18, 16.5, "17,16,16");
        assertRayHits(16.5, 18.5, 16.5, 13.5, "17,16,15");
    }

    @Test
    public void overlappingModelsAreHitFromTheClosestOne() {
        place(16, 16, 16, WIDE);
        place(15, 16, 16, FLAT);
        place(15, 14, 16, TALL);
        assertHits(15.5, 16.5, "15,16,16", "16,16,16", "15,14,16");
    }

    @Test
    public void fullBlockHidesAModelInsideIt() {
        place(16, 16, 16, WIDE);
        place(15, 16, 16, STONE);
        assertHits(15.5, 16.5, "15,16,16");
    }

    @Test
    public void modelIsDrawnOverASubmodel() {
        place(16, 16, 16, WIDE);
        place(15, 16, 16, HALF);
        assertHits(15.5, 16.5, "16,16,16", "15,16,16");
    }

    private void place(int x, int y, int z, int id) {
        blocks.put(Arrays.asList(x, y, z), id);
    }

    /** Trace a ray straight down and compare the blocks passed to the shader. Stone and submodels stop the ray. */
    private void assertHits(double x, double z, String... expected) {
        assertRayHits(x, z, x, z, expected);
    }

    private void assertRayHits(double x, double z, double endX, double endZ, String... expected) {
        PatchSpill spill = new PatchSpill(0, 0, 2, 2, 4);
        MapIterator iter = world();
        blocks.forEach((at, id) -> {
            CustomRenderer renderer = HDBlockModels.getSpillRenderer(id, 0);
            if (renderer == null) return;
            iter.initialize(at.get(0), at.get(1), at.get(2));
            spill.add(at.get(0), at.get(1), at.get(2), renderer.getReach(iter));
        });
        config.put("name", "test");
        config.put("inclination", 90.0);
        config.put("scale", 16);
        IsoHDPerspective.OurPerspectiveState state =
            new IsoHDPerspective(new DynmapCore(), config).new OurPerspectiveState(iter, spill, nether, 0);
        state.top.x = x;
        state.top.z = z;
        state.bottom.x = endX;
        state.bottom.z = endZ;
        state.top.y = 40;
        state.bottom.y = -0.5;
        state.direction.set(state.bottom);
        state.direction.subtract(state.top);
        hits.clear();
        state.raytrace(cache(), new HDShaderState[] { recorder() }, new boolean[1]);
        assertEquals(Arrays.asList(expected), hits);
    }

    private MapChunkCache cache() {
        return new MapChunkCache() {
            @Override
            public boolean isEmptySection(int sx, int sy, int sz) {
                return blocks.keySet().stream().noneMatch(at -> at.get(0) >> 4 == sx && at.get(1) >> 4 == sy && at.get(2) >> 4 == sz);
            }
            @Override public boolean setChunkDataTypes(boolean a, boolean b, boolean c, boolean d) { return true; }
            @Override public int loadChunks(int max) { return 0; }
            @Override public boolean isDoneLoading() { return true; }
            @Override public boolean isEmpty() { return false; }
            @Override public void unloadChunks() {}
            @Override public MapIterator getIterator(int x, int y, int z) { return world(); }
            @Override public void setHiddenFillStyle(HiddenChunkStyle style) {}
            @Override public void setVisibleRange(VisibilityLimit limit) {}
            @Override public void setHiddenRange(VisibilityLimit limit) {}
            @Override public DynmapWorld getWorld() { return null; }
        };
    }

    private HDShaderState recorder() {
        return (HDShaderState) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { HDShaderState.class },
            (proxy, method, args) -> {
                HDPerspectiveState state = (HDPerspectiveState) args[0];
                int id = state.getBlockTypeID();
                String hit = position[0] + "," + position[1] + "," + position[2];
                if (id == TILE) {
                    assertNotNull(state.getCustomRenderData());
                    hit += " patch " + state.getTextureIndex() + " pose " + state.getMapIterator().getBlockTileEntityField("Pose");
                } else if (id == MAPPED) {
                    hit += " texture " + state.getCustomRenderData().getCustomTextureMapper().getTextureLayersForPatchId(state.getTextureIndex())[0];
                }
                if (id != 0) hits.add(hit);
                return id == STONE || id == HALF;
            });
    }

    private MapIterator world() {
        return (MapIterator) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { MapIterator.class }, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getWorldHeight": return 64;
                case "initialize": for (int i = 0; i < 3; i++) position[i] = (int) args[i]; return null;
                case "stepPosition":
                    BlockStep step = (BlockStep) args[0];
                    position[0] += step.xoff;
                    position[1] += step.yoff;
                    position[2] += step.zoff;
                    return null;
                case "getBlockTypeID": return blocks.getOrDefault(Arrays.asList(position[0], position[1], position[2]), 0);
                case "getBlockData": return 0;
                case "getBlockKey": return ((long) position[0] << 32) | (position[1] << 16) | position[2];
                case "getBlockTileEntityField":
                    assertEquals("Pose", args[0]);
                    return poses.get(Arrays.asList(position[0], position[1], position[2]));
                default: throw new AssertionError(method);
            }
        });
    }
}
