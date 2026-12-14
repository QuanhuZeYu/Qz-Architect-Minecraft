package club.heiqi.qz_architect.client.item;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.EnumMap;

import org.lwjgl.BufferUtils;

import club.heiqi.qz_architect.client.item.ToolMotion.Playback;
import club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind;
import club.heiqi.qz_architect.platform.forge.ToolAction;

/** 每个刚性节点占三个 vec4：偏移、四元数和缩放。只上传姿态，不逐帧重建体素网格。 */
final class ToolRig {

    static final int STRIDE = 12;
    static final int ROTATION = 4;
    static final int SCALE = 8;
    private final EnumMap<ToolAction, Clip> clips = new EnumMap<>(ToolAction.class);
    private final Clip idle;
    private final float[] rest;
    private final FloatBuffer uniforms;
    private final int[] cards, floors;
    private int core = -1, seed = -1, plane = -1, corner = -1;
    private float scanTop;

    ToolRig(ToolGlb glb, Kind kind) {
        int parts = glb.meshes.length;
        rest = new float[parts * STRIDE];
        for (int i = 0; i < parts; i++) {
            ToolGlb.Node node = glb.nodes[i];
            if (node.mesh != i) throw new IllegalArgumentException("需要平铺的工具部件");
            if ("金色角点".equals(node.name)) corner = i;
            if ("扫描截面".equals(node.name)) plane = i;
            if ("坐标晶核".equals(node.name)) core = i;
            if ("悬浮晶种".equals(node.name)) seed = i;
            System.arraycopy(node.translation, 0, rest, i * STRIDE, 3);
            System.arraycopy(node.rotation, 0, rest, i * STRIDE + ROTATION, 4);
            System.arraycopy(node.scale, 0, rest, i * STRIDE + SCALE, 3);
        }
        cards = layers(glb, "档案层");
        floors = layers(glb, "建筑层");
        uniforms = BufferUtils.createFloatBuffer(rest.length);
        idle = new Clip(glb, glb.animations[0]);
        for (ToolAction action : ToolAction.values()) {
            if (action.kind != kind) continue;
            for (ToolGlb.Animation clip : glb.animations) {
                if (action.clip.equals(clip.name)) clips.put(action, new Clip(glb, clip));
            }
            if (!clips.containsKey(action)) throw new IllegalArgumentException("缺少工具动作：" + action.clip);
        }
        if (plane >= 0 && kind == Kind.CAPTURE) {
            scanTop = rest[plane * STRIDE + 1];
            for (Track track : clips.get(ToolAction.CAPTURE).tracks) {
                if (track.offset != plane * STRIDE) continue;
                for (int j = 1; j < track.values.length; j += track.width) scanTop = Math.max(scanTop, track.values[j]);
            }
        }
    }

    private static int[] layers(ToolGlb glb, String prefix) {
        int[] parts = new int[glb.meshes.length];
        int count = 0;
        for (int i = 0; i < parts.length; i++) {
            String name = glb.nodes[i].name;
            if (name != null && name.startsWith(prefix)) parts[count++] = i;
        }
        return Arrays.copyOf(parts, count);
    }

    FloatBuffer sample(Playback playback) {
        if (playback == null) return upload(rest);
        if (playback.pose == null || playback.pose.length != rest.length) playback.pose = rest.clone();
        float[] pose = playback.pose;
        System.arraycopy(rest, 0, pose, 0, rest.length);
        float seconds = playback.seconds();
        if (playback.action == null) {
            idle.apply(pose, seconds % idle.seconds);
        } else {
            Clip clip = clips.get(playback.action);
            if (playback.settled) seconds += clip.seconds;
            clip.apply(pose, Math.min(seconds, clip.seconds));
            if (playback.offset != 0) {
                turn(pose, core, playback.offset);
                turn(pose, seed, -playback.offset);
            }
            if (seconds > clip.seconds) sustain(pose, playback.action, seconds - clip.seconds);
            if (seconds < 0.14f && playback.previous != null && playback.previous.length == rest.length) {
                blend(playback.previous, pose, seconds / 0.14f);
            }
        }
        return upload(pose);
    }

