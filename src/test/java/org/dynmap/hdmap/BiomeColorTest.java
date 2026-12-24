package org.dynmap.hdmap;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.biome.BiomeGenBase;

import org.dynmap.ConfigurationNode;
import org.dynmap.DynmapCore;
import org.dynmap.common.BiomeMap;
import org.dynmap.forge.ChunkSnapshot;
import org.junit.Test;

public class BiomeColorTest {

    @Test
    public void biomesSharingANameGetTheSameColor() {
        new BiomeGenBase(200) {}.setBiomeName("Shared");
        new BiomeGenBase(201) {}.setBiomeName("Shared");
        String line = "biome:gwm_id=Shared,grassColorMult=1123456";
        TexturePack.loadTextureFile(new ByteArrayInputStream(line.getBytes(StandardCharsets.US_ASCII)), "test-texture.txt",
            new ConfigurationNode(), new DynmapCore(), "test");
        assertEquals(0x123456, BiomeMap.byBiomeID(200).getModifiedGrassMultiplier(0));
        assertEquals(0x123456, BiomeMap.byBiomeID(201).getModifiedGrassMultiplier(0));
    }

    @Test
    public void chunkKeepsBiomeIdsAbove255() {
        byte[] biomes = new byte[512];
        biomes[0] = 300 & 0xFF;
        biomes[1] = 300 >> 8;
        NBTTagCompound chunk = new NBTTagCompound();
        chunk.setByteArray("Biomes16v2", biomes);
        BiomeMap biome = new BiomeMap(300, "Ice River");
        assertEquals(biome, BiomeMap.byBiomeID(new ChunkSnapshot(chunk, 256).getBiome(0, 0)));
    }
}
