package club.heiqi.qz_architect.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.content.vanilla.VanillaMaterialSemantics;
import club.heiqi.qz_architect.content.vanilla.VanillaPlacementOrientation;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 内容规则随 Qz 核心加载，原模组的存在性只约束宿主输出能力。 */
public final class BuiltinContentSemantics implements club.heiqi.qz_architect.core.content.ContentSemanticsProvider {

    /** 与空气不同，保留格不要求现场为空，任何施工模式都不写入。 */
    public static final String PRESERVE = "qz:preserve";

    private static final ContentSemantics.Capability BLOCKS = vanillaBlocks();

    public BuiltinContentSemantics() {}

    public void install() {
        ContentSemantics.register(PRESERVE, "qz:model", null, new ContentSemantics.Capability() {
            @Override
            public long interpretationWorkspaceBytes(ContentSemantics context, ContentRecord record) {
                // 保留格没有嵌套内容。按全注册表上界报价会在装有大型设备扩展时误拒绝空截面。
                return maximumInterpretationBytes();
            }

            @Override
            public Interpretation interpret(ContentRecord record) {
                return new Interpretation(PRESERVE, SemanticValue.properties(), false, java.util.Collections.emptyList(),
                    java.util.Collections.emptyList(), null, null, false, "");
            }
        });
        ContentSemantics.registerInput("qz:inventory", "qz:vanilla", null, new ContentSemantics.InputMapper() {
            public boolean accepts(ContentRecord record) { return ContentRecord.ANNEX.equals(record.ref.partition) && club.heiqi.qz_architect.content.vanilla.VanillaContracts.INVENTORY.equals(record.contract); }
            @Override public long interpretationWorkspaceBytes(ContentSemantics context, ContentRecord record) {
                // 此映射仅重包不可变inventory树；无正式能力时走有限generic包装，外部接管后保留其全局工作区。
                return context.capability(club.heiqi.qz_architect.core.construction.InventoryConstruction.CONTRACT) == null
                    ? 65536 : context.maximumInterpretationBytes();
            }
            public ContentRecord project(ContentRecord record, ContentRecord source) throws IOException {
                SemanticValue inventory = SemanticFields.get(record.value, "data");
                if (inventory == null) throw new IOException("库存附件缺少data：" + record.ref);
                return new ContentRecord(record.ref, club.heiqi.qz_architect.core.construction.InventoryConstruction.CONTRACT, SemanticValue.properties(SemanticValue.property("inventory", inventory)));
            }
        });
        club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.install();
        club.heiqi.qz_architect.content.vanilla.VanillaVehicles.install();
        for (String identity : VanillaSpatialContracts.identities().keySet()) {
            ContentSemantics.register(identity, "qz:vanilla", null, BLOCKS);
        }
    }

    /** 旧版普通格的输入只补缺省标记。仅在当前快照仍由本提供者解释时复用其逐项声明。 */
    public static long legacyBlockWorkspaceBytes(ContentSemantics context, ContentRecord record) {
        if (context.capability(record.contract) != BLOCKS || VanillaSpatialContracts.blockEntity(record.contract)) {
            return context.maximumInterpretationBytes();
        }
        return BLOCKS.interpretationWorkspaceBytes(context, record);
    }

    private static ContentSemantics.Capability vanillaBlocks() {
        return new ContentSemantics.Capability() {

            @Override
            public long interpretationWorkspaceBytes(ContentSemantics context, ContentRecord record) {
                return delegatesTransform(record.value) ? context.maximumInterpretationBytes() : maximumInterpretationBytes();
            }

            @Override
            public club.heiqi.qz_architect.core.construction.ConstructionData.Neighborhood neighborhood(
                Interpretation content) {
                return club.heiqi.qz_architect.content.vanilla.VanillaChestNeighborhood.forContent(content);
            }

            @Override
            public Interpretation interpret(ContentRecord record) throws IOException {
                return resolve(record);
            }

            @Override
            public SemanticValue fitOrientation(ContentSemantics context, String identity, SemanticValue source,
                SpatialTransform transform, SemanticValue exact) {
                if (delegatesTransform(source)) return null;
                return VanillaPlacementOrientation.fit(identity, defaults(identity, source), transform, exact);
            }

            @Override
            public SemanticValue transform(ContentSemantics context, String identity, SemanticValue state,
                SpatialTransform transform) throws IOException {
                state = defaults(identity, state);
                SemanticValue next = VanillaSpatialState.transform(state, transform);
                if (next != null && SemanticFields.get(state, "main_facing") != null) {
                    String facing = VanillaSpatialState.direction(SemanticFields.text(state, "main_facing"), transform);
                    if (facing != null) next = SemanticFields.with(next, "main_facing", SemanticValue.text(facing));
                }
                if (next != null && SemanticFields.get(state, "skull_rotation") != null) {
                    SemanticValue heading = VanillaSpatialState.transform(
                        SemanticValue.properties(
                            SemanticValue.property(
                                "heading_half_degrees",
                                SemanticValue.intValue(SemanticFields.integer(state, "skull_rotation", 0) * 45))),
                        transform);
                    if (heading == null) return null;
                    next = SemanticFields.with(
                        next,
                        "skull_rotation",
                        SemanticValue.intValue(
                            (int) (SemanticFields.get(heading, "heading_half_degrees")
                                .bits() / 45)));
                }
                SemanticValue directions = SemanticFields.get(state, "directions");
                if (next != null && directions != null) {
                    List<SemanticValue> values = new ArrayList<>();
                    for (SemanticValue entry : directions.list()) {
                        String face = VanillaSpatialState.direction(SemanticFields.text(entry, "facing"), transform);
                        if (face == null) throw new IOException("正式方向集合含未知方向");
                        values.add(SemanticFields.with(entry, "facing", SemanticValue.text(face)));
                    }
                    next = SemanticFields.with(next, "directions", SemanticValue.list(values));
                }
                SemanticValue sourceRelations = SemanticFields.get(state, "relations"),
                    main = SemanticFields.get(sourceRelations, "main");
                if (next != null && main != null && SemanticFields.get(main, "state") != null) {
                    SemanticValue targetMain = context.transformState(
                        SemanticFields.text(main, "identity"),
                        SemanticFields.get(main, "state"),
                        transform);
                    if (targetMain == null) return null;
                    next = SemanticFields.with(
                        next,
                        "relations",
                        SemanticFields.with(sourceRelations, "main", SemanticFields.with(main, "state", targetMain)));
                }
                if (next != null) for (Map.Entry<String, SemanticValue> field : state.propertyValues()
                    .entrySet())
                    if (field.getKey()
                        .startsWith("material_")
                        || field.getKey()
                            .startsWith("moving_")) {
                                String nestedIdentity = SemanticFields.text(field.getValue(), "identity");
                                SemanticValue nestedState = SemanticFields.get(field.getValue(), "state");
                                if (nestedIdentity == null || nestedState == null) continue;
                                SemanticValue nested = context.transformState(nestedIdentity, nestedState, transform);
                                if (nested == null) {
                                    List<SemanticValue> basis = new ArrayList<>();
                                    for (int axis : transform.basis()) basis.add(SemanticValue.intValue(axis));
                                    nested = SemanticFields.with(nestedState, "local_basis", SemanticValue.list(basis));
                                }
                                next = SemanticFields
                                    .with(next, field.getKey(), SemanticFields.with(field.getValue(), "state", nested));
                            }
                return next;
            }
        };
    }