    // 动作结束不回到整套演示：保留当前角点、楼层、朝向和隐藏状态，只让已展开的部件活动。
    private void sustain(float[] pose, ToolAction action, float elapsed) {
        float phase = elapsed * (float) Math.PI;
        switch (action) {
            case FIRST:
                if (corner >= 0) {
                    float pulse = 1 + 0.09f * (float) Math.sin(phase * 1.5f);
                    for (int i = 0; i < 3; i++) pose[corner * STRIDE + SCALE + i] *= pulse;
                }
                break;
            case SECOND:
                if (plane >= 0) {
                    // 沿用确认捕获片段内的扫描行程，两端平滑折返。
                    float sweep = 0.5f - 0.5f * (float) Math.cos(phase);
                    int y = plane * STRIDE + 1;
                    pose[y] += (scanTop - pose[y]) * sweep;
                }
                break;
            case OPEN:
            case READ:
                float lift = 0.012f * (float) Math.sin(phase);
                for (int part : action == ToolAction.OPEN ? cards : floors) pose[part * STRIDE + 1] += lift;
                break;
            case PICK:
            case TURN:
            case REVERSE:
            case SNAP:
            case SHOW:
                if (seed >= 0) pose[seed * STRIDE + 1] += 0.009f * (float) Math.sin(phase * 1.5f);
                break;
            default:
                break;
        }
    }

    private FloatBuffer upload(float[] values) {
        uniforms.clear();
        uniforms.put(values);
        uniforms.flip();
        return uniforms;
    }

    private static void turn(float[] pose, int part, int turns) {
        if (part < 0) return;
        int i = part * STRIDE + ROTATION;
        float y = pose[i + 1], w = pose[i + 3];
        float sin = (float) Math.sin(turns * Math.PI / 4), cos = (float) Math.cos(turns * Math.PI / 4);
        pose[i + 1] = y * cos + w * sin;
        pose[i + 3] = w * cos - y * sin;
    }

    private static void blend(float[] previous, float[] pose, float progress) {
        float t = progress * progress * (3 - 2 * progress);
        for (int i = 0; i < pose.length; i += STRIDE) {
            interpolate(previous, i, pose, i, t, pose, i, 3);
            interpolate(previous, i + ROTATION, pose, i + ROTATION, t, pose, i + ROTATION, 4);
            interpolate(previous, i + SCALE, pose, i + SCALE, t, pose, i + SCALE, 3);
        }
    }

    /** 密集采样的旋转取四元数短弧，顶点着色器统一归一化。 */
    private static void interpolate(float[] a, int x, float[] b, int y, float t, float[] dst, int at, int n) {
        float weight = 1 - t;
        if (n == 4) {
            float dot = 0;
            for (int i = 0; i < n; i++) dot += a[x + i] * b[y + i];
            if (dot < 0) weight = -weight;
        }
        for (int i = 0; i < n; i++) dst[at + i] = a[x + i] * weight + b[y + i] * t;
    }

    private static final class Clip {

        final Track[] tracks;
        float seconds;

        Clip(ToolGlb glb, ToolGlb.Animation animation) {
            tracks = new Track[animation.channels.length];
            for (int i = 0; i < tracks.length; i++) {
                ToolGlb.Channel channel = animation.channels[i];
                Track track = new Track(glb, channel.target, animation.samplers[channel.sampler]);
                tracks[i] = track;
                seconds = Math.max(seconds, track.times[track.times.length - 1]);
            }
            if (!(seconds > 0)) throw new IllegalArgumentException("工具动作没有时长");
        }

        void apply(float[] pose, float time) {
            for (Track track : tracks) track.apply(pose, time);
        }
    }

    private static final class Track {

        final float[] times, values;
        final int offset, width;

        Track(ToolGlb glb, ToolGlb.Target target, ToolGlb.Sampler sampler) {
            if (!"LINEAR".equals(sampler.interpolation) || target.node < 0 || target.node >= glb.meshes.length
                || glb.count(sampler.input) != glb.count(sampler.output))
                throw new IllegalArgumentException("无效的工具动作轨道");
            int base = target.node * STRIDE;
            switch (target.path) {
                case "translation":
                    offset = base;
                    break;
                case "rotation":
                    offset = base + ROTATION;
                    break;
                case "scale":
                    offset = base + SCALE;
                    break;
                default:
                    throw new IllegalArgumentException(target.path);
            }
            width = offset == base + ROTATION ? 4 : 3;
            times = glb.floats(sampler.input, 1);
            values = glb.floats(sampler.output, width);
        }

        void apply(float[] pose, float time) {
            int key = Arrays.binarySearch(times, time);
            int end = key < 0 ? -key - 1 : key;
            if (key >= 0 || end == 0 || end == times.length) {
                int frame = Math.min(end, times.length - 1);
                System.arraycopy(values, frame * width, pose, offset, width);
                return;
            }
            float fraction = (time - times[end - 1]) / (times[end] - times[end - 1]);
            interpolate(values, (end - 1) * width, values, end * width, fraction, pose, offset, width);
        }
    }
}
