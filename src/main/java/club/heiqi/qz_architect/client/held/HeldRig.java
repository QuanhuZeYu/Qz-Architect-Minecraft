package club.heiqi.qz_architect.client.held;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.lwjgl.BufferUtils;

/** 每个刚性节点占三个 vec4。资源共享轨道，持有者各自维护播放时钟与过渡姿态。 */
final class HeldRig {

    static final int STRIDE = 12;
    static final int ROTATION = 4;
    static final int SCALE = 8;
    private static final float BLEND_SECONDS = 0.14f;
    private final Map<String, Clip> clips = new HashMap<>();
    private final HeldPose frame;
    private final float[] rest;
    private final FloatBuffer uniforms;

    HeldRig(HeldGlb glb) {
        frame = new HeldPose(glb);
        rest = new float[glb.meshes.length * STRIDE];
        for (int i = 0; i < glb.meshes.length; i++) {
            HeldGlb.Node node = glb.nodes[i];
            if (node.mesh != i) throw new IllegalArgumentException("需要平铺的刚性部件");
            System.arraycopy(node.translation, 0, rest, i * STRIDE, 3);
            System.arraycopy(node.rotation, 0, rest, i * STRIDE + ROTATION, 4);
            System.arraycopy(node.scale, 0, rest, i * STRIDE + SCALE, 3);
        }
        uniforms = BufferUtils.createFloatBuffer(rest.length);
        for (HeldGlb.Animation animation : glb.animations) {
            if (animation.name == null) continue;
            Clip clip = new Clip(glb, animation);
            clips.put(animation.name, clip);
            for (Track track : clip.tracks) {
                if (track.offset % STRIDE == 0) frame.recordHeight(animation.name, track.offset, track.values);
            }
        }
    }

    FloatBuffer sample(HeldAnimation playback, String idle) {
        if (playback == null) return upload(rest);
        Clip clip = clips.get(playback.clip);
        boolean looping = playback.repeating || clip == null;
        // 资源包可以只提供部分片段，缺少动作时仍能显示待机或静态模型。
        if (clip == null) clip = clips.get(idle);
        if (clip == null) return upload(rest);
        if (playback.pose == null || playback.pose.length != rest.length) playback.pose = new float[rest.length];
        float[] pose = playback.pose;
        System.arraycopy(rest, 0, pose, 0, rest.length);
        float seconds = playback.seconds();
        if (!looping && playback.settled) seconds += clip.seconds;
        clip.apply(pose, looping ? seconds % clip.seconds : Math.min(seconds, clip.seconds));
        if (!looping && playback.modifier != null) {
            frame.values = pose;
            try {
                playback.modifier.apply(frame, seconds - clip.seconds);
            } finally {
                frame.values = null;
            }
        }
        if (!playback.settled && seconds < BLEND_SECONDS && playback.previous != null
            && playback.previous.length == rest.length) {
            blend(playback.previous, pose, seconds / BLEND_SECONDS);
        }
        return upload(pose);
    }

    private FloatBuffer upload(float[] values) {
        uniforms.clear();
        uniforms.put(values);
        uniforms.flip();
        return uniforms;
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

        Clip(HeldGlb glb, HeldGlb.Animation animation) {
            tracks = new Track[animation.channels.length];
            for (int i = 0; i < tracks.length; i++) {
                HeldGlb.Channel channel = animation.channels[i];
                Track track = new Track(glb, channel.target, animation.samplers[channel.sampler]);
                tracks[i] = track;
                seconds = Math.max(seconds, track.times[track.times.length - 1]);
            }
            if (!(seconds > 0)) throw new IllegalArgumentException("物品动作没有时长");
        }

        void apply(float[] pose, float time) {
            for (Track track : tracks) track.apply(pose, time);
        }
    }

    private static final class Track {

        final float[] times, values;
        final int offset, width;

        Track(HeldGlb glb, HeldGlb.Target target, HeldGlb.Sampler sampler) {
            if (!"LINEAR".equals(sampler.interpolation) || target.node < 0 || target.node >= glb.meshes.length
                || glb.count(sampler.input) != glb.count(sampler.output))
                throw new IllegalArgumentException("无效的物品动作轨道");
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
