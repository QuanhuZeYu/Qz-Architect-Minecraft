package club.heiqi.qz_architect.content.vanilla;

import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 仅处理原版单格可编码的姿态分量；成员、附着支撑与宿主安装条件仍由原边界裁决。 */
public final class VanillaPlacementOrientation {

    private VanillaPlacementOrientation() {}

    public static SemanticValue fit(String identity, SemanticValue source, SpatialTransform transform, SemanticValue exact) {
        Kind kind = VanillaSpatialContracts.kind(identity);
        if (kind == null || source == null || source.type != SemanticValue.Type.PROPERTIES) return null;
        String up = VanillaSpatialState.direction("up", transform);
        if ("up".equals(up) && kind != Kind.FIXED) return null;
        if (kind == Kind.ISOTROPIC && !"minecraft:dirt".equals(identity)) return null;
        if (!singleBlock(kind, source)) return null;

        // 半部在上下反转时已经由精确路径翻转，仅侧倾才可能缺失。
        if (kind == Kind.STAIRS || kind == Kind.SLAB || kind == Kind.TRAPDOOR) {
            if (exact != null || !horizontal(up)) return null;
            return tiltedHalf(kind, source, transform, up);
        }
        if (exact == null) return null;
        String declaredUp = SemanticFields.text(source, "up");
        if (declaredUp == null && SemanticFields.get(source, "up") != null) return null;
        if (declaredUp != null && !"up".equals(declaredUp)) return null;
        String targetFace = SemanticFields.text(exact, "facing");
        // 旧正式记录可能省略 up；宿主已能直接接受的精确结果不标记为部分适配。
        if (declaredUp == null && (targetFace == null || horizontal(targetFace))) return null;
        int variant = variant(source);
        if (variant < 0 || variant > 15) return null;
        switch (kind) {
            case ISOTROPIC:
                if (variant != 2) return null;
                break;
            case QUARTZ:
                // 柱形石英、原木等无向轴已能精确变换，不能降成普通块。
                if (SemanticFields.get(source, "surface") != null || variant >= 2 && variant <= 4) return null;
                break;
            case UPRIGHT:
                if ("minecraft:end_portal".equals(identity) || "minecraft:tripwire".equals(identity)) return null;
                break;
            case CONNECTED:
                break;
            case FIXED:
                // 蛋糕和酿造台的两条方向是固定外观坐标，不是支撑关系。
                if (!"north".equals(SemanticFields.text(source, "facing"))
                    || !"east".equals(SemanticFields.text(source, "attachment")) || source.equals(exact)) return null;
                return source;
            case FOUR_WAY:
            case ANVIL:
                if ((variant & 3) != 0 || "minecraft:end_portal_frame".equals(identity)
                    || "minecraft:tripwire_hook".equals(identity)) return null;
                if (!horizontal(SemanticFields.text(source, "facing"))) return null;
                if ("minecraft:cocoa".equals(identity) && !horizontal(targetFace)) return null;
                break;
            case HORIZONTAL:
                if (variant != 0 || !horizontal(SemanticFields.text(source, "facing"))) return null;
                if (("minecraft:ladder".equals(identity) || "minecraft:wall_sign".equals(identity))
                    && !horizontal(targetFace)) return null;
                break;
            case HOPPER:
                // 漏斗输出关联目标容器，不能另选出口。
                if ((variant != 0 && variant != 8) || !downOrSide(SemanticFields.text(source, "facing"))
                    || !downOrSide(targetFace) || declaredUp == null) return null;
                break;
            case TORCH:
            case BUTTON:
                return mounted(kind, source, exact);
            case RAIL:
                return rail(identity, source, transform, up, variant);
            default:
                return null;
        }
        if (targetFace != null && !horizontal(targetFace) && kind != Kind.HOPPER)
            return VanillaSpatialState.transform(source, transform.uprightOrientation());
        return SemanticFields.with(exact, "up", SemanticValue.text("up"));
    }

