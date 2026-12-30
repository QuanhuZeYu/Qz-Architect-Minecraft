package club.heiqi.qz_architect.client;

import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;

import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

import club.heiqi.qz_architect.QzArchitect;

/** 自有分区绘制作用域；材质和缺失标记共用程序，每个非空分区只有一次 draw。 */
final class PreviewVertexBatch {

    static final float SCAN_BAND = 1.5f;
    private static final ResourceLocation SHADERS = new ResourceLocation(QzArchitect.MOD_ID, "shaders/placement_ghost");
    private int program, opacity, scanPlane, scanBand;

    void run(Runnable draw) {
        ensureProgram();
        int binding = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int elements = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        int texture = GL11.glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            int units = GL11.glGetInteger(GL13.GL_MAX_TEXTURE_UNITS);
            for (int unit = 0; unit < units; unit++) {
                GL13.glClientActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            }
            GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
            GL11.glDisableClientState(GL11.GL_INDEX_ARRAY);
            GL11.glDisableClientState(GL11.GL_EDGE_FLAG_ARRAY);
            GL20.glUseProgram(program);
            GL20.glUniform1f(scanBand, SCAN_BAND);
            draw.run();
        } finally {
            try {
                GL11.glPopClientAttrib();
            } finally {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, binding);
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elements);
                GL13.glClientActiveTexture(texture);
            }
        }
    }

    void close() {
        if (program != 0) {
            GL20.glDeleteProgram(program);
            program = 0;
        }
    }

    /** 封面使用原始材质透明度，扫描平面退化为高亮带外的常量距离。 */
    void portrait() {
        GL20.glUniform1f(opacity, 1);
        GL20.glUniform4f(scanPlane, 0, 0, 0, SCAN_BAND);
    }

    boolean draw(PreviewSection section) {
        GL20.glUniform1f(opacity, section.opacity);
        int axis = section.scanAxis(), local = Math.abs(axis) - 1;
        float sign = axis < 0 ? -1 : 1;
        GL20.glUniform4f(
            scanPlane,
            local == 0 ? sign : 0,
            local == 1 ? sign : 0,
            local == 2 ? sign : 0,
            section.scanOffset());
        return section.draw();
    }

    private void ensureProgram() {
        if (program != 0) return;
        try {
            install(ShaderProgram.load(Minecraft.getMinecraft().getResourceManager(), SHADERS));
        } catch (RuntimeException error) {
            LogManager.getLogger(PreviewVertexBatch.class).warn("投影着色器不可用，改用内置资源", error);
            install(ShaderProgram.bundled(SHADERS));
        }
    }

    private void install(int candidate) {
        try {
            opacity = ShaderProgram.requiredUniform(candidate, "opacity");
            scanPlane = ShaderProgram.requiredUniform(candidate, "scanPlane");
            scanBand = ShaderProgram.requiredUniform(candidate, "scanBand");
            program = candidate;
        } finally {
            if (program != candidate) {
                GL20.glDeleteProgram(candidate);
            }
        }
    }
}
