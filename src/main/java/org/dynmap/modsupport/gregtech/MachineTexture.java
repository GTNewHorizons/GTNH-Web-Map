package org.dynmap.modsupport.gregtech;

import org.dynmap.hdmap.TexturePack;
import org.dynmap.hdmap.textureprocessor.CustomTextureProcessor;

/** Apply the client's alpha test and UV flips once, before lighting and dye are applied to the tile. */
final class MachineTexture extends CustomTextureProcessor {
    private final boolean flipU, flipV;

    private MachineTexture(String flags) {
        flipU = flags.endsWith("/u");
        flipV = flags.endsWith("/v");
    }

    static int load(String flags, String resource) {
        if (!flags.matches("(plain|glow|shade|dye)(/[uv])?") || !resource.endsWith(".png")) {
            throw new IllegalArgumentException("Invalid machine layer " + flags + " " + resource);
        }
        int modifier = 0;
        if (flags.startsWith("dye")) modifier = TexturePack.COLORMOD_MULTTONED;
        if (flags.startsWith("glow")) modifier = TexturePack.COLORMOD_IGNORE_LIGHT;
        if (flags.startsWith("shade")) modifier = TexturePack.COLORMOD_IGNORE_LIGHT_KEEP_FACE_SHADE;
        int file = TexturePack.findOrAddDynamicTileFile("assets/" + resource.replace(':', '/'), "gregtech", 1, 1,
            TexturePack.TileFileFormat.CUSTOMPROC, new String[0], new MachineTexture(flags));
        return TexturePack.findOrAddDynamicTile(file, 0) + modifier * TexturePack.COLORMOD_MULT_INTERNAL;
    }

    @Override
    public int getTextureCount() {
        return 1;
    }

    @Override
    public void patchTextures(TexturePack pack, int[] tiles, int[] pixels, int width, int height, int scale) {
        int size = Math.min(width, height);
        int[] tile = new int[scale * scale];
        for (int y = 0; y < scale; y++) {
            int v = sample(flipV ? scale - 1 - y : y, size, scale);
            for (int x = 0; x < scale; x++) {
                int u = sample(flipU ? scale - 1 - x : x, size, scale);
                int pixel = pixels[v * width + u];
                if ((pixel >>> 24) > 25) tile[y * scale + x] = pixel | 0xff000000;
            }
        }
        pack.setTileARGB(tiles[0], tile);
    }

    // Sample the first frame at pixel centers, breaking ties toward the center of the sprite
    private static int sample(int pixel, int width, int scale) {
        int center = 2 * pixel + 1;
        return (center * width - (center > scale ? 1 : 0)) / (2 * scale);
    }
}
