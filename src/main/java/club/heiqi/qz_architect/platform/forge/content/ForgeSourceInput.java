package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.content.BuiltinContentSemantics;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.ForgeCaptureSource;

/** 新捕获与已有 SOURCE 共用输入投影；历史数字身份缺少来源映射时明确保留缺口。 */
public final class ForgeSourceInput implements ContentSemantics.InputMapper {

    public interface SourceAdapter {
        default String contract(String identity) { return identity; }
        default String contract(SemanticValue source, int metadata, NBTTagCompound data) { return contract(SemanticFields.text(source, "identity")); }
        default String contract(ForgeCaptureSource.Cell cell) throws IOException { return contract(cell.identity); }
        default boolean requiresSource() { return true; }
        SemanticValue decode(String identity, int metadata);
        default SemanticValue extras(String contract, SemanticValue state, NBTTagCompound data, boolean captured, long x, long y, long z) throws IOException { return state; }
        /** 嵌套来源按本次输入的固定子表解码。 */
        default SemanticValue extras(ForgeSourceInput input, String contract, SemanticValue state, NBTTagCompound data, boolean captured, long x, long y, long z) throws IOException { return extras(contract, state, data, captured, x, y, z); }
        /** 只解释已保存的命名观测；缺席时保持正式属性，不查询世界或猜测运行状态。 */
        default SemanticValue observations(String contract, SemanticValue state, SemanticValue facts) throws IOException { return state; }
    }
    private static final ContentRegistry<SourceAdapter> EXTENSIONS = new ContentRegistry<>("source:block");
    private static final ForgeSourceInput LIVE_INPUT = new ForgeSourceInput(EXTENSIONS);
    /** 实例只消费所属子表；静态捕获入口单独使用实时表。 */
    private final ContentRegistry<SourceAdapter> extensions;

    public ForgeSourceInput() { this(EXTENSIONS); }
    private ForgeSourceInput(ContentRegistry<SourceAdapter> extensions) { this.extensions = extensions; }
    @Override public ForgeSourceInput snapshot() { return new ForgeSourceInput(extensions.snapshot()); }
    @Override public long revision() { return extensions.revision(); }
    public static long currentRevision() { return EXTENSIONS.revision(); }
    public static void register(String identity, String provider, String replaces, SourceAdapter adapter) { EXTENSIONS.register(identity, provider, replaces, adapter); }
    public static SourceAdapter extension(String identity) { return EXTENSIONS.find(identity); }

    public static final String COMPLETE = "semantic_complete";

    @Override
    public boolean accepts(ContentRecord record) {
        return ContentRecord.SOURCE.equals(record.ref.partition) && "forge:block_source".equals(record.contract)
            || ContentRecord.ENTRY.equals(record.ref.partition) && !SemanticFields.flag(record.value, COMPLETE)
                && (club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.kind(record.contract) != null
                    || extensions.find(record.contract) != null)
            || ContentRecord.ENTRY.equals(record.ref.partition) && record.contract.equals("minecraft:beacon")
                && (SemanticFields.get(record.value, "beacon_primary") == null
                    || SemanticFields.get(record.value, "beacon_secondary") == null);
    }

    @Override
    public String sourceContract(ContentRecord record) {
        if (!ContentRecord.ENTRY.equals(record.ref.partition)) return null;
        String identity = record.contract;
        SourceAdapter adapter = extensions.find(identity);
        return identity.equals("minecraft:flower_pot") || identity.equals("minecraft:skull")
            || identity.equals("minecraft:noteblock") || identity.equals("minecraft:beacon")
            || adapter != null && adapter.requiresSource() ? "forge:creative_block_source" : null;
    }

    @Override
    public boolean acceptsBudget(ContentRecord record) {
        return accepts(record) || source(record) != null;
    }

    @Override
    public long interpretationWorkspaceBytes(ContentSemantics context, ContentRecord record) {
        // SOURCE 的输出身份可能改变，扩展也可能引入嵌套内容，仍由注册快照给出上界。
        if (!ContentRecord.ENTRY.equals(record.ref.partition) || extensions.find(record.contract) != null) {
            return context.maximumInterpretationBytes();
        }
        return BuiltinContentSemantics.legacyBlockWorkspaceBytes(context, record);
    }

    @Override
    public long projectedBytes(ContentRecord record) throws IOException {
        SemanticValue value = source(record), data = SemanticFields.get(value, "data"),
            raw = SemanticFields.get(data, "raw");
        if (raw == null) return record.value.memoryBytes();
        long projected = ForgeSemanticNbt.projectedBytes(raw.bytes());
        return Math.addExact(record.value.memoryBytes(), projected);
    }

