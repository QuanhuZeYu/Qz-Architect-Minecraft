package club.heiqi.qz_architect.platform.forge;

import club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind;

/** 工具展示协议。编号独立于声明顺序，片段名称仅供本地模型使用。 */
public enum ToolAction {
    FIRST(1, Kind.CAPTURE, "定角 A"),
    SECOND(2, Kind.CAPTURE, "定角 B"),
    CAPTURE(3, Kind.CAPTURE, "确认捕获"),
    CLEAR(4, Kind.CAPTURE, "清空选区"),
    OPEN(5, Kind.LIBRARY, "打开蓝图库"),
    READ(6, Kind.LIBRARY, "读取蓝图"),
    PLACE(7, Kind.LIBRARY, "放置投影"),
    PICK(8, Kind.INTERACT, "选中实例"),
    TURN(9, Kind.INTERACT, "旋转 +90°"),
    REVERSE(10, Kind.INTERACT, "旋转 −90°"),
    SNAP(11, Kind.INTERACT, "吸附确认"),
    HIDE(12, Kind.INTERACT, "按住隐藏"),
    SHOW(13, Kind.INTERACT, "恢复投影"),
    MODEL(14, Kind.MODEL, "确认建模");

    public final int wireId;
    public final Kind kind;
    public final String clip;

    ToolAction(int wireId, Kind kind, String clip) {
        this.wireId = wireId;
        this.kind = kind;
        this.clip = clip;
    }

    public static ToolAction decode(int wireId) {
        for (ToolAction action : values()) {
            if (action.wireId == wireId) return action;
        }
        return null;
    }
}
