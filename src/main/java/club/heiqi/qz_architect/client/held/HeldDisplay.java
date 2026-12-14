package club.heiqi.qz_architect.client.held;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import net.minecraftforge.client.IItemRenderer.ItemRenderType;

import org.lwjgl.opengl.GL11;

import com.google.gson.Gson;

/** 可由资源包覆盖的持物姿势。未配置的视角交还原版，手臂也由物品显式选择。 */
final class HeldDisplay {

    boolean arm;
    int handLight;
    private Transform firstPerson, thirdPerson, inventory, ground;

    static HeldDisplay read(InputStream stream) {
        HeldDisplay display = new Gson().fromJson(new InputStreamReader(stream, StandardCharsets.UTF_8), HeldDisplay.class);
        if (display == null || display.handLight < 0 || display.handLight > 15)
            throw new IllegalArgumentException("无效的持物光照等级");
        for (ItemRenderType type : ItemRenderType.values()) {
            Transform view = display.view(type);
            if (view != null) view.validate();
        }
        return display;
    }

    Transform view(ItemRenderType type) {
        switch (type) {
            case INVENTORY:
                return inventory;
            case EQUIPPED_FIRST_PERSON:
                return firstPerson;
            case EQUIPPED:
                return thirdPerson;
            case ENTITY:
                return ground;
            default:
                return null;
        }
    }

    /** 角度使用度，pivot 为模型内的握点，translation 为握点的目标位置。 */
    static final class Transform {

        private float[] translation = new float[3];
        private float[] rotation = new float[3];
        private float[] pivot = new float[3];
        private float scale = 1;

        private void validate() {
            if (!valid(translation) || !valid(rotation) || !valid(pivot) || !Float.isFinite(scale) || scale <= 0)
                throw new IllegalArgumentException("无效的持物变换");
        }

        private static boolean valid(float[] vector) {
            if (vector == null || vector.length != 3) return false;
            for (float v : vector) {
                if (!Float.isFinite(v)) return false;
            }
            return true;
        }

        void apply(ItemRenderType type) {
            if (type == ItemRenderType.INVENTORY) {
                GL11.glTranslatef(8, 8, 3);
                GL11.glScalef(16, -16, 16);
            } else if (type == ItemRenderType.EQUIPPED) {
                // 原版第三人称持方块同时翻转 X、Y，不能用第一人称的反向偏航。
                GL11.glTranslatef(0.5f, 0.5f, 0.5f);
                GL11.glRotatef(225, 0, 1, 0);
            }
            GL11.glTranslatef(translation[0], translation[1], translation[2]);
            GL11.glScalef(scale, scale, scale);
            GL11.glRotatef(rotation[0], 1, 0, 0);
            GL11.glRotatef(rotation[1], 0, 1, 0);
            GL11.glRotatef(rotation[2], 0, 0, 1);
            GL11.glTranslatef(-pivot[0], -pivot[1], -pivot[2]);
        }
    }
}
