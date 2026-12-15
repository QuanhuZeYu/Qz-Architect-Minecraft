package club.heiqi.qz_architect.client;

import java.util.Locale;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.client.ClientInstanceWorkspace.Pivot;
import club.heiqi.qz_architect.client.ui.InstanceMovementRules;
import club.heiqi.qz_architect.client.ui.ToolPanels;
import club.heiqi.qz_architect.client.ui.ToolText;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import cpw.mods.fml.client.registry.ClientRegistry;

/** 原生控制菜单拥有键位；仅消费本工具的注册实例，初始不占用整合包的键盘或鼠标。 */
final class InstanceShortcuts {

    private enum Action {
        PIN,
        SNAP_FACE,
        SNAP_OVERLAP,
        ROTATE,
        REVERSE,
        UP,
        DOWN,
        ALL,
        HIDE,
        DIFFERENCES,
        FIND_MATERIAL
    }

    private static final class Shortcut {

        final Action action;
        final KeyBinding binding;
        boolean down;

        Shortcut(Action action) {
            this.action = action;
            binding = new KeyBinding("key.qz_architect." + action.name().toLowerCase(Locale.ROOT), 0,
                "key.categories.qz_architect");
            ClientRegistry.registerKeyBinding(binding);
        }

        boolean press() {
            boolean held = binding.getIsKeyPressed();
            boolean fresh = binding.isPressed() && held && !down;
            while (binding.isPressed()) {
                // 清空同一按压的重复事件；输入框或旧工具的积压不留给下一次操作。
            }
            down = held;
            return fresh;
        }
    }

    private final ClientRuntime client;
    private final Shortcut[] keys = new Shortcut[Action.values().length];
    private ItemStack hidingTool;
    private int hidingSlot;
    private Object saving;

    InstanceShortcuts(ClientRuntime client) {
        this.client = client;
        for (Action action : Action.values()) keys[action.ordinal()] = new Shortcut(action);
    }

    private boolean inWorld(Minecraft mc) {
        return mc.currentScreen == null && mc.theWorld != null && mc.thePlayer != null && mc.playerController != null
            && !mc.thePlayer.isUsingItem() && !client.toolController().moving() && !client.toolController().drawing()
            && client.workspace().current(client.session(), mc.theWorld, mc.thePlayer, mc.thePlayer.dimension);
    }

