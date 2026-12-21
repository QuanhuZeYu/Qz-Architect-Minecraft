package club.heiqi.qz_architect.client;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.IntBuffer;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/** 手持物和投影共用的无符号整型索引缓冲区绘制入口。只在首次绘制时核对宿主的静态方法。 */
public final class IndexedMeshDraw {

    private static final boolean RANGE_ONLY = needsRangeDraw();

    private IndexedMeshDraw() {}

    public static void draw(int mode, int lastVertex, int count, long byteOffset) {
        if (RANGE_ONLY) {
            GL12.glDrawRangeElements(mode, 0, lastVertex, count, GL11.GL_UNSIGNED_INT, byteOffset);
        } else {
            // 正常入口让宿主同步光影程序，并在需要时把四边形转换为三角形。
            GL11.glDrawElements(mode, count, GL11.GL_UNSIGNED_INT, byteOffset);
        }
    }

    private static boolean needsRangeDraw() {
        try {
            // 早期 Angelica 按方法名重定向所有重载，其中一代只实现了 IntBuffer 入口。
            Class<?> state = Class.forName(
                "com.gtnewhorizons.angelica.glsm.GLStateManager", false, IndexedMeshDraw.class.getClassLoader());
            return hasDraw(state, int.class, IntBuffer.class) && !hasDraw(state, int.class, int.class, int.class, long.class);
        } catch (ClassNotFoundException | IllegalAccessException | LinkageError unavailable) {
            return false;
        }
    }

    private static boolean hasDraw(Class<?> state, Class<?>... parameters) throws IllegalAccessException {
        try {
            MethodHandles.publicLookup().findStatic(state, "glDrawElements", MethodType.methodType(void.class, parameters));
            return true;
        } catch (NoSuchMethodException absent) {
            return false;
        }
    }
}
