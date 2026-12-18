package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.core.model.ModelSources.Appearance;
import club.heiqi.qz_architect.core.model.Voxel;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.image.ImageContent;

/** 有界预览采样。视角和配色独立于格位读取；像素保存原始建材索引，换成相同颜色后仍能分别拾取。 */
final class GraphPreviewRaster {
    private static final int BUDGET = 65536;
    private static final int COLORS = 4096;
    private final Map<Appearance, Integer> materials = new LinkedHashMap<>();
    private final Appearance[] identities = new Appearance[COLORS];
    private final short[] cells;
    private final int sx, sy, sz, nx, ny, nz;
    private long retained;
    private int hits;

    private GraphPreviewRaster(Geometry geometry, int budget) {
        sx = geometry.bounds.sizeX();
        sy = geometry.bounds.sizeY();
        sz = geometry.bounds.sizeZ();
        // 沿短轴保留细节。奇数采样保留中心线，两端总是采到边界。
        int cap = 511;
        while (Math.min(cap, sx) * Math.min(cap, sy) * Math.min(cap, sz) > budget) {
            cap -= 2;
        }
        if (geometry.bounds.volume() <= budget) cap = budget;
        nx = Math.min(cap, sx);
        ny = Math.min(cap, sy);
        nz = Math.min(cap, sz);
        cells = new short[nx * ny * nz];
    }

    String description() {
        if (nx == sx && ny == sy && nz == sz) return ToolText.trackedText("graph_preview_count", hits);
        return ToolText.trackedText("graph_preview_sample", cells.length, hits);
    }

    Map<Appearance, Integer> materials() {
        return materials;
    }

    int[] palette(SceneAppearance.Palette colors) {
        int[] palette = new int[COLORS];
        Arrays.fill(palette, colors.dark ? 0xababab : 0x929292);
        return palette;
    }

    static GraphPreviewRaster read(Geometry geometry, ModelSources lookup, BooleanSupplier active, boolean editing)
        throws IOException {
        GraphPreviewRaster model = new GraphPreviewRaster(geometry, editing ? BUDGET * 4 : BUDGET);
        int index = 0;
        for (int y = 0; y < model.ny; y++) {
            int py = geometry.bounds.minY + position(y, model.ny, model.sy);
            for (int z = 0; z < model.nz; z++) {
                int pz = geometry.bounds.minZ + position(z, model.nz, model.sz);
                for (int x = 0; x < model.nx; x++) {
                    if (!active.getAsBoolean()) return null;
                    int px = geometry.bounds.minX + position(x, model.nx, model.sx);
                    Voxel voxel = geometry.at(px, py, pz, lookup);
                    if (voxel != null) {
                        model.hits++;
                        Appearance material = voxel.card == null ? lookup.appearance(voxel) : lookup.sourceMaterial(voxel);
                        model.cells[index] = model.index(material);
                    }
                    index++;
                }
            }
        }
        return model;
    }

    private static int position(int index, int count, int length) {
        if (count == length) return index;
        return (int) ((long) index * (length - 1) / (count - 1));
    }

    private short index(Appearance material) {
        Integer known = materials.get(material);
        if (known != null) return known.shortValue();
        // 零为空白，最后一色是无法拾取的近似外观。
        if (materials.size() >= COLORS - 2 || retained >= 4 * 1024 * 1024) return COLORS - 1;
        int next = materials.size() + 1;
        materials.put(material, next);
        identities[next] = material;
        retained += material.state.memoryBytes();
        return (short) next;
    }

    static final class Angle {
        static final Angle HOME = new Angle(Math.PI / 4, Math.PI / 6);
        static final Angle FRONT = new Angle(0, 0);
        static final Angle SIDE = new Angle(Math.PI / 2, 0);
        static final Angle TOP = new Angle(0, Math.PI / 2);
        final double yaw, pitch;

        Angle(double yaw, double pitch) {
            this.yaw = yaw;
            this.pitch = Math.max(-Math.PI / 2, Math.min(Math.PI / 2, pitch));
        }
    }

    /** 正交投影的可见面沿每列只有顶面与一个侧面。按观察方向遍历，近处格位覆盖远处格位。 */
    final class Frame {
        final Angle angle;
        final int width, height;
        private final short[] source;
        private final byte[] lighting;
        private final double dx, dy, dz, riseX, riseZ;
        private final boolean flipX, flipY;
        private final int stepX, stepZ, stepY;