    @Override
    public ContentRecord project(ContentRecord record, ContentRecord sourceContext) throws IOException {
        if (ContentRecord.ENTRY.equals(record.ref.partition)) {
            if (SemanticFields.flag(record.value, COMPLETE)) return record.contract.equals("minecraft:beacon")
                ? new ContentRecord(record.ref, record.contract, ForgeBeaconEffects.normalize(record.value)) : record;
            SemanticValue source = sourceContext == null ? null : source(sourceContext);
            NBTTagCompound data = sourceContext == null ? null : tag(source);
            SemanticValue state = extras(this, record.contract, record.value, data, false, 0, 0, 0);
            state = observations(extensions, record.contract, state, SemanticFields.get(source, "observations"));
            if (sourceContract(record) != null && sourceContext == null) state = gap(state, "旧正式记录缺少完整来源配置");
            return new ContentRecord(
                record.ref,
                record.contract,
                SemanticFields.with(state, COMPLETE, SemanticValue.bool(true)));
        }
        SemanticValue source = source(record);
        if (source == null) return record;
        String identity = SemanticFields.text(source, "identity");
        int metadata = SemanticFields.integer(source, "metadata", -1);
        if (identity == null || metadata < 0) throw new IOException("来源缺少方块身份或状态：" + record.ref);
        SourceAdapter adapter = extensions.find(identity);
        NBTTagCompound data = tag(source);
        String contract = adapter == null ? identity : adapter.contract(source, metadata, data);
        SemanticValue state = decode(extensions, contract, metadata);
        state = extras(this, contract, state, data, false, 0, 0, 0);
        if (ContentRecord.SOURCE.equals(record.ref.partition) && data != null && data.hasKey("id", 8)) {
            VanillaSpatialContracts.Kind kind = VanillaSpatialContracts.kind(contract);
            String type = data.getString("id");
            // 旧来源以自身实体类型声明配置载体，目标原版契约与姿态保持不变。
            SourceAdapter typed = extensions.find(contract);
            if (typed != null) state = typed.extras(this, contract, state, data, false, 0, 0, 0);
        }
        state = observations(extensions, contract, state, SemanticFields.get(source, "observations"));
        return new ContentRecord(
            new RecordRef(ContentRecord.ENTRY, record.ref.id),
            contract,
            SemanticFields.with(state, COMPLETE, SemanticValue.bool(true)));
    }

    public static SemanticValue observe(String contract, int metadata, NBTTagCompound data) throws IOException {
        return observe(LIVE_INPUT, contract, metadata, data);
    }

    /** 固定用途观察现场时保留captured语义，避免complete正式记录绕过所属来源版本。 */
    public SemanticValue observeContent(String contract, int metadata, NBTTagCompound data) throws IOException {
        return observe(this, contract, metadata, data);
    }

    private static SemanticValue observe(ForgeSourceInput input, String contract, int metadata, NBTTagCompound data) throws IOException {
        SemanticValue state = extras(input, contract, decode(input.extensions, contract, metadata), data, true, 0, 0, 0);
        return SemanticFields.with(state, COMPLETE, SemanticValue.bool(true));
    }

    public static SemanticValue capture(ForgeCaptureSource.Cell cell) throws IOException {
        return LIVE_INPUT.captureContent(LIVE_INPUT.captureContract(cell), cell);
    }

    SemanticValue captureContent(String contract, ForgeCaptureSource.Cell cell) throws IOException {
        SemanticValue state = decodeContent(contract, cell.metadata);
        NBTTagCompound data = cell.nbt == null ? null : NbtSnapshot.decode(cell.nbt);
        state = extras(
            this,
            contract,
            state,
            data,
            true,
            cell.x,
            cell.y,
            cell.z);
        state = observations(extensions, contract, state, cell.observations);
        if (data != null) {
            if (data.hasKey("Items", 9) && cell.inventorySlots >= 0) {
                SemanticValue inventory = InventoryCapture.ordinary(data, "Items", "Slot", cell.inventorySlots);
                if (inventory == null) state = gap(state, "普通库存未能完整命名化");
                else state = SemanticFields.with(state, "ordinary_inventory", inventory);
            }
        }
        if (contract.equals("minecraft:chest") || contract.equals("minecraft:trapped_chest"))
            state = SemanticFields.with(state, "inventory_external", SemanticValue.bool(true));
        if (cell.relations != null) {
            java.util.Map<String, SemanticValue> relations = new java.util.TreeMap<>();
            SemanticValue existing = SemanticFields.get(state, "relations");
            if (existing != null) relations.putAll(existing.propertyValues());
            relations.putAll(cell.relations.propertyValues());
            state = SemanticFields.with(state, "relations", SemanticFields.value(relations));
        }
        return SemanticFields.with(state, COMPLETE, SemanticValue.bool(true));
    }

