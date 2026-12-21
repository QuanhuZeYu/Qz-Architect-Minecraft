package club.heiqi.qz_architect.client.held;

import java.nio.FloatBuffer;

import net.minecraft.client.renderer.texture.TextureUtil;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

/** 每件物品只有一套静态缓冲区；玻璃在最后一批绘制，不覆盖内部晶体和楼层的深度。 */
final class HeldDrawable {

    private static final int STRIDE = HeldMesh.STRIDE * Float.BYTES;
    final HeldRig rig;
    final FloatBuffer materials;
    private final int opaque, translucent, lastVertex;
    private final HeldWorldMesh world;
    private int atlas, vertices, indices;

    HeldDrawable(HeldRig rig, HeldMesh mesh) {
        this.rig = rig;
        materials = mesh.materials;
        world = new HeldWorldMesh(mesh);
        opaque = mesh.opaque;
        translucent = mesh.indices.remaining() - opaque;
        lastVertex = mesh.vertices.limit() / HeldMesh.STRIDE - 1;
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int array = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int elements = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        try {
            atlas = TextureUtil.glGenTextures();
            TextureUtil.uploadTextureImageAllocate(atlas, mesh.atlas, false, true);
            if (GLContext.getCapabilities().OpenGL30) {
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 3);
                GL11.glTexParameterf(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LOD, 3);
                GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            }
            vertices = GL15.glGenBuffers();
            indices = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertices);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, mesh.vertices, GL15.GL_STATIC_DRAW);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indices);
            GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, mesh.indices, GL15.GL_STATIC_DRAW);
        } catch (RuntimeException error) {
            close();
            throw error;
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, array);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elements);
        }
    }

    void drawWorld(FloatBuffer pose) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlas);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDepthMask(true);
        world.draw(pose, 0, opaque);
        if (translucent == 0) return;
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);
        world.draw(pose, opaque, translucent);
    }

    void draw() {
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlas);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertices);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indices);
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_NORMAL_ARRAY);
        GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
        GL11.glVertexPointer(3, GL11.GL_FLOAT, STRIDE, 0L);
        GL11.glNormalPointer(GL11.GL_FLOAT, STRIDE, 3L * Float.BYTES);
        GL11.glColorPointer(3, GL11.GL_FLOAT, STRIDE, 6L * Float.BYTES);
        GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glTexCoordPointer(4, GL11.GL_FLOAT, STRIDE, 9L * Float.BYTES);
        GL13.glClientActiveTexture(GL13.GL_TEXTURE1);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glTexCoordPointer(4, GL11.GL_FLOAT, STRIDE, 13L * Float.BYTES);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glCullFace(GL11.GL_BACK);
        GL11.glFrontFace(GL11.GL_CCW);
        GL11.glDepthMask(true);
        // 早期 Angelica 会将 glDrawElements 的缓冲区偏移重载重定向到仅支持 IntBuffer 的入口。
        GL12.glDrawRangeElements(GL11.GL_TRIANGLES, 0, lastVertex, opaque, GL11.GL_UNSIGNED_INT, 0L);
        if (translucent == 0) return;
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);
        GL12.glDrawRangeElements(
            GL11.GL_TRIANGLES, 0, lastVertex, translucent, GL11.GL_UNSIGNED_INT, (long) opaque * Integer.BYTES);
    }

    void close() {
        if (atlas != 0) TextureUtil.deleteTexture(atlas);
        if (vertices != 0) GL15.glDeleteBuffers(vertices);
        if (indices != 0) GL15.glDeleteBuffers(indices);
    }
}