        Frame(Angle angle, int side) {
            this.angle = angle;
            double sin = Math.sin(angle.yaw);
            double cos = Math.cos(angle.yaw);
            stepX = sin >= 0 ? 1 : -1;
            stepZ = cos >= 0 ? 1 : -1;
            stepY = angle.pitch >= 0 ? 1 : -1;
            flipX = stepX != stepZ;
            flipY = stepY < 0;
            double tilt = Math.abs(Math.sin(angle.pitch));
            double across = sx * Math.abs(cos) + sz * Math.abs(sin);
            double vertical = sy * Math.cos(angle.pitch) + (sx * Math.abs(sin) + sz * Math.abs(cos)) * tilt;
            double scale = (side - 4) / Math.max(1, Math.max(across, vertical));
            dx = sx * Math.abs(cos) * scale / nx;
            dz = sz * Math.abs(sin) * scale / nz;
            dy = sy * Math.cos(angle.pitch) * scale / ny;
            riseX = sx * Math.abs(sin) * tilt * scale / nx;
            riseZ = sz * Math.abs(cos) * tilt * scale / nz;
            width = (int) Math.ceil(across * scale) + 3;
            height = (int) Math.ceil(vertical * scale) + 3;
            source = new short[width * height];
            lighting = new byte[source.length];
        }

        Appearance at(int x, int y) {
            if (x < 0 || y < 0 || x >= width || y >= height) return null;
            return identities[source[y * width + x]];
        }

        boolean project(BooleanSupplier active) {
            for (int y = 0; y < ny; y++) {
                int iy = stepY == 1 ? y : ny - y - 1;
                for (int z = 0; z < nz; z++) {
                    if (!active.getAsBoolean()) return false;
                    int iz = stepZ == 1 ? z : nz - z - 1;
                    int offset = (iy * nz + iz) * nx;
                    for (int x = 0; x < nx; x++) {
                        int index = offset + (stepX == 1 ? x : nx - x - 1);
                        short tint = cells[index];
                        if (tint == 0) continue;
                        if (x + 1 < nx && y + 1 < ny && z + 1 < nz && cells[index + stepX] != 0
                            && cells[index + stepZ * nx] != 0 && cells[index + stepY * nx * nz] != 0) continue;
                        block(x, ny - y - 1, z, tint);
                    }
                }
            }
            return true;
        }

        private void block(int x, int y, int z, short tint) {
            double left = 1 + x * dx + (nz - z - 1) * dz;
            double top = 1 + y * dy + x * riseX + z * riseZ;
            int first = (int) Math.floor(left + .5);
            int end = Math.max(first + 1, (int) Math.floor(left + dx + dz + .5));
            for (int u = first; u < end; u++) {
                double offset = Math.max(0, Math.min(dx + dz, u + .5 - left));
                double far = top + (offset < dz ? riseZ * (1 - offset / dz) : riseX * (offset - dz) / Math.max(dx, 1e-9));
                double near = top + (offset < dx ? riseZ + riseX * offset / dx
                    : riseX + riseZ * (1 - (offset - dx) / Math.max(dz, 1e-9)));
                int start = (int) Math.floor(far + .5);
                int bottom = Math.max(start + 1, (int) Math.floor(near + dy + .5));
                int column = flipX ? width - u - 1 : u;
                int side = (offset < dx) != flipX ? 203 : 158;
                for (int v = start; v < bottom; v++) {
                    int light = v + .5 < near ? (flipY ? 130 : 255) : side;
                    if (dx + dz > 9 && v == start) light = light * 7 / 8;
                    int index = (flipY ? height - v - 1 : v) * width + column;
                    source[index] = tint;
                    lighting[index] = (byte) light;
                }
            }
        }

        ImageContent image(int[] palette, boolean[] focus, BooleanSupplier active) {
            byte[] pixels = new byte[source.length * 4];
            for (int i = 0; i < source.length; i++) {
                if ((i & 4095) == 0 && !active.getAsBoolean()) return null;
                int id = source[i];
                if (id == 0) continue;
                int color = palette[id];
                int light = lighting[i] & 255;
                if (focus != null) {
                    if (!focus[id]) {
                        light = light * 3 / 4;
                    } else if (edge(focus, i)) {
                        int brightness = (color >> 16 & 255) * 3 + (color >> 8 & 255) * 6 + (color & 255);
                        color = brightness > 1570 ? 0x093742 : 0x97f6ff;
                        light = 255;
                    } else {
                        light = Math.min(255, light + 28);
                    }
                }
                int at = i * 4;
                pixels[at] = (byte) (((color >>> 16) & 255) * light / 255);
                pixels[at + 1] = (byte) (((color >>> 8) & 255) * light / 255);
                pixels[at + 2] = (byte) ((color & 255) * light / 255);
                pixels[at + 3] = (byte) 255;
            }
            return new ImageContent(width, height, pixels);
        }

        private boolean edge(boolean[] focus, int i) {
            int x = i % width;
            return x < 2 || x >= width - 2 || i < width || i >= source.length - width
                || !focus[source[i - 1]] || !focus[source[i + 1]]
                || !focus[source[i - width]] || !focus[source[i + width]]
                || i < width * 2 || i >= source.length - width * 2
                || !focus[source[i - width * 2]] || !focus[source[i + width * 2]]
                || !focus[source[i - 2]] || !focus[source[i + 2]];
        }
    }
}