    void tick() {
        for (Shortcut shortcut : keys) {
            if (shortcut.down && !shortcut.binding.getIsKeyPressed()) shortcut.down = false;
        }
        if (hidingTool == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (!keys[Action.HIDE.ordinal()].binding.getIsKeyPressed() || !inWorld(mc) || !InstanceMovement.holdingTool()
            || client.workspace().hidden() == null || hidingTool != mc.thePlayer.getHeldItem()
            || hidingSlot != mc.thePlayer.inventory.currentItem) release();
    }

    private void release() {
        if (hidingTool != null) client.toolMotion().play(ToolAction.SHOW);
        hidingTool = null;
        client.workspace().hide(false);
    }

    void screenChanged() {
        // 面板内松键不一定派发世界输入事件；按当前注册实例同步边沿，不重放任何动作。
        for (Shortcut shortcut : keys) shortcut.press();
        release();
    }

    void deselected() {
        // 会话失效可以直接丢弃服务端队列，此时不会再收到待保存操作的回执。
        saving = null;
        release();
    }

    void input() {
        tick();
        Action pressed = null;
        for (Shortcut shortcut : keys) {
            if (shortcut.press() && pressed == null) pressed = shortcut.action;
        }
        if (pressed == null || hidingTool != null || saving != null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (!inWorld(mc) || pressed != Action.FIND_MATERIAL && !InstanceMovement.holdingTool()) return;
        ClientInstanceWorkspace workspace = client.workspace();
        if (pressed == Action.PIN) {
            if (mc.thePlayer.isSneaking()) {
                workspace.clearPivot();
                tell("position_no_pivot");
            } else if (client.pinTarget()) {
                client.toolMotion().play(ToolAction.PICK);
                InstanceFacts picked = workspace.facts().get();
                long[] position = workspace.pivot(picked).world(picked.transform);
                tell("position_pivot", position[0], position[1], position[2]);
            } else tell("site_missed");
            return;
        }
        InstanceFacts item = workspace.facts().get();
        if (item == null || item.dimension != mc.thePlayer.dimension || !item.contentAvailable()
            || client.session().instances().find(item.id) != item) {
            tell("assist_select_instance");
            return;
        }
        // 此快捷键需要拿着待查材料，而非实例交互工具；只查看，不触发补料或放置。
        if (pressed == Action.FIND_MATERIAL) {
            ItemStack held = mc.thePlayer.getHeldItem();
            if (held == null) tell("materials_empty_hand");
            else ToolPanels.openHeldMaterial(client, item.id, held);
            return;
        }
        InstanceView view = workspace.view(item.id);
        if (view == null || !view.enabled || view.opacity == 0) {
            tell("world_hidden");
            return;
        }
        switch (pressed) {
            case HIDE:
                hidingTool = mc.thePlayer.getHeldItem();
                hidingSlot = mc.thePlayer.inventory.currentItem;
                workspace.hide(true);
                client.toolMotion().play(ToolAction.HIDE);
                break;
            case DIFFERENCES:
                SiteProjection projection = client.projection();
                if (projection.active(item.id)) {
                    projection.stop();
                    tell("site_projection_stop");
                } else {
                    projection.start(item.id);
                    tell("site_projection_differences");
                }
                break;
            case UP:
            case DOWN:
            case ALL:
                InstanceView next = pressed == Action.ALL ? view.layers(false, view.minY, view.maxY)
                    : view.step(item, pressed == Action.UP);
                if (next != view) workspace.configure(item.id, next);
                if (!next.layered) tell("view_layers_current_all");
                else if (next.minY == next.maxY) tell("view_layers_current_single", next.minY);
                else tell("view_layers_current_range", next.minY, next.maxY);
                break;
            default:
                transform(item, pressed);
        }
    }

    private void transform(InstanceFacts item, Action action) {
        ToolSession session = client.session();
        if (InstanceMovementRules.locked(item, session)) {
            tell("position_locked");
            return;
        }
        ClientInstanceWorkspace workspace = client.workspace();
        try {
            if (action == Action.SNAP_FACE || action == Action.SNAP_OVERLAP) {
                Pivot pivot = workspace.pivot(item);
                if (pivot == null) {
                    tell("world_need_pivot");
                    return;
                }
                InstanceSnap.Mode mode = action == Action.SNAP_FACE ? InstanceSnap.Mode.FACE : InstanceSnap.Mode.OVERLAP;
                client.toolController().beginMove(item, new InstanceSnap(mode, pivot, item));
                return;
            }
            int turns = action == Action.ROTATE ? 1 : -1;
            SpatialTransform rotated = item.transform.rotate(Axis.Y, turns, Frame.WORLD);
            SpatialTransform next = workspace.oriented(item, rotated);
            Object request = new Object();
            saving = request;
            session.transform(item.id, item.revision, next, result -> client.post(() -> {
                if (saving != request) return;
                saving = null;
                if (client.session() != session || !item.id.equals(workspace.selected().get())) return;
                if (result.success() && session.active()) {
                    client.toolMotion().play(
                        action == Action.ROTATE ? ToolAction.TURN : ToolAction.REVERSE);
                }
                ClientRuntime.tell(result.success() ? ToolText.text("transform_saved") : result.error);
            }));
        } catch (IllegalArgumentException | IllegalStateException error) {
            saving = null;
            ClientRuntime.tell(error.getMessage());
        }
    }

    private static void tell(String key, Object... args) {
        ClientRuntime.tell(ToolText.text(key, args));
    }
}
