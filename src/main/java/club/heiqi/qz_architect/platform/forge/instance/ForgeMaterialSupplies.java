package club.heiqi.qz_architect.platform.forge.instance;

import java.io.IOException;
import java.util.Objects;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.material.MaterialDemand;

/** 物品与量化材料共用精确账户；单位和转换由宿主提供者声明，核心只保存真实数量。 */
public final class ForgeMaterialSupplies {
    public interface Provider {
        /** 只读验证完整规范身份；空文本表示支持。不得修改资料或访问世界。 */
        String problem(MaterialDemand.Row material) throws IOException;
        /** 稳定单位标识由客户端本地化；不同单位不相加，物品默认使用 item。 */
        String unit(MaterialDemand.Row material);
        default String label(MaterialDemand.Row material) { return material.identity; }
        /** 可选的真实物品图标，null表示客户端应使用单位图标，不能伪造资源物品。 */
        default MaterialDemand.Row displayItem(MaterialDemand.Row material) { return null; }
        default boolean physicalItems() { return false; }
        default boolean creativeAllowed(MaterialDemand.Row material) { return false; }
        /** 来源是独立单件副本；只读报价不得改变外部状态，null表示不能转换该来源。 */
        default Conversion quote(MaterialDemand.Row material, ItemStack single, long maximum) throws IOException { return null; }
        /** 在独立副本上真实drain/discharge；返回净交付量和精确余物，不接触背包或账户。 */
        default Conversion consume(MaterialDemand.Row material, ItemStack single, long maximum) throws IOException { return null; }
    }

    /** 单件来源的转换结果；quantity为目标材料的真实单位量，余物仍是真实单件物品。 */
    public static final class Conversion {
        public final long quantity;
        private final ItemStack remainder;
        public Conversion(long quantity, ItemStack remainder) {
            if (quantity <= 0 || remainder != null && remainder.stackSize != 1)
                throw new IllegalArgumentException("供给转换数量或单件余物无效");
            this.quantity = quantity;
            this.remainder = remainder == null ? null : remainder.copy();
        }
        public ItemStack remainder() { return remainder == null ? null : remainder.copy(); }
    }

    /** 报价绑定本份提供者快照、精确单件来源和确认的转换输出；不持有活背包引用。 */
    public static final class Quote {
        public final long revision, quantity, maximum;
        private final Snapshot owner;
        private final Provider provider;
        private final MaterialDemand.Row material;
        private final MaterialContainer.Key source, remainder;
        private Quote(Snapshot owner, Provider provider, MaterialDemand.Row material, MaterialContainer.Key source,
            MaterialContainer.Key remainder, long maximum, long quantity) {
            this.owner = owner; this.provider = provider; this.material = material;
            this.source = source; this.remainder = remainder;
            this.revision = owner.revision(); this.quantity = quantity; this.maximum = maximum;
        }
        /** 空间规划使用报价的精确余物副本，不调用真实转换。 */
        public ItemStack remainder() throws IOException {
            if (remainder == null) return null;
            ItemStack item = ForgeStoredItems.restore(remainder, 1);
            if (item == null) throw new IOException("报价余物无法精确恢复");
            return item;
        }
    }

    private static final ContentRegistry<Provider> REGISTRY = new ContentRegistry<>("host:material-supply");
    private static final Provider ITEMS = new Provider() {
        public String problem(MaterialDemand.Row material) throws IOException {
            return ForgeStoredItems.restore(keyOf(material), 1) == null ? "物品暂缺完整精确重建能力：" + material.identity : "";
        }
        public String unit(MaterialDemand.Row material) { return "item"; }
        public MaterialDemand.Row displayItem(MaterialDemand.Row material) { return material.withCount(1); }
        public boolean physicalItems() { return true; }
        public boolean creativeAllowed(MaterialDemand.Row material) { return true; }
    };
    private ForgeMaterialSupplies() {}
    public static void register(String identity, String provider, String replaces, Provider capability) {
        REGISTRY.register(identity, provider, replaces, capability);
    }
    public static long revision() { return REGISTRY.revision(); }
    public static Snapshot snapshot() { return new Snapshot(REGISTRY.snapshot()); }

    /** 账户键沿既有宿主规范字节；提供者负责验证data规范性，不能重写已持久化精确身份。 */
    private static MaterialContainer.Key keyOf(MaterialDemand.Row row) {
        return new MaterialContainer.Key(ForgeMaterialItems.key(row.identity, row.damage, row.data()),
            row.identity, row.damage, row.data());
    }
    public static MaterialDemand.Row row(MaterialContainer.Key key, long count) {
        return new MaterialDemand.Row(key.identity, key.damage, count, key.tag());
    }
    public static MaterialDemand.Row row(Material material) {
        return new MaterialDemand.Row(material.identity, material.damage, material.count, material.data());
    }
    private static boolean same(MaterialContainer.Key first, MaterialContainer.Key second) {
        return first == null || second == null ? first == second
            : first.key.equals(second.key) && first.identity.equals(second.identity) && first.damage == second.damage
                && java.util.Arrays.equals(first.tag(), second.tag());
    }
    private static ItemStack single(ItemStack source) {
        if (source == null || source.stackSize <= 0) throw new IllegalArgumentException("供给来源没有实际物品");
        ItemStack result = source.copy(); result.stackSize = 1; return result;
    }
    private static MaterialContainer.Key exactRemainder(Conversion conversion) throws IOException {
        ItemStack remainder = conversion.remainder();
        if (remainder == null) return null;
        MaterialContainer.Key key = ForgeStoredItems.key(remainder);
        if (key == null || ForgeStoredItems.restore(key, 1) == null) throw new IOException("供给余物无法完整重建");
        return key;
    }