    public static String contract(ForgeCaptureSource.Cell cell) throws IOException {
        return LIVE_INPUT.captureContract(cell);
    }

    String captureContract(ForgeCaptureSource.Cell cell) throws IOException {
        SourceAdapter adapter = extensions.find(cell.identity);
        return adapter == null ? cell.identity : adapter.contract(cell);
    }

    private static SemanticValue observations(ContentRegistry<SourceAdapter> extensions, String contract, SemanticValue state, SemanticValue facts) throws IOException {
        if (facts == null) return state;
        SourceAdapter adapter = extensions.find(contract);
        return adapter == null ? state : adapter.observations(contract, state, facts);
    }

    public static SemanticValue decode(String identity, int metadata) { return decode(EXTENSIONS, identity, metadata); }
    public SemanticValue decodeContent(String identity, int metadata) { return decode(extensions, identity, metadata); }

    private static SemanticValue decode(ContentRegistry<SourceAdapter> extensions, String identity, int metadata) {
        SourceAdapter adapter = extensions.find(identity);
        SemanticValue state = adapter == null ? ForgeVanillaStateCodec.decodeSpatial(identity, metadata) : adapter.decode(identity, metadata);
        if (state == null) state = SemanticValue.properties(
            SemanticValue.property("source_variant", SemanticValue.intValue(metadata)),
            SemanticValue.property("semantic_gap", SemanticValue.text("来源状态尚未声明完整语义规则")));
        return state;
    }

    public static SemanticValue extras(String contract, SemanticValue state, NBTTagCompound data, boolean captured,
        long x, long y, long z) throws IOException {
        return extras(LIVE_INPUT, contract, state, data, captured, x, y, z);
    }

    private static SemanticValue extras(ForgeSourceInput input, String contract, SemanticValue state,
        NBTTagCompound data, boolean captured, long x, long y, long z) throws IOException {
        ContentRegistry<SourceAdapter> extensions = input.extensions;
        if (data != null) {
            state = putMissing(state, "block_entity", SemanticValue.bool(true));
            state = putMissing(state, "properties", ForgeSemanticNbt.project(data));
        } else state = putMissing(
            state,
            "block_entity",
            SemanticValue.bool(club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.blockEntity(contract)));
        if (contract.equals("minecraft:beacon")) state = ForgeBeaconEffects.normalize(state);
        if (club.heiqi.qz_architect.content.vanilla.VanillaSignText.sign(contract))
            state = club.heiqi.qz_architect.content.vanilla.VanillaSignText.normalize(state);
        if (contract.equals("minecraft:flower_pot")) {
            String item = data == null ? "" : data.hasKey("Item", 8) ? data.getString("Item") : null;
            if (item == null && data.getInteger("Item") == 0) item = "";
            if (item == null && captured) {
                Item value = Item.getItemById(data.getInteger("Item"));
                if (value != null) item = (String) Item.itemRegistry.getNameForObject(value);
            }
            if (item == null) state = gap(state, "旧花盆数字物品身份缺少捕获时命名映射");
            else state = putMissing(state, "pot_item", SemanticValue.text(item));
            state = putMissing(state, "pot_damage", SemanticValue.intValue(data == null ? 0 : data.getInteger("Data")));
        } else if (contract.equals("minecraft:skull")) {
            state = putMissing(
                state,
                "skull_type",
                SemanticValue.intValue(data == null ? 0 : data.getByte("SkullType") & 255));
            state = putMissing(
                state,
                "skull_rotation",
                SemanticValue.intValue(data == null ? 0 : data.getByte("Rot") & 15));
        } else if (contract.equals("minecraft:noteblock"))
            state = putMissing(state, "note", SemanticValue.intValue(data == null ? 0 : data.getByte("note") & 255));
        if (data != null && data.hasKey("Items", 9)) {
            if (!captured && data.getTagList("Items", 10)
                .tagCount() > 0 && SemanticFields.get(state, "ordinary_inventory") == null)
                state = gap(state, "旧库存数字物品身份缺少捕获时命名映射");
            // 旧空列表无需数字身份映射，仍是明确空库存；缺省才保留目标现场。
            else if (captured || ((net.minecraft.nbt.NBTTagList) data.getTag("Items")).tagCount() == 0) {
                int slots = ordinarySlots(contract);
                if (slots >= 0) {
                    SemanticValue inventory = InventoryCapture.ordinary(data, "Items", "Slot", slots);
                    if (inventory == null) state = gap(state, "普通库存未能完整命名化");
                    else state = putMissing(state, "ordinary_inventory", inventory);
                }
            }
        }
        if (contract.equals("minecraft:jukebox") && data != null
            && (data.hasKey("RecordItem", 10) || data.getInteger("Record") != 0)) {
            if (!captured) state = gap(state, "旧唱片数字物品身份缺少捕获时命名映射");
            else {
                NBTTagCompound item = data.hasKey("RecordItem", 10) ? data.getCompoundTag("RecordItem")
                    : new NBTTagCompound();
                if (!data.hasKey("RecordItem", 10)) {
                    item.setShort("id", (short) data.getInteger("Record"));
                    item.setByte("Count", (byte) 1);
                    item.setShort("Damage", (short) 0);
                }
                SemanticValue record = InventoryCapture.item(item);
                if (record == null) state = gap(state, "唱片物品未能命名化");
                else state = putMissing(state, "record_item", record);
            }
        }
        if (contract.equals("minecraft:piston_extension") && data != null) {
            if (captured && data.hasKey("blockId", 3)) {
                Block moved = Block.getBlockById(data.getInteger("blockId"));
                String identity = moved == null ? null : (String) Block.blockRegistry.getNameForObject(moved);
                if (identity != null) {
                    SemanticValue nested = decode(extensions, identity, data.getInteger("blockData"));
                    state = SemanticFields.with(
                        state,
                        "moving_content",
                        SemanticValue.properties(
                            SemanticValue.property("identity", SemanticValue.text(identity)),
                            SemanticValue.property("state", nested)));
                    int outer = SemanticFields.integer(state, "source_variant", -1);
                    if (outer >= 0) state = SemanticFields.with(
                        state,
                        "moving_outer",
                        SemanticValue.properties(
                            SemanticValue.property("identity", SemanticValue.text(identity)),
                            SemanticValue.property("state", decode(extensions, identity, outer))));
                    state = SemanticFields.without(state, "semantic_gap");
                } else state = gap(state, "移动方块缺少命名身份");
            } else state = gap(state, "旧移动方块数字身份缺少捕获时命名映射");
            int facing = data.getInteger("facing");
            if (facing >= 0 && facing < 6) state = SemanticFields.with(
                state,
                "facing",
                SemanticValue.text(new String[] { "down", "up", "north", "south", "west", "east" }[facing]));
        }
        SourceAdapter extension = extensions.find(contract);
        if (extension != null) state = extension.extras(input, contract, state, data, captured, x, y, z);
        return club.heiqi.qz_architect.content.vanilla.VanillaChestNames.normalize(contract, state);
    }

