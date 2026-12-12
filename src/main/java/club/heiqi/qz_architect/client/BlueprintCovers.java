package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.image.ImageContent;
import club.heiqi.uilib.ui.scene.image.ImageSource;

/** 蓝图库只持有当前页的图片。新采集与手工更新独立于页面，旧卡浏览不改变文件。 */
public final class BlueprintCovers {

    private static final Logger LOG = LogManager.getLogger("QzArchitect");
    private static final int MAX_SAVES = 16;
    private final ClientRuntime client;
    private final Executor worker;
    private final SharedContentAccess content;
    private final PreviewPlanner planner;
    private final PreviewBackend backend;
    private final Signal<Void> revision;
    private final Map<BlueprintIdentity, Entry> page = new LinkedHashMap<>();
    private final Set<BlueprintIdentity> saves = new LinkedHashSet<>();
    private SingleplayerSession session;
    private BlueprintIdentity selected, publishing;
    private BlueprintCoverRender view, save;
    private boolean reading, invalidated, idle;

    BlueprintCovers(ClientRuntime client, Executor worker, SharedContentAccess content, PreviewPlanner planner,
        PreviewBackend backend) {
        this.client = client;
        this.worker = worker;
        this.content = content;
        this.planner = planner;
        this.backend = backend;
        revision = client.uiDomain().signal(null);
    }

    void session(SingleplayerSession next) {
        if (session == next) return;
        closeRender(view);
        closeRender(save);
        for (Entry entry : page.values()) entry.retired = true;
        session = next;
        saves.clear();
        selected = null;
        publishing = null;
        page.clear();
        revision.changed();
    }

    /** stitch 事件可在状态域外发生；下一次客户端推进先淘汰旧 UV。 */
    void invalidate() {
        invalidated = true;
    }

    public void show(List<BlueprintSummary> cards, BlueprintIdentity selection) {
        if (session == null) return;
        selected = selection;
        Map<BlueprintIdentity, Entry> previous = new LinkedHashMap<>(page);
        page.clear();
        for (BlueprintSummary card : cards) {
            Entry entry = previous.remove(card.identity);
            Path file = session.cardFile(card.identity);
            if (entry != null && !entry.file.equals(file)) {
                entry.retired = true;
                entry = null;
            }
            page.put(card.identity, entry == null ? new Entry(card, file) : entry);
        }
        for (Entry entry : previous.values()) entry.retired = true;
        if (view != null && !view.identity.equals(selected)) {
            Entry old = page.get(view.identity);
            if (old == null || !old.small() || selected != null) closeRender(view);
        }
        idle = false;
        revision.changed();
    }

    public void refresh() {
        closeRender(view);
        page.replaceAll((id, entry) -> {
            entry.retired = true;
            return new Entry(entry.card, session.cardFile(id));
        });
        idle = false;
        revision.changed();
    }

    public ImageSource image(BlueprintIdentity id) {
        revision.get();
        Entry entry = page.get(id);
        return entry == null ? null : entry.image;
    }

    public String problem(BlueprintIdentity id) {
        revision.get();
        Entry entry = page.get(id);
        return entry == null ? "" : entry.problem;
    }

    public boolean busy(BlueprintIdentity id) {
        revision.get();
        Entry entry = page.get(id);
        return saves.contains(id) || entry != null && !entry.empty && entry.image == null && entry.problem.isEmpty();
    }

    public void captured(SingleplayerSession owner, BlueprintIdentity id) {
        if (owner == QzArchitect.proxy.session() && owner.ready()) {
            session(owner);
            enqueue(id);
        }
    }

    public void regenerate(BlueprintIdentity id) {
        if (id.equals(selected) && page.containsKey(id)) enqueue(id);
    }

    private void enqueue(BlueprintIdentity id) {
        if (saves.contains(id)) return;
        if (saves.size() >= MAX_SAVES) {
            problem(id, "预览图队列已满，请稍后在蓝图库更新");
            return;
        }
        if (view != null && id.equals(view.identity)) closeRender(view);
        saves.add(id);
        idle = false;
        Entry entry = page.get(id);
        if (entry != null) entry.problem = "";
        revision.changed();
    }

    void advance(long deadline) {
        if (session == null) return;
        if (!session.ready()) {
            if (!session.problem().isEmpty()) session(null);
            return;
        }
        if (invalidated) {
            invalidated = false;
            closeRender(save);
            refresh();
        }
        if (idle) return;
        boolean loading = reading || !page.isEmpty() && readPage();
        if (save == null && publishing == null && !saves.isEmpty()) {
            save = begin(saves.iterator().next());
        }
        if (view == null) {
            BlueprintIdentity id = nextView();
            if (id != null) view = begin(id);
        }
        // 写回与用户当前查看各自只占一个有界流。服务器正在压缩图片时，查看无需等候。
        if (view != null) {
            long now = System.nanoTime();
            advance(view, save == null ? deadline : now + Math.max(0, deadline - now) / 2);
        }
        if (save != null) advance(save, deadline);
        idle = !loading && view == null && saves.isEmpty() && nextView() == null;
    }

