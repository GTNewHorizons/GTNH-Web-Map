package org.dynmap.hdmap;

import static org.junit.Assert.assertArrayEquals;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;

import org.junit.Test;

public class TexturePackTest {

    @Test
    public void grayPngKeepsStoredBrightness() throws IOException {
        BufferedImage gray = new BufferedImage(2, 1, BufferedImage.TYPE_BYTE_GRAY);
        gray.getRaster().setPixels(0, 0, 2, 1, new int[] { 95, 143 });
        assertArrayEquals(new int[] { 0xFF5F5F5F, 0xFF8F8F8F }, load(gray));
    }

    @Test
    public void grayPngWithAlphaKeepsStoredBrightness() throws IOException {
        BufferedImage gray = ImageTypeSpecifier
            .createInterleaved(ColorSpace.getInstance(ColorSpace.CS_GRAY), new int[] { 0, 1 }, DataBuffer.TYPE_BYTE, true, false)
            .createBufferedImage(2, 1);
        gray.getRaster().setPixels(0, 0, 2, 1, new int[] { 95, 250, 143, 0 });
        assertArrayEquals(new int[] { 0xFA5F5F5F, 0x008F8F8F }, load(gray));
    }

    @Test
    public void colorPngIsUnchanged() throws IOException {
        BufferedImage color = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        color.setRGB(0, 0, 0x7F135790);
        assertArrayEquals(new int[] { 0x7F135790 }, load(color));
    }

    private static int[] load(BufferedImage image) throws IOException {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return TexturePack.imagePixels(ImageIO.read(new ByteArrayInputStream(png.toByteArray())));
    }
}
