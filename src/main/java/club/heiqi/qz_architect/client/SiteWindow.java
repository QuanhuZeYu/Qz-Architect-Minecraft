package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import club.heiqi.qz_architect.client.PreviewBackend.Mesh;
import club.heiqi.qz_architect.client.PreviewPart.Key;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.construction.SiteInspection.Cell;
import club.heiqi.qz_architect.core.construction.SiteInspection.Result;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 同一投影代次内的近处可见分区。格位一旦移出窗口或被世界更新，旧回执就失去写入资格。 */
final class SiteWindow {

    static final class Slot {

        final Key key;
        final Cell cell;
        Result result;

        Slot(Key key, Cell cell) {
            this.key = key;
            this.cell = cell;
        }
    }

    private final Set<Slot> waiting = new LinkedHashSet<>();
    private Map<Key, Slot> slots = Collections.emptyMap();
    private List<Mesh> parts = Collections.emptyList();
    private long revision = -1;
    int available;
    boolean limited;

    Iterable<Slot> slots() {
        return slots.values();
    }

    /** 不沿用图形网格的到达顺序。相机转向后按已发布的近远顺序保留完整分区。 */
    boolean synchronize(PreviewSession preview) {
        PreviewWorkset workset = preview.workset;
        if (revision == workset.revision()) return false;
        revision = workset.revision();
        List<Mesh> next = new ArrayList<>();
        int count = 0;
        for (Key part : workset.visibleParts()) {
            Mesh mesh = preview.meshes.get(part);
            if (mesh == null || mesh.cells.isEmpty()) continue;
            count += mesh.cells.size();
            if (count <= SiteOverlay.MAX_CELLS) next.add(mesh);
        }
        boolean bounded = count > SiteOverlay.MAX_CELLS || workset.limited();
        boolean changed = available != count || limited != bounded;
        available = count;
        limited = bounded;
        if (parts.equals(next)) return changed;
        parts = next;
        Map<Key, Slot> kept = new LinkedHashMap<>();
        for (Mesh mesh : parts) {
            for (Key key : mesh.cells) {
                Slot value = slots.get(key);
                if (value == null) value = create(key, preview.transform);
                kept.put(key, value);
            }
        }
        waiting.removeIf(slot -> !kept.containsKey(slot.key));
        slots = kept;
        return true;
    }

    private Slot create(Key key, SpatialTransform transform) {
        long[] point = transform.cell(key.x, key.y, key.z);
        Slot slot = new Slot(key, new Cell(point[0], point[1], point[2]));
        waiting.add(slot);
        return slot;
    }

    boolean invalidate(Predicate<Cell> changed) {
        if (changed == null) return false;
        boolean any = false;
        for (Map.Entry<Key, Slot> entry : slots.entrySet()) {
            Slot old = entry.getValue();
            if (waiting.contains(old) || !changed.test(old.cell)) continue;
            Slot next = new Slot(old.key, old.cell);
            entry.setValue(next);
            // 把反复变化的格放回队尾，不让它阻挡尚未检查的格。
            waiting.add(next);
            any |= old.result != null;
        }
        return any;
    }

    List<Slot> take() {
        if (waiting.isEmpty()) return Collections.emptyList();
        List<Slot> next = new ArrayList<>(SiteInspection.MAX_CELLS);
        Iterator<Slot> it = waiting.iterator();
        while (it.hasNext() && next.size() < SiteInspection.MAX_CELLS) {
            next.add(it.next());
            it.remove();
        }
        return next;
    }

    void accept(List<Slot> batch, List<Result> results) {
        if (results.size() != batch.size()) throw new IllegalStateException("范围检查回执数量不符");
        for (int i = 0; i < batch.size(); i++) {
            Slot slot = batch.get(i);
            Result result = results.get(i);
            if (!slot.cell.equals(result.cell)) throw new IllegalStateException("范围检查回执顺序不符：" + slot.key);
            if (slots.get(slot.key) == slot) slot.result = result;
        }
    }
}
