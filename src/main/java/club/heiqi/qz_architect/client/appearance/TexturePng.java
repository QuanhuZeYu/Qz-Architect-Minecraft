package club.heiqi.qz_architect.client.appearance;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;

import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

/** 客户端资源包中的纹理，解码前分别限制编码长度与像素尺寸。 */
final class TexturePng {
    private static final int MAX_IMAGE_SIDE = 2048;
    private static final int MAX_PNG_BYTES = 32 * 1024 * 1024;

    private TexturePng() {}

    static BufferedImage read(IResourceManager manager, ResourceLocation source) throws IOException {
        byte[] encoded;
        try (InputStream input = manager.getResource(source)
            .getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > MAX_PNG_BYTES - bytes.size()) {
                    throw new IllegalArgumentException("纹理 PNG 输入超过上限: " + source);
                }
                bytes.write(buffer, 0, count);
            }
            encoded = bytes.toByteArray();
        }
        // PNG reader 在像素分配前检查头部尺寸，缓存归独立内存流。
        ImageReader reader = ImageIO.getImageReadersByFormatName("png")
            .next();
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(encoded))) {
            reader.setInput(input, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width <= 0 || height <= 0 || width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE) {
                throw new IllegalArgumentException("纹理 PNG 尺寸超出 1.." + MAX_IMAGE_SIDE + ": " + source);
            }
            return reader.read(0);
        } finally {
            reader.dispose();
        }
    }
}