    public static final class Snapshot {
        private final ContentRegistry<Provider> providers;
        private Snapshot(ContentRegistry<Provider> providers) { this.providers = providers; }
        public long revision() { return providers.revision(); }
        public boolean current() { return revision() == ForgeMaterialSupplies.revision(); }
        public Provider provider(MaterialDemand.Row material) {
            Provider declared = providers.find(material.identity);
            if (declared != null) return declared;
            Object registered = Item.itemRegistry.getObject(material.identity);
            return registered instanceof Item && material.identity.equals(Item.itemRegistry.getNameForObject(registered)) ? ITEMS : null;
        }
        public MaterialContainer.Key key(MaterialDemand.Row material) { return keyOf(material); }
        public MaterialContainer.Key key(Material material) { return keyOf(row(material)); }
        public String problem(MaterialDemand.Row material) throws IOException {
            Objects.requireNonNull(material);
            Provider provider = provider(material);
            if (provider == null) return "当前宿主缺少材料供给者：" + material.identity;
            Object item = Item.itemRegistry.getObject(material.identity);
            boolean registeredItem = item instanceof Item && material.identity.equals(Item.itemRegistry.getNameForObject(item));
            if (provider.physicalItems() != registeredItem)
                return "物品身份与量化供给身份不能互用：" + material.identity;
            if (provider.physicalItems() && !"item".equals(provider.unit(material)))
                return "真实物品供给必须按件计量：" + material.identity;
            String problem = Objects.requireNonNull(provider.problem(material));
            if (!problem.isEmpty()) return problem;
            String unit = provider.unit(material);
            return unit == null || unit.isEmpty() ? "材料供给者未声明单位：" + material.identity : "";
        }
        public String problem(Material material) throws IOException { return problem(row(material)); }
        public void require(MaterialDemand.Row material) throws IOException {
            String problem = problem(material);
            if (!problem.isEmpty()) throw new IOException(problem);
        }
        public boolean physicalItems(MaterialDemand.Row material) {
            Provider provider = provider(material); return provider != null && provider.physicalItems();
        }
        public String unit(MaterialDemand.Row material) {
            Provider provider = provider(material); return provider == null ? "" : provider.unit(material);
        }
        public String label(MaterialDemand.Row material) {
            Provider provider = provider(material); return provider == null ? material.identity : provider.label(material);
        }
        public MaterialDemand.Row displayItem(MaterialDemand.Row material) {
            Provider provider = provider(material); return provider == null ? null : provider.displayItem(material);
        }
        public String creativeProblem(MaterialDemand.Row material) throws IOException {
            String problem = problem(material);
            if (!problem.isEmpty()) return problem;
            return provider(material).creativeAllowed(material) ? "" : "材料提供者未授权创造供给：" + material.identity;
        }
        public String withdrawalProblem(MaterialDemand.Row material) throws IOException {
            String problem = problem(material);
            if (!problem.isEmpty()) return problem;
            return physicalItems(material) ? "" : "量化材料需专用承载取回能力，保留账户：" + material.identity;
        }
        public Quote quote(MaterialDemand.Row material, ItemStack source, long maximum) throws IOException {
            if (maximum <= 0) return null;
            require(material);
            Provider provider = provider(material);
            if (provider.physicalItems()) return null;
            ItemStack copied = single(source);
            MaterialContainer.Key before = ForgeStoredItems.key(copied);
            if (before == null || ForgeStoredItems.restore(before, 1) == null) return null;
            Conversion result = provider.quote(material, copied, maximum);
            if (result == null) return null;
            if (result.quantity > maximum) throw new IOException("供给报价超过请求数量");
            MaterialContainer.Key remainder = exactRemainder(result);
            if (same(before, remainder)) throw new IOException("供给报价未消耗精确来源");
            return new Quote(this, provider, material, before, remainder, maximum, result.quantity);
        }
        public Conversion consume(Quote quote, ItemStack source) throws IOException {
            if (quote == null || quote.owner != this) throw new IOException("供给报价不属于当前固定能力");
            ItemStack copied = single(source);
            if (!same(quote.source, ForgeStoredItems.key(copied))) throw new IOException("供给来源已变化");
            Conversion result = quote.provider.consume(quote.material, copied, quote.maximum);
            if (result == null || result.quantity != quote.quantity || !same(quote.remainder, exactRemainder(result)))
                throw new IOException("供给实际转换与报价不符，保留实际来源");
            return result;
        }
        /** 有界背包只读报价；available按资源单位计数，物理来源件数不冒充资源量。 */
        public long available(MaterialDemand.Row material, ItemStack[] sources, int maximumConversions) throws IOException {
            require(material);
            long total = 0; int converted = 0;
            if (physicalItems(material)) {
                MaterialContainer.Key wanted = key(material);
                for (ItemStack source : sources) {
                    MaterialContainer.Key item = ForgeStoredItems.key(source);
                    if (same(wanted, item)) total = Math.addExact(total, source.stackSize);
                }
                return total;
            }
            for (ItemStack source : sources) {
                if (source == null || converted >= maximumConversions || total >= material.count) continue;
                for (int n = 0; n < source.stackSize && converted < maximumConversions && total < material.count; n++) {
                    Quote quote = quote(material, source, material.count - total);
                    if (quote == null) break;
                    total = Math.addExact(total, quote.quantity); converted++;
                }
            }
            return total;
        }
    }
}
