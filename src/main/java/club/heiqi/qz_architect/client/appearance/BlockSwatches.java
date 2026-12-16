package club.heiqi.qz_architect.client.appearance;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.block.material.MapColor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraft.util.ResourceLocation;

/** 同一张蓝图的色样随面板持有，资源重载后重取。只在客户端线程访问图集和资源包。 */
public final class BlockSwatches {
    private final Map<IIcon, Integer> colors = new IdentityHashMap<>();

    public int color(Block block, int metadata, int fallback) {
        if (block == null || block == Blocks.air) return fallback;
        try {
            IIcon face = block.getIcon(2, metadata);
            if (face != null) {
                Integer known = colors.get(face);
                if (known == null) {
                    known = average(face);
                    if (colors.size() < 512) colors.put(face, known);
                }
                if (known >= 0) return known;
            }
        } catch (IOException | RuntimeException unavailable) {
            // 合成图标未必对应单独的 PNG，还可使用地图色。
        }
        try {
            MapColor map = block.getMapColor(metadata);
            if (map != null && map.colorValue != 0) return map.colorValue;
        } catch (RuntimeException unavailable) {
            // 少数扩展必须传入世界才能解析外观。
        }
        return fallback;
    }

    private static int average(IIcon icon) throws IOException {
        if (icon instanceof TextureAtlasSprite) {
            TextureAtlasSprite sprite = (TextureAtlasSprite) icon;
            if (sprite.getFrameCount() > 0) {
                int[][] frame = sprite.getFrameTextureData(0);
                if (frame != null && frame.length > 0 && frame[0] != null) {
                    return average(frame[0]);
                }
            }
        }
        // 拼接后静态图标常会被回收。按当前资源包的同名纹理取首帧，避免同地图色的砖和石材混在一起。
        ResourceLocation id = new ResourceLocation(icon.getIconName());
        String name = id.getResourcePath();
        if (name.isEmpty() || name.contains("..") || name.contains("\\") || name.startsWith("/")) return -1;
        ResourceLocation file = new ResourceLocation(id.getResourceDomain(), "textures/blocks/" + name + ".png");
        BufferedImage image = TexturePng.read(Minecraft.getMinecraft().getResourceManager(), file);
        int width = image.getWidth();
        int height = Math.min(image.getHeight(), width);
        int step = Math.max(1, width / 32);
        int[] pixels = new int[((width + step - 1) / step) * ((height + step - 1) / step)];
        int index = 0;
        for (int y = 0; y < height; y += step) {
            for (int x = 0; x < width; x += step) {
                pixels[index++] = image.getRGB(x, y);
            }
        }
        return average(pixels);
    }

    private static int average(int[] pixels) {
        int step = Math.max(1, pixels.length / 1024);
        int r = 0, g = 0, b = 0, count = 0;
        for (int i = 0; i < pixels.length; i += step) {
            int pixel = pixels[i];
            if (pixel >>> 24 == 0) continue;
            r += pixel >>> 16 & 255;
            g += pixel >>> 8 & 255;
            b += pixel & 255;
            count++;
        }
        return count == 0 ? -1 : r / count << 16 | g / count << 8 | b / count;
    }
}
