package club.heiqi.qz_architect.client.ui;

import java.util.function.Consumer;

import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.Signal;

/** 客户端所有工具共用一份已提交外观。滑杆拖动中的临时值只属于当前窗口。 */
public final class WorkbenchPreferences {
    public interface Save {
        void apply(boolean dark, int opacity, Consumer<String> finished);
    }

    final Signal<Boolean> dark;
    final Signal<Integer> opacity;
    final Signal<String> error;
    final int minimum;
    private final Save save;
    private boolean savedDark, writing;
    private int savedOpacity;

    public WorkbenchPreferences(ReactiveDomain domain, boolean dark, int opacity, int minimum, Save save) {
        this.dark = domain.signal(dark);
        this.opacity = domain.signal(opacity);
        this.minimum = minimum;
        savedDark = dark;
        savedOpacity = opacity;
        this.save = save;
        error = domain.signal("");
    }

    void apply(boolean nextDark, int nextOpacity) {
        if (dark.get() == nextDark && opacity.get() == nextOpacity) return;
        error.set("");
        dark.set(nextDark);
        opacity.set(nextOpacity);
        flush();
    }

    /** 连续方向键只保留最新意图。写入期间不让控件失去键盘资格。 */
    private void flush() {
        boolean nextDark = dark.get();
        int nextOpacity = opacity.get();
        if (writing || nextDark == savedDark && nextOpacity == savedOpacity) return;
        writing = true;
        Consumer<String> complete = problem -> {
            writing = false;
            if (problem.isEmpty()) {
                savedDark = nextDark;
                savedOpacity = nextOpacity;
            } else if (dark.get() == nextDark && opacity.get() == nextOpacity) {
                dark.set(savedDark);
                opacity.set(savedOpacity);
                error.set(problem);
            }
            flush();
        };
        try {
            save.apply(nextDark, nextOpacity, complete);
        } catch (IllegalStateException unavailable) {
            complete.accept(unavailable.getMessage());
        }
    }
}