    private BlueprintCoverRender begin(BlueprintIdentity id) {
        return new BlueprintCoverRender(id, session.cardFile(id), client, worker, content, planner, backend);
    }

    private void advance(BlueprintCoverRender render, long deadline) {
        // 改名不改变正文。只淘汰持有旧路径的绘制，保留原来的保存请求。
        if (!render.file.equals(session.cardFile(render.identity))) {
            closeRender(render);
            return;
        }
        boolean writing = render == save;
        BlueprintIdentity id = render.identity;
        try {
            byte[] pixels = render.advance(deadline);
            if (pixels == null) return;
            closeRender(render);
            if (writing && pixels.length != 0) publish(id, pixels);
            else accept(id, pixels);
        } catch (Exception | LinkageError error) {
            closeRender(render);
            LOG.error("蓝图预览图生成失败：" + id, error);
            problem(id, message(error));
        }
    }

    private void closeRender(BlueprintCoverRender render) {
        if (render == null) return;
        if (render == save) save = null;
        if (render == view) view = null;
        render.close();
    }

    private BlueprintIdentity nextView() {
        if (needsRender(page.get(selected))) return selected;
        // 小旧卡可直接补列表缩略图；大图只响应明确选择，不因翻页扫描整份蓝图。
        for (Entry entry : page.values()) {
            if (needsRender(entry) && entry.small()) return entry.card.identity;
        }
        return null;
    }

    private boolean needsRender(Entry entry) {
        return entry != null && entry.checked && !entry.empty && entry.image == null && entry.problem.isEmpty()
            && !saves.contains(entry.card.identity);
    }

    private void publish(BlueprintIdentity id, byte[] pixels) {
        SingleplayerSession owner = session;
        QzArchitect.proxy.publishCover(owner, id, BlueprintPortrait.SIZE, pixels, result -> client.post(() -> {
            if (session != owner) return;
            publishing = null;
            if (result.success()) accept(id, pixels);
            else problem(id, result.error);
        }));
        publishing = id;
    }

    private void accept(BlueprintIdentity id, byte[] pixels) {
        saves.remove(id);
        Entry entry = page.get(id);
        if (entry != null) {
            // 空选区沿用原有卡片，不把全透明位图写入磁盘或挂成可放大的图片。
            entry.empty = pixels.length == 0;
            if (!entry.empty) {
                entry.image = ImageSource.bitmap(new ImageContent(BlueprintPortrait.SIZE, BlueprintPortrait.SIZE, pixels));
            }
            entry.checked = true;
            entry.problem = "";
        }
        revision.changed();
    }

    private void problem(BlueprintIdentity id, String text) {
        if (saves.remove(id)) LOG.warn("蓝图预览图未保存：{}，{}", id, text);
        Entry entry = page.get(id);
        if (entry != null) {
            entry.checked = true;
            entry.problem = text;
        }
        revision.changed();
    }

    private static String message(Throwable error) {
        return error.getMessage() == null || error.getMessage().isEmpty() ? error.getClass().getSimpleName()
            : error.getMessage();
    }

    private boolean readPage() {
        List<Entry> batch = null;
        Entry first = page.get(selected);
        if (unread(first)) {
            batch = new ArrayList<>(4);
            batch.add(first);
        }
        for (Entry entry : page.values()) {
            if (entry == first || !unread(entry)) continue;
            if (batch == null) batch = new ArrayList<>(4);
            batch.add(entry);
            if (batch.size() == 4) break;
        }
        if (batch == null) return false;
        List<Entry> work = batch;
        SingleplayerSession owner = session;
        try {
            worker.execute(() -> {
                try {
                    for (Entry entry : work) {
                        if (!owner.ready()) break;
                        if (!entry.retired) read(owner, entry);
                    }
                } finally {
                    client.post(() -> reading = false);
                }
            });
            reading = true;
        } catch (RejectedExecutionException busy) {
            // 没有移交图片所有权，下一次按最新页重新选择。
        }
        return true;
    }

    private boolean unread(Entry entry) {
        return entry != null && !entry.checked && !saves.contains(entry.card.identity);
    }

    private void read(SingleplayerSession owner, Entry entry) {
        BlueprintIdentity id = entry.card.identity;
        try {
            ImageSource image = BlueprintCoverImage.load(entry.file, id, () -> owner.ready() && !entry.retired);
            client.post(() -> {
                if (entry != page.get(id) || !unread(entry)) return;
                entry.image = image;
                entry.checked = true;
                revision.changed();
            });
        } catch (IOException | RuntimeException error) {
            client.post(() -> {
                if (entry == page.get(id) && unread(entry)) problem(id, message(error));
            });
        }
    }

    private static final class Entry {

        final BlueprintSummary card;
        final Path file;
        ImageSource image;
        String problem = "";
        boolean checked, empty;
        volatile boolean retired;

        Entry(BlueprintSummary card, Path file) {
            this.file = file;
            this.card = card;
        }

        boolean small() {
            return card.sizeX <= PreviewPart.EDGE && card.sizeY <= PreviewPart.EDGE && card.sizeZ <= PreviewPart.EDGE;
        }
    }
}
