package club.heiqi.qz_architect.client.item;

import java.util.EnumMap;

import club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind;

/** 只记录本地会话的展示意图。物品栈、投影事实和网络协议均不携带动画时钟。 */
public final class ToolMotion {

    public enum Action {
        FIRST(Kind.CAPTURE, "定角 A"),
        SECOND(Kind.CAPTURE, "定角 B"),
        CAPTURE(Kind.CAPTURE, "确认捕获"),
        CLEAR(Kind.CAPTURE, "清空选区"),
        OPEN(Kind.LIBRARY, "打开蓝图库"),
        READ(Kind.LIBRARY, "读取蓝图"),
        PLACE(Kind.LIBRARY, "放置投影"),
        PICK(Kind.INTERACT, "选中实例"),
        TURN(Kind.INTERACT, "旋转 +90°"),
        REVERSE(Kind.INTERACT, "旋转 −90°"),
        SNAP(Kind.INTERACT, "吸附确认"),
        HIDE(Kind.INTERACT, "按住隐藏"),
        SHOW(Kind.INTERACT, "恢复投影");

        final Kind kind;
        final String clip;

        Action(Kind kind, String clip) {
            this.kind = kind;
            this.clip = clip;
        }
    }

    static final class Playback {

        final Action action;
        final int offset;
        private long previous;
        private float elapsed;

        // 客户端在面板后仍会绘制手持物；让最近一次操作在回到世界后完整可见。
        float elapsed(boolean visible) {
            long now = System.nanoTime();
            if (visible && previous != 0) elapsed += Math.min(0.1f, (now - previous) * 1.0e-9f);
            previous = visible ? now : 0;
            return elapsed;
        }

        Playback(Action action, int offset) {
            this.action = action;
            this.offset = offset;
        }
    }

    private final EnumMap<Kind, Playback> tracks = new EnumMap<>(Kind.class);
    private int turns;

    public void play(Action action) {
        if (action == Action.PICK) turns = 0;
        // 正转片段为 0 → 90°，反转为 90° → 0；累加的是晶核显示朝向，不回写实例。
        if (action == Action.REVERSE) turns = (turns + 3) % 4;
        tracks.put(action.kind, new Playback(action, action.kind == Kind.INTERACT ? turns : 0));
        if (action == Action.TURN) turns = (turns + 1) % 4;
    }

    Playback current(Kind kind) {
        return tracks.get(kind);
    }

    public void reset() {
        tracks.clear();
        turns = 0;
    }
}
