package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.library.BlueprintKind;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;

/** 单机快速铺设的正文归当前存档。个人图库及其归档跨存档共享，不能按本世界的引用回收。 */
final class PlacementSources {

    final BlueprintIndex index;
    private final BlueprintManagement management;
    private BlueprintLibrary library;

    PlacementSources(Path root) {
        index = new BlueprintIndex(root.resolve("placement-sources"));
        management = new BlueprintManagement(index);
    }

    BlueprintIndex.Entry find(BlueprintIdentity content) {
        BlueprintIndex.Entry entry = index.find(content.id);
        return entry != null && content.equals(entry.identity) ? entry : null;
    }

    BlueprintLibrary source(BlueprintIdentity content, BlueprintLibrary fallback) {
        return find(content) == null ? fallback : library;
    }

    void close() {
        management.close();
    }

    /** 等存档完整读回且尚未开放新放置时回收。取消、放置失败、移除或上次保存结果未知均由最终快照裁决。 */
    final class Opening implements AutoCloseable {
        private final BlueprintIndex.Scan scan = index.scan();
        private final Set<UUID> referenced = new HashSet<>();
        private Iterator<InstanceFacts> instances;
        private Iterator<BlueprintIndex.Entry> sources;

        boolean advance(InstanceSnapshot snapshot, long deadline, BooleanSupplier active) throws IOException {
            if (library == null) {
                library = new BlueprintLibrary(index);
                if (!Files.isDirectory(index.directory(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("铺设目录无效");
            }
            if (!scan.advance(deadline, active)) return false;
            if (sources == null) {
                sources = index.entries().iterator();
                if (!sources.hasNext()) return true;
                instances = snapshot.iterator();
            }
            while (instances.hasNext()) {
                if (!active.getAsBoolean() || System.nanoTime() >= deadline) return false;
                referenced.add(instances.next().content.id);
            }
            while (sources.hasNext()) {
                if (!active.getAsBoolean() || System.nanoTime() >= deadline) return false;
                BlueprintIndex.Entry entry = sources.next();
                if (referenced.contains(entry.id) || entry.identity == null || !index.listed(entry)
                    || entry.kind != BlueprintKind.GEOMETRY) continue;
                try {
                    management.delete(entry.identity, entry.file);
                } catch (IOException busy) {
                    ServerRuntime.LOG.warn("暂时保留未引用的铺设来源：{}", entry.id, busy);
                }
            }
            return true;
        }

        @Override
        public void close() throws IOException {
            scan.close();
        }
    }
}