    static int ordinarySlots(String identity) {
        switch (identity) {
            case "minecraft:chest":
            case "minecraft:trapped_chest":
                return 27;
            case "minecraft:furnace":
            case "minecraft:lit_furnace":
                return 3;
            case "minecraft:hopper":
                return 5;
            case "minecraft:dispenser":
            case "minecraft:dropper":
                return 9;
            case "minecraft:brewing_stand":
                return 4;
            case "minecraft:beacon":
                return 1;
            default:
                return -1;
        }
    }

    private static SemanticValue putMissing(SemanticValue state, String key, SemanticValue value) {
        return SemanticFields.get(state, key) == null ? SemanticFields.with(state, key, value) : state;
    }

    private static SemanticValue gap(SemanticValue state, String message) {
        return SemanticFields.with(state, "semantic_gap", SemanticValue.text(message));
    }

    public static SemanticValue source(ContentRecord record) {
        if (record == null
            || !"forge:block_source".equals(record.contract) && !"forge:creative_block_source".equals(record.contract))
            return null;
        SemanticValue value = ContentRecord.ANNEX.equals(record.ref.partition)
            ? SemanticFields.get(record.value, "data")
            : record.value;
        return "forge".equals(SemanticFields.text(value, "platform"))
            && "1.7.10".equals(SemanticFields.text(value, "game_version")) ? value : null;
    }

    public static NBTTagCompound tag(SemanticValue source) throws IOException {
        SemanticValue data = SemanticFields.get(source, "data");
        if (data == null) return null;
        SemanticValue raw = SemanticFields.get(data, "raw");
        if (!NbtSnapshot.DATA_TYPE.equals(SemanticFields.text(data, "data_type"))
            || !NbtSnapshot.ENCODING.equals(SemanticFields.text(data, "encoding"))
            || raw == null
            || raw.type != SemanticValue.Type.BYTES) throw new IOException("来源NBT包装无效");
        return NbtSnapshot.decode(raw.bytes());
    }
}
