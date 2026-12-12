package club.heiqi.qz_architect.client.ui;

import java.util.function.Consumer;

import club.heiqi.qz_architect.client.MaterialExport;
import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.material.MaterialPreparation.Item;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation.Page;

/** 在客户端分片解释本地化名称。写完一页再读下一页，供给或库存变化则收掉临时文件。 */
final class MaterialShortages extends MaterialWalk {

    private final InstanceFacts target;
    private final InstancePort names;
    private final int language;
    private final PanelText text;
    private final Consumer<String> finish;
    private final MaterialExport file;
    private Page current;
    private int index;
    private long count;
    private StringBuilder buffer;

    MaterialShortages(InstancePort port, InstanceFacts target, PanelText text, Consumer<String> finish) {
        super(port, target.id, null);
        this.target = target;
        this.text = text;
        this.finish = finish;
        language = port.materialLanguage();
        names = port.materialScope(null);
        file = port.beginExport(target.id);
    }

    @Override
    void accept(Page source, boolean continuation) {
        MaterialPreparation.Page page = source.page;
        if (!page.complete || page.refreshing || current != null) return;
        if (!page.remaining || page.tracking != target.construction.tracking || !matches()) {
            invalidated();
            return;
        }
        current = source;
        names.presentMaterials(current);
        index = 0;
        buffer = new StringBuilder();
        if (!continuation) header(page);
        advance();
    }

    private boolean matches() {
        return port.session().instances().find(target.id) == target && language == port.materialLanguage();
    }

    private void header(MaterialPreparation.Page page) {
        boolean estimate = MaterialPreparationModel.estimated(page);
        String tracking = text.text(page.tracking == Tracking.STATIC ? "tracking_static_short" : "tracking_dynamic_short");
        line(text.text("materials_export_title", tracking, target.id, target.content.id, page.containerRevision));
        line(text.text("materials_export_scope"));
        if (estimate || page.unresolved > 0) {
            line(text.text(estimate ? "materials_export_estimate" : "materials_export_lower", page.unresolved));
            line(text.text("materials_verification", page.unverified, page.unloaded, page.conflicts, page.unsupported));
        }
        line("");
        line(text.text("materials_export_columns"));
    }

    private void line(String value) {
        buffer.append(value).append(System.lineSeparator());
    }

    private void advance() {
        if (!active()) return;
        if (!matches()) {
            invalidated();
            return;
        }
        long deadline = System.nanoTime() + 750_000L;
        while (index < current.page.rows.size()) {
            Item item = current.page.rows.get(index++);
            if (item.missing > 0) row(item);
            if (System.nanoTime() >= deadline) {
                port.post(this::advance);
                return;
            }
        }
        String next = current.page.nextCursor;
        if (next == null) line(text.text("materials_export_total", count));
        names.presentMaterials(null);
        file.append(buffer.toString(), next == null, result -> {
            if (!active()) return;
            if (!result.success()) failed(result.error);
            else if (next == null) finish.accept(text.text("materials_export_done", count, result.value));
            else {
                current = null;
                read(next);
            }
        });
        buffer = null;
    }

    private void row(Item item) {
        count = Math.incrementExact(count);
        String bound = MaterialPreparationModel.prefix(current.page, item);
        String code = item.material.identity + ":" + item.material.damage;
        if (item.material.dataBytes() > 0) code += " #" + item.key;
        line(bound + item.missing + " | " + field(MaterialItemView.unit(text, names, item.material)) + " | "
            + field(names.materialName(item.material)) + " | " + bound + item.material.count + " | "
            + item.stored + " | " + item.available + " | " + singleLine(code));
    }

    private static String singleLine(String value) {
        return value.replace('\r', ' ').replace('\n', ' ').replace('|', '／');
    }

    private static String field(String value) {
        String single = singleLine(value);
        int limit = MaterialDemand.MAX_IDENTITY_LENGTH;
        return single.length() <= limit ? single : single.substring(0, limit) + "…";
    }

    @Override
    void invalidated() {
        failed(text.text("materials_export_changed"));
    }

    @Override
    void failed(String message) {
        finish.accept(text.text("materials_export_failed", message));
    }

    @Override
    public void close() {
        super.close();
        file.close();
        names.presentMaterials(null);
    }
}
