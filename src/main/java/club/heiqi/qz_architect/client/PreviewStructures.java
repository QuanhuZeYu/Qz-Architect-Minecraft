package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import club.heiqi.qz_architect.core.library.SharedContentAccess;

/** 结构收集只调度扩展的有界游标；具体内容关系由对应内容能力解释。 */
public final class PreviewStructures {
    public interface Read { boolean advance(long deadline) throws IOException; PreviewPart result(); }
    public interface Capability {
        Read begin(SharedContentAccess.Lease lease, PreviewPart source, BooleanSupplier active);
        void clear();
    }
    private static final List<Supplier<Capability>> FACTORIES = new ArrayList<>();
    public static void register(Supplier<Capability> factory) { FACTORIES.add(factory); }
    private final List<Capability> capabilities = new ArrayList<>();
    public PreviewStructures() { for (Supplier<Capability> factory : FACTORIES) capabilities.add(factory.get()); }
    Read begin(SharedContentAccess.Lease lease, PreviewPart source, BooleanSupplier active) {
        return new Read() {
            private int index;
            private PreviewPart current = source;
            private Read read;
            public boolean advance(long deadline) throws IOException {
                while (index < capabilities.size()) {
                    if (System.nanoTime() >= deadline) return false;
                    if (read == null) read = capabilities.get(index).begin(lease, current, active);
                    if (!read.advance(deadline)) return false;
                    current = read.result(); read = null; index++;
                }
                return true;
            }
            public PreviewPart result() { return current; }
        };
    }
    void clear() { for (Capability capability : capabilities) capability.clear(); }
}