    /** 本提供者的transform会按这两类形状调用外部能力；新增委托入口须同步保持工作区声明保守。 */
    private static boolean delegatesTransform(SemanticValue state) {
        if (state == null || state.type != SemanticValue.Type.PROPERTIES) return true;
        if (SemanticFields.get(SemanticFields.get(state, "relations"), "main") != null) return true;
        for (String name : state.propertyValues().keySet())
            if (name.startsWith("material_") || name.startsWith("moving_")) return true;
        return false;
    }

    /** 旧正式记录允许省略缺省字段；解释时显式化，保证目标与宿主观察共享比较语义。 */
    private static SemanticValue defaults(String identity, SemanticValue state) {
        state = club.heiqi.qz_architect.content.vanilla.VanillaChestNames.normalize(identity, state);
        VanillaSpatialContracts.Kind kind = VanillaSpatialContracts.kind(identity);
        if (kind == null || state == null || state.type != SemanticValue.Type.PROPERTIES) return state;
        boolean isotropic = kind == VanillaSpatialContracts.Kind.ISOTROPIC;
        boolean upright = kind == VanillaSpatialContracts.Kind.UPRIGHT || kind == VanillaSpatialContracts.Kind.CONNECTED
            || kind == VanillaSpatialContracts.Kind.FIXED;
        if ((isotropic || upright) && SemanticFields.get(state, "variant") == null)
            state = SemanticFields.with(state, "variant", SemanticValue.intValue(0));
        if ((upright || (identity.equals("minecraft:dirt") && SemanticFields.integer(state, "variant", 0) == 2))
            && SemanticFields.get(state, "up") == null)
            state = SemanticFields.with(state, "up", SemanticValue.text("up"));
        if (identity.equals("minecraft:beacon"))
            state = club.heiqi.qz_architect.content.vanilla.VanillaBeaconEffects.defaults(state);
        if (club.heiqi.qz_architect.content.vanilla.VanillaSignText.sign(identity))
            state = club.heiqi.qz_architect.content.vanilla.VanillaSignText.normalize(state);
        if (SemanticFields.get(state, "block_entity") == null)
            state = SemanticFields.with(state, "block_entity", SemanticValue.bool(VanillaSpatialContracts.blockEntity(identity)));
        return state;
    }

    private static Interpretation resolve(ContentRecord record) throws IOException {
        SemanticValue state = defaults(record.contract, record.value);
        List<Material> materials = new ArrayList<>(), returned = new ArrayList<>();
        boolean dependent = false;
        String problem = "";
        int[] companion;
        {
            companion = VanillaSpatialState.companionOffset(record.contract, state);
            VanillaMaterialSemantics.Requirements requirements = VanillaMaterialSemantics
                .resolve(record.contract, state);
            materials.addAll(requirements.materials);
            returned.addAll(requirements.returned);
            dependent = requirements.dependent;
            problem = requirements.problem;
        }
        String gap = SemanticFields.text(state, "semantic_gap");
        boolean complete = gap == null;
        if (gap != null) problem = gap;
        SemanticValue relations = SemanticFields.get(state, "relations");
        if (relations == null) relations = SemanticValue.properties();
        boolean tile = SemanticFields.get(state, "block_entity") != null ? SemanticFields.flag(state, "block_entity")
            : VanillaSpatialContracts.blockEntity(record.contract);
        return new Interpretation(
            record.contract,
            state,
            tile,
            materials,
            returned,
            SemanticFields.text(state, "role"),
            companion,
            dependent,
            problem,
            state,
            new int[] { 1, 2, 3 },
            ContentSemantics.components(record),
            relations,
            complete);
    }
}
