package org.dynmap.hdmap;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Proxy;
import java.util.Collections;

import org.dynmap.ConfigurationNode;
import org.dynmap.DynmapCore;
import org.dynmap.hdmap.TexturePack.BlockTransparency;
import org.dynmap.hdmap.TexturePack.HDTextureMap;
import org.dynmap.renderer.RenderPatch;
import org.dynmap.renderer.RenderPatchFactory.SideVisible;
import org.dynmap.utils.BlockStep;
import org.dynmap.utils.LightLevels;
import org.dynmap.utils.MapIterator;
import org.junit.Before;
import org.junit.Test;

public class IsoHDPerspectiveTest {
    private static final int LAMP = 200;

    private final int[] position = new int[3];
    private int lampData;

    @Before
    public void reset() {
        HDTextureMap.initializeTable();
    }

    @Test
    public void flatMapShowsAPostWithEdgesBetweenPixels() {
        IsoHDPerspective.OurPerspectiveState state = flatMapState();
        RenderPatch[] post = {
            HDBlockModels.getPatchDefinitionFactory().getPatch(0, 1, 0, 1, 1, 0, 0, 1, 1, 0.375, 0.625, 0.375, 0.625, SideVisible.BOTH, 0) };
        int hits = 0;
        for (int px = -4; px < 4; px++) {
            for (int py = -4; py < 4; py++) {
                state.aim(px, py, 2, -1);
                if (state.handlePatches(post, new HDShaderState[] { opaque() }, new boolean[1])) hits++;
            }
        }
        assertEquals("a quarter block wide post covers one pixel", 1, hits);
    }

    @Test
    public void lightDependsOnTheMetadataOfTheBlock() {
        define(1, BlockTransparency.TRANSPARENT);
        define(2, BlockTransparency.OPAQUE);
        IsoHDPerspective.OurPerspectiveState state = flatMapState();
        LightLevels light = new LightLevels();

        lampData = 0;
        state.getLightLevels(light);
        assertEquals("a transparent state is lit by its own light", 0, light.sky);

        lampData = 1;
        state.getLightLevels(light);
        assertEquals("an opaque state is lit by the block above it", 1, light.sky);
    }

    private static void define(int databits, BlockTransparency transparency) {
        new HDTextureMap(Collections.singletonList(LAMP), databits, new int[6], null, transparency, false, 0, null, "test", true).addToTable();
    }

    private IsoHDPerspective.OurPerspectiveState flatMapState() {
        ConfigurationNode config = new ConfigurationNode();
        config.put("name", "test");
        config.put("azimuth", 180.0);
        config.put("inclination", 90.0);
        config.put("scale", 4);
        return new IsoHDPerspective(new DynmapCore(), config).new OurPerspectiveState(world(), null, false, 0);
    }

    /** One lamp in the air. The sky light of a block equals its Y coordinate. */
    private MapIterator world() {
        return (MapIterator) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { MapIterator.class }, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getWorldHeight": return 256;
                case "getY":
                case "getBlockSkyLight": return position[1];
                case "getBlockEmittedLight": return 0;
                case "getBlockTypeID": return position[1] == 0 ? LAMP : 0;
                case "getBlockData": return position[1] == 0 ? lampData : 0;
                case "stepPosition": move((BlockStep) args[0]); return null;
                case "unstepPosition": move(((BlockStep) args[0]).opposite()); return null;
                default: throw new AssertionError(method);
            }
        });
    }

    private void move(BlockStep step) {
        position[0] += step.xoff;
        position[1] += step.yoff;
        position[2] += step.zoff;
    }

    private static HDShaderState opaque() {
        return (HDShaderState) Proxy.newProxyInstance(HDShaderState.class.getClassLoader(), new Class<?>[] { HDShaderState.class },
            (proxy, method, args) -> true);
    }
}
