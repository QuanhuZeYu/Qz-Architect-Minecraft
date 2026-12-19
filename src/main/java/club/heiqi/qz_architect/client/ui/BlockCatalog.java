package club.heiqi.qz_architect.client.ui;

import java.util.List;
import java.util.Locale;

import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;

/** 目录由宿主增量填充；搜索、分页和选择沿用同一组方块语义。 */
abstract class BlockCatalog {

    static final class Entry {
        final Sample sample;
        final String registry;
        final String mod;
        private final String keywords;
        private final String origin;
        private final String variant;

        Entry(Sample sample, String id, String mod) {
            this.sample = sample;
            this.registry = id + ":" + sample.metadata;
            this.mod = mod;
            int separator = id.indexOf(':');
            String namespace = separator < 0 ? id : id.substring(0, separator);
            this.origin = (namespace + " " + mod).toLowerCase(Locale.ROOT);
            this.variant = "#" + sample.metadata;
            keywords = (sample.keywords() + " " + registry + " " + sample.material.identity + " " + mod)
                .toLowerCase(Locale.ROOT);
        }

        boolean matches(String[] terms) {
            for (String term : terms) {
                if (term.startsWith("@")) {
                    if (!origin.contains(term.substring(1))) return false;
                } else if (term.startsWith("#")) {
                    if (!term.equals(variant)) return false;
                } else if (term.indexOf(':') != term.lastIndexOf(':')) {
                    if (!registry.equalsIgnoreCase(term)) return false;
                } else if (!keywords.contains(term)) {
                    return false;
                }
            }
            return true;
        }
    }

    abstract boolean ready();

    abstract List<Entry> entries();

    abstract void advance(int version);
}
