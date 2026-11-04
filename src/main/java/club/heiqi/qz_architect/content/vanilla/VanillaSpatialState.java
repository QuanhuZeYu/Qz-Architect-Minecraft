package club.heiqi.qz_architect.content.vanilla;

import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialState;

/** 原版成员关系保留在内容边界；中性空间变换委托核心。 */
public final class VanillaSpatialState {
    private VanillaSpatialState() {}
    public static String direction(String value, SpatialTransform transform) { return SpatialState.direction(value, transform); }
    public static String axis(String value, SpatialTransform transform) { return SpatialState.axis(value, transform); }
    public static String faces(String value, SpatialTransform transform) { return SpatialState.faces(value, transform); }
    public static String faces(String... names) { return SpatialState.faces(names); }
    public static SemanticValue transform(SemanticValue value, SpatialTransform transform) { return SpatialState.transform(value, transform); }
    /** 成员位置只依赖来源语义；调用域读取真实捕获的邻格，不补造选区外成员。 */
    public static int[] companionOffset(String identity, SemanticValue state) {
        if (state == null) return null;
        VanillaSpatialContracts.Kind kind = VanillaSpatialContracts.kind(identity);
        if (kind == VanillaSpatialContracts.Kind.BED) {
            VanillaBlockState.Facing facing = VanillaBlockState.Facing.read(VanillaBlockState.text(state, "facing"));
            if (facing == null) return null;
            int sign = "head".equals(VanillaBlockState.text(state, "role")) ? -1 : 1;
            return new int[] { sign * facing.x, 0, sign * facing.z };
        }
        if (kind == VanillaSpatialContracts.Kind.DOOR || kind == VanillaSpatialContracts.Kind.PLANT)
            return new int[] { 0, "upper".equals(VanillaBlockState.text(state, "role")) ? -1 : 1, 0 };
        return null;
    }

    /** 身份和宿主可编码性由适配器确认，此处统一裁决半部与朝向关系。 */
    public static boolean matchesCompanion(String identity, SemanticValue state, SemanticValue other) {
        if (other == null) return false;
        String role = VanillaBlockState.text(state, "role"), adjacent = VanillaBlockState.text(other, "role");
        if (VanillaSpatialContracts.kind(identity) == VanillaSpatialContracts.Kind.BED)
            return (("head".equals(role) && "foot".equals(adjacent))
                || ("foot".equals(role) && "head".equals(adjacent)))
                && java.util.Objects
                    .equals(VanillaBlockState.text(state, "facing"), VanillaBlockState.text(other, "facing"));
        return ("upper".equals(role) && "lower".equals(adjacent)) || ("lower".equals(role) && "upper".equals(adjacent));
    }

}
