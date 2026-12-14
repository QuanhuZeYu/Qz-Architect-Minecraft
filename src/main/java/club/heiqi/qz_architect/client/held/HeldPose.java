package club.heiqi.qz_architect.client.held;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** 以部件名访问本帧姿态。补充动画不依赖资源内的节点顺序或显存布局。 */
public final class HeldPose {

    private final Map<String, Integer> offsets = new HashMap<>();
    private final Map<String, int[]> groups = new HashMap<>();
    private final Map<String, float[]> peaks = new HashMap<>();
    private final int partCount;
    float[] values;

    HeldPose(HeldGlb glb) {
        partCount = glb.meshes.length;
        for (int i = 0; i < partCount; i++) {
            String name = glb.nodes[i].name;
            if (name != null) offsets.put(name, i * HeldRig.STRIDE);
        }
    }

    void recordHeight(String clip, int base, float[] translations) {
        float[] heights = peaks.computeIfAbsent(clip, key -> {
            float[] entries = new float[partCount];
            Arrays.fill(entries, Float.NaN);
            return entries;
        });
        float top = translations[1];
        for (int i = 4; i < translations.length; i += 3) top = Math.max(top, translations[i]);
        heights[base / HeldRig.STRIDE] = top;
    }

    public void scale(String name, float factor) {
        Integer base = offsets.get(name);
        if (base == null) return;
        for (int i = 0; i < 3; i++) values[base + HeldRig.SCALE + i] *= factor;
    }

    public void translate(String name, float x, float y, float z) {
        Integer base = offsets.get(name);
        if (base == null) return;
        values[base] += x;
        values[base + 1] += y;
        values[base + 2] += z;
    }

    public void translateGroup(String prefix, float x, float y, float z) {
        for (int base : groups.computeIfAbsent(prefix, this::members)) {
            values[base] += x;
            values[base + 1] += y;
            values[base + 2] += z;
        }
    }

    private int[] members(String prefix) {
        int[] members = new int[offsets.size()];
        int count = 0;
        for (Map.Entry<String, Integer> part : offsets.entrySet()) {
            if (part.getKey().startsWith(prefix)) members[count++] = part.getValue();
        }
        return Arrays.copyOf(members, count);
    }

    public void towardPeakY(String name, String clip, float fraction) {
        Integer base = offsets.get(name);
        float[] heights = peaks.get(clip);
        if (base == null || heights == null) return;
        float peak = heights[base / HeldRig.STRIDE];
        if (Float.isFinite(peak)) values[base + 1] += (peak - values[base + 1]) * fraction;
    }

    public void rotateY(String name, float radians) {
        Integer base = offsets.get(name);
        if (base == null) return;
        int i = base + HeldRig.ROTATION;
        float x = values[i], y = values[i + 1], z = values[i + 2], w = values[i + 3];
        float sin = (float) Math.sin(radians / 2), cos = (float) Math.cos(radians / 2);
        values[i] = x * cos + z * sin;
        values[i + 1] = y * cos + w * sin;
        values[i + 2] = z * cos - x * sin;
        values[i + 3] = w * cos - y * sin;
    }
}
