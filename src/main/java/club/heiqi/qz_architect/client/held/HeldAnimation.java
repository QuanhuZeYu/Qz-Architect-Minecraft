package club.heiqi.qz_architect.client.held;

/** 一个持有者的一条播放轨道。姿态只用于短暂过渡，不留存模型或世界引用。 */
public final class HeldAnimation {

    @FunctionalInterface
    public interface Modifier {

        /** 在片段采样后修饰部件；结束前剩余时间为负。姿态只在本次回调内有效。 */
        void apply(HeldPose pose, float secondsAfterEnd);
    }

    String clip;
    boolean settled, repeating;
    Modifier modifier;
    float[] pose, previous;
    private long started = System.nanoTime();

    /** 从头播放并保持末态。补发给新观察者时可以直接从末态开始。 */
    public void play(String clip, boolean settled, Modifier modifier) {
        this.clip = clip;
        this.settled = settled;
        this.modifier = modifier;
        repeating = false;
        started = System.nanoTime();
        if (pose != null) {
            float[] scratch = previous;
            previous = pose;
            pose = scratch;
        }
    }

    /** 循环播放命名片段，传入空值时回到物品声明的待机动作。 */
    public void loop(String clip) {
        play(clip, false, null);
        repeating = true;
    }

    // 菜单、透视切换及多次阴影绘制都不改变动画时钟。
    float seconds() {
        return (System.nanoTime() - started) * 1.0e-9f;
    }
}
