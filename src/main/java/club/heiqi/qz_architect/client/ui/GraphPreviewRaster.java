package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.core.model.ModelSources.Appearance;
import club.heiqi.qz_architect.core.model.Voxel;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.image.ImageContent;
import club.heiqi.uilib.ui.scene.image.ImageSource;

/** 按等轴视线从远到近覆盖像素，不保留格位数组。 */
final class GraphPreviewRaster {

    private static final int BUDGET = 65536;
    private static final int SIDE = 480;

    private final Canvas canvas;
    private final int hits;
    private final int samples;

    private GraphPreviewRaster(Canvas canvas, int hits, int samples) {
        this.canvas = canvas;
        this.hits = hits;
        this.samples = samples;
    }

    String description() {
        if (samples == 0) {
            return ToolText.trackedText("graph_preview_count", hits);
        }
        return ToolText.trackedText("graph_preview_sample", samples, hits);
    }

    Map<Appearance, Integer> materials() {
        return canvas.materials;
    }

    int[] palette() {
        return canvas.palette.clone();
    }

    ImageSource image(int[] palette) {
        byte[] pixels = canvas.pixels.clone();
        for (int i = 0; i < pixels.length; i += 4) {
            if (pixels[i + 3] == 0) continue;
            int color = palette[(pixels[i] & 255) | (pixels[i + 1] << 8)];
            int light = pixels[i + 2] & 255;
            pixels[i] = (byte) (((color >>> 16) & 255) * light / 255);
            pixels[i + 1] = (byte) (((color >>> 8) & 255) * light / 255);
            pixels[i + 2] = (byte) ((color & 255) * light / 255);
        }
        return ImageSource.bitmap(new ImageContent(canvas.width, canvas.height, pixels));
    }

    static GraphPreviewRaster draw(Geometry geometry, SceneAppearance.Palette colors, ModelSources lookup,
        BooleanSupplier active, boolean compare) throws IOException {
        int sx = geometry.bounds.sizeX();
        int sy = geometry.bounds.sizeY();
        int sz = geometry.bounds.sizeZ();
        // 大图按轴限幅，短轴尽量保留原分辨率。奇数采样使中轴细杆和两端边界仍有落点。
        int fullBudget = compare ? BUDGET * 4 : BUDGET;
        int cap = 511;
        while (Math.min(cap, sx) * Math.min(cap, sy) * Math.min(cap, sz) > fullBudget) {
            cap -= 2;
        }
        if (geometry.bounds.volume() <= fullBudget) {
            cap = fullBudget;
        }
        int nx = Math.min(cap, sx);
        int ny = Math.min(cap, sy);
        int nz = Math.min(cap, sz);
        Canvas canvas = new Canvas(sx, sy, sz, nx, ny, nz, colors);
        int hits = 0;
        for (int y = 0; y < ny; y++) {
            int py = geometry.bounds.minY + position(y, ny, sy);
            for (int z = 0; z < nz; z++) {
                int pz = geometry.bounds.minZ + position(z, nz, sz);
                for (int x = 0; x < nx; x++) {
                    if (!active.getAsBoolean()) {
                        return null;
                    }
                    int px = geometry.bounds.minX + position(x, nx, sx);
                    Voxel voxel = geometry.at(px, py, pz, lookup);
                    if (voxel != null) {
                        hits++;
                        Appearance value = voxel.card == null ? lookup.appearance(voxel) : lookup.sourceMaterial(voxel);
                        int tint = canvas.material(value);
                        canvas.block(x, ny - y - 1, z, tint);
                    }
                }
            }
        }
        boolean sampled = nx != sx || ny != sy || nz != sz;
        return new GraphPreviewRaster(canvas, hits, sampled ? nx * ny * nz : 0);
    }

    private static int position(int index, int count, int length) {
        if (count == length) {
            return index;
        }
        return (int) ((long) index * (length - 1) / (count - 1));
    }

    private static final class Canvas {

        final int width;
        final int height;
        final byte[] pixels;
        final double dx;
        final double dy;
        final double dz;
        final double spanZ;
        final int[] palette = new int[512];
        final Map<Appearance, Integer> materials = new LinkedHashMap<>();
        private long retained;

        Canvas(int sx, int sy, int sz, int nx, int ny, int nz, SceneAppearance.Palette colors) {
            double across = (double) sx + sz;
            double scale = (SIDE - 3) / Math.max(1, Math.max(across, across / 2 + sy));
            dx = sx * scale / Math.max(1, nx);
            dy = sy * scale / Math.max(1, ny);
            dz = sz * scale / Math.max(1, nz);
            spanZ = sz * scale;
            width = (int) Math.ceil(across * scale) + 2;
            height = (int) Math.ceil((across / 2 + sy) * scale) + 2;
            pixels = new byte[width * height * 4];
            // 超出有界色表的状态统一回退为中性灰。
            java.util.Arrays.fill(palette, colors.dark ? 0xababab : 0x929292);
        }

        int material(Appearance material) {
            Integer index = materials.get(material);
            if (index != null) return index;
            if (materials.size() >= palette.length - 1 || retained >= 1024 * 1024) return palette.length - 1;
            int next = materials.size();
            materials.put(material, next);
            retained += material.state.memoryBytes();
            return next;
        }

        void block(int x, int y, int z, int tint) {
            double left = 1 + spanZ + x * dx - (z + 1) * dz;
            double top = 1 + y * dy + (x * dx + z * dz) / 2;
            // 每个像素列穿过顶面菱形后只会再穿过一个侧面。细于一像素时保留轮廓。
            int first = (int) Math.floor(left);
            int end = (int) Math.ceil(left + dx + dz);
            for (int u = first; u < end; u++) {
                double offset = Math.max(0, Math.min(dx + dz, u + .5 - left));
                double near = top + (dx + dz - Math.abs(offset - dx)) / 2;
                double far = top + Math.abs(offset - dz) / 2;
                int bottom = (int) Math.ceil(near + dy);
                for (int v = (int) far; v < bottom; v++) {
                    int light = v + .5 < near ? 255 : offset < dx ? 192 : 138;
                    if (dx >= 5 && dz >= 5 && v + .5 < far + .6) light = light * 7 / 8;
                    int index = (v * width + u) * 4;
                    pixels[index] = (byte) tint;
                    pixels[index + 1] = (byte) (tint >>> 8);
                    pixels[index + 2] = (byte) light;
                    pixels[index + 3] = (byte) 255;
                }
            }
        }
    }
}