    private static boolean singleBlock(Kind kind, SemanticValue source) {
        for (String name : source.propertyValues().keySet()) {
            switch (name) {
                case "semantic_gap":
                case "source_variant":
                case "local_basis":
                case "role":
                case "relations":
                case "main_facing":
                case "directions":
                case "skull_rotation":
                case "hinge":
                case "heading_half_degrees":
                case "axis":
                case "lever_axis":
                case "tangent":
                case "caps":
                case "stem_faces":
                    return false;
                case "connections":
                case "rise":
                    if (kind != Kind.RAIL) return false;
                    break;
                case "attachment":
                    if (kind != Kind.FIXED && kind != Kind.TORCH && kind != Kind.BUTTON) return false;
                    break;
                case "half":
                    if (kind != Kind.SLAB && kind != Kind.STAIRS && kind != Kind.TRAPDOOR) return false;
                    break;
                case "up":
                    if (kind == Kind.SLAB || kind == Kind.STAIRS || kind == Kind.TRAPDOOR) return false;
                    break;
                case "facing":
                    if (kind != Kind.HORIZONTAL && kind != Kind.FOUR_WAY && kind != Kind.ANVIL && kind != Kind.FIXED
                        && kind != Kind.STAIRS && kind != Kind.TRAPDOOR && kind != Kind.HOPPER) return false;
                    break;
                default:
                    break;
            }
        }
        return true;
    }

    private static SemanticValue tiltedHalf(Kind kind, SemanticValue source, SpatialTransform transform, String up) {
        String half = SemanticFields.text(source, "half");
        if (!"top".equals(half) && !"bottom".equals(half)) return null;
        int variant = variant(source);
        if (kind == Kind.SLAB) return variant >= 0 && variant <= 7 ? source : null;
        String facing = SemanticFields.text(source, "facing");
        if (variant != 0 || !horizontal(facing)) return null;
        String target = VanillaSpatialState.direction(facing, transform);
        if (kind == Kind.TRAPDOOR && (!horizontal(target) || !flag(source, "open"))) return null;
        if (horizontal(target)) return SemanticFields.with(source, "facing", SemanticValue.text(target));

        // 楼梯由两个实心半块组成。高侧转到竖直时，原半部与高侧可交换角色。
        String side = "top".equals(half) ? up : VanillaSpatialState.direction("down", transform);
        SemanticValue turned = SemanticFields.with(source, "facing", SemanticValue.text(side));
        return SemanticFields.with(turned, "half", SemanticValue.text("up".equals(target) ? "top" : "bottom"));
    }

    private static SemanticValue mounted(Kind kind, SemanticValue source, SemanticValue exact) {
        if (variant(source) != 0) return null;
        String from = SemanticFields.text(source, "attachment"), to = SemanticFields.text(exact, "attachment");
        if (kind == Kind.BUTTON) {
            if (!flag(source, "powered") || !horizontal(from) || !horizontal(to)) return null;
        } else if (!downOrSide(from) || !downOrSide(to)) {
            return null;
        }
        return SemanticFields.with(exact, "up", SemanticValue.text("up"));
    }

    private static SemanticValue rail(String identity, SemanticValue source, SpatialTransform transform, String up,
        int variant) {
        String connections = SemanticFields.text(source, "connections");
        boolean normal = "minecraft:rail".equals(identity);
        if (variant != 0 && (normal || variant != 8)) return null;
        boolean straight = "east,west".equals(connections) || "north,south".equals(connections);
        if (!straight && !(normal && ("east,north".equals(connections) || "east,south".equals(connections)
            || "north,west".equals(connections) || "south,west".equals(connections)))) return null;
        SemanticValue upright = VanillaSpatialState.transform(source, transform.uprightOrientation());
        if (upright == null || SemanticFields.get(source, "rise") == null) return upright;
        String rise = SemanticFields.text(source, "rise");
        if (!straight || !horizontal(rise) || !connections.contains(rise)) return null;

        // 坡道高端的相对位移为 rise + up。倒置时交换高低端，侧转成竖轴时由原上方决定坡向。
        String target = VanillaSpatialState.direction(rise, transform);
        if ("down".equals(up)) {
            String opposite = connections.startsWith(rise) ? connections.substring(connections.indexOf(',') + 1)
                : connections.substring(0, connections.indexOf(','));
            target = VanillaSpatialState.direction(opposite, transform);
        } else if (!horizontal(target)) {
            target = "up".equals(target) ? up : VanillaSpatialState.direction("down", transform);
        }
        return SemanticFields.with(upright, "rise", SemanticValue.text(target));
    }

    private static int variant(SemanticValue source) {
        return SemanticFields.get(source, "variant") == null ? 0 : SemanticFields.integer(source, "variant", -1);
    }

    private static boolean horizontal(String face) {
        return VanillaBlockState.Facing.read(face) != null;
    }

    private static boolean downOrSide(String face) {
        return "down".equals(face) || horizontal(face);
    }

    private static boolean flag(SemanticValue source, String name) {
        SemanticValue value = SemanticFields.get(source, name);
        return value != null && value.type == SemanticValue.Type.BOOLEAN;
    }
}
