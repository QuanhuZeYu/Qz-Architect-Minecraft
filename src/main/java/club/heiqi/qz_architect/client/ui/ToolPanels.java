package club.heiqi.qz_architect.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.MovingObjectPosition;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;

/** 工具入口路由页面，各页持有自身呈现状态与订阅。 */
public final class ToolPanels {

    private ToolPanels() {}

    /** 当前工具页在客户端屏幕tick退出死亡玩家，正常关屏负责退休输入和页面scope。 */
    static boolean leaveDeadScreen(GuiScreen owner) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen != owner || mc.theWorld == null || mc.thePlayer == null
            || mc.thePlayer.isEntityAlive()) return false;
        mc.displayGuiScreen(null);
        return true;
    }

    public static void openSelection(ClientRuntime client, ToolController controller) {
        CapturePage.open(client, controller);
    }

    public static void openModel(ClientRuntime client, MovingObjectPosition hit) {
        ModelPage.open(client, hit);
    }

    public static void openLibrary(ClientRuntime client, long[] target, double[] look) {
        LibraryPage.open(client, target, look, false);
    }

    public static void openInstances(ClientRuntime client, long[] target, double[] look) {
        LibraryPage.open(client, target, look, true);
    }

    public static void openInstance(ClientRuntime client, java.util.UUID instance) {
        InstancePage.open(client, instance, "", null, true);
    }

    public static void openInstance(ClientRuntime client, java.util.UUID instance, String feedback) {
        InstancePage.open(client, instance, feedback, null, false);
    }

    public static void openHeldMaterial(ClientRuntime client, java.util.UUID instance, net.minecraft.item.ItemStack held) {
        InstancePage.open(client, instance, "", held, false);
    }
}
