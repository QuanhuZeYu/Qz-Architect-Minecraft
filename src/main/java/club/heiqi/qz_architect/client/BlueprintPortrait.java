package club.heiqi.qz_architect.client;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureMap;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import club.heiqi.qz_architect.client.appearance.VanillaGhostGeometry;
import club.heiqi.uilib.host.client.font.MinecraftFontServices;
import club.heiqi.uilib.host.client.gl.GlApi;

/** 客户端主线程按来源局部流式回放；跨时间片只保留离屏颜色、深度和当前局部的续点。 */
final class BlueprintPortrait implements AutoCloseable {

    static final int SIZE = 384;
    private static final double FILL = .9;
    private static final int EDGE = SIZE * 2;
    private static final int QUAD_FLOATS = 4 * PreviewSection.STRIDE / Float.BYTES;

    private final PreviewVertexBatch batch;
    private final GlApi gl;
    private final int edge;
    private double cx, cy, cz, half, depth;
    private double yaw = Math.PI / 4, pitch = Math.atan(1 / Math.sqrt(2));
    private final FloatBuffer vertices = BufferUtils.createFloatBuffer(512 * QUAD_FLOATS);
    private int frame, colorBuffer, depthBuffer;
    private List<PreviewBackend.Face> pending;
    private int cursor;
    private boolean drawingContext;

    BlueprintPortrait(long sx, long sy, long sz, PreviewVertexBatch batch) {
        this(sx, sy, sz, batch, EDGE);
    }

    BlueprintPortrait(PreviewVertexBatch batch) {
        this(1, 1, 1, batch, SIZE);
    }

    private BlueprintPortrait(long sx, long sy, long sz, PreviewVertexBatch batch, int edge) {
        this.edge = edge;
        if (sx <= 0 || sy <= 0 || sz <= 0) throw new IllegalArgumentException("蓝图取景尺寸必须为正");
        if (!GLContext.getCapabilities().OpenGL30 && !GLContext.getCapabilities().GL_ARB_framebuffer_object)
            throw new IllegalStateException("当前图形环境不支持蓝图离屏绘制");
        this.batch = batch;
        gl = MinecraftFontServices.shared().gl();
        cx = sx * .5;
        cy = sy * .5;
        cz = sz * .5;
        // 从 (+X,+Y,+Z) 看向中心。投影横轴为 (1,0,-1)/√2，纵轴为 (-1,2,-1)/√6。
        half = Math.max((cx + cz) / Math.sqrt(2), (cx + 2 * cy + cz) / Math.sqrt(6)) / FILL;
        depth = 2 * (cx + cy + cz) / Math.sqrt(3);
        try (Scope ignored = new Scope()) {
            frame = GL30.glGenFramebuffers();
            if (frame == 0) throw new IllegalStateException("无法分配蓝图帧缓冲");
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, frame);
            attachBuffers();
            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("蓝图帧缓冲不完整：" + status);
            GL11.glClearColor(0, 0, 0, 0);
            GL11.glClearDepth(1);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void attachBuffers() {
        // 仅创建附件时改变绑定。SDL GPU 的原始查询可能恒为零，由宿主提供实际绑定。
        int previous = gl.glGetInteger(GL30.GL_RENDERBUFFER_BINDING);
        try {
            colorBuffer = gl.glGenRenderbuffers();
            depthBuffer = gl.glGenRenderbuffers();
            attach(colorBuffer, GL11.GL_RGBA8, GL30.GL_COLOR_ATTACHMENT0);
            attach(depthBuffer, GL14.GL_DEPTH_COMPONENT24, GL30.GL_DEPTH_ATTACHMENT);
        } finally {
            gl.glBindRenderbuffer(GL30.GL_RENDERBUFFER, previous);
        }
    }

    private void attach(int buffer, int format, int attachment) {
        if (buffer == 0) throw new IllegalStateException("无法分配蓝图渲染缓冲");
        gl.glBindRenderbuffer(GL30.GL_RENDERBUFFER, buffer);
        gl.glRenderbufferStorage(GL30.GL_RENDERBUFFER, format, edge, edge);
        gl.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, attachment, GL30.GL_RENDERBUFFER, buffer);
    }

    /** 不裁切透明边距，保证选区里的空气和八角叠层沿用相同坐标系。 */
    void frame(CaptureCamera camera, ToolController.Selection selection) {
        pending = null;
        cursor = 0;
        drawingContext = true;
        yaw = camera.yaw;
        pitch = camera.pitch;
        half = camera.span * .5;
        cx = camera.origin(selection, 0);
        cy = camera.origin(selection, 1);
        cz = camera.origin(selection, 2);
        depth = Math.abs(cx) + Math.abs(cy) + Math.abs(cz) + 3
            + CaptureCamera.size(selection, 0)
            + CaptureCamera.size(selection, 1) + CaptureCamera.size(selection, 2);
        try (Scope ignored = new Scope()) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, frame);
            GL11.glClearColor(0, 0, 0, 0);
            GL11.glClearDepth(1);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        }
    }

    void readFrame(ByteBuffer source, byte[] target) {
        read(source);
        for (int y = 0; y < edge; y++) {
            int row = (edge - 1 - y) * edge * 4;
            source.position(y * edge * 4);
            source.get(target, row, edge * 4);
            for (int i = row; i < row + edge * 4; i += 4) {
                int alpha = target[i + 3] & 255;
                if (alpha == 0 || alpha == 255) continue;
                for (int c = i; c < i + 3; c++) {
                    target[c] = (byte) Math.min(255, (target[c] & 255) * 255 / alpha);
                }
            }
        }
        source.rewind();
    }

    boolean draw(CaptureWorldMesh mesh, long deadline) {
        if (drawingContext) {
            if (!draw(mesh.context(), deadline)) return false;
            drawingContext = false;
            if (System.nanoTime() >= deadline) return false;
        }
        return draw(mesh.faces(), deadline);
    }

    boolean draw(List<PreviewBackend.Face> faces, long deadline) {
        requireOpen();
        if (pending != null && pending != faces) throw new IllegalStateException("上一局部尚未绘完");
        if (faces.isEmpty()) return true;
        pending = faces;
        try (Scope ignored = new Scope()) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, frame);
            GL11.glViewport(0, 0, edge, edge);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glDisable(GL11.GL_COLOR_LOGIC_OP);
            GL11.glDisable(GL11.GL_DITHER);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(GL11.GL_BACK);
            GL11.glFrontFace(GL11.GL_CCW);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthRange(0, 1);
            // 保留同一面上按模型顺序提交的覆盖层；全透明像素不能写深度。
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            // 参照只保留最近一层，不让背面反复叠色；主体照常合成。
            GL14.glBlendFuncSeparate(
                GL11.GL_SRC_ALPHA,
                drawingContext ? GL11.GL_ZERO : GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE,
                drawingContext ? GL11.GL_ZERO : GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            Minecraft.getMinecraft()
                .getTextureManager()
                .bindTexture(TextureMap.locationBlocksTexture);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            GL11.glLoadIdentity();
            GL11.glOrtho(-half, half, -half, half, -depth, depth);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();
            try {
                GL11.glLoadIdentity();
                GL11.glRotated(Math.toDegrees(pitch), 1, 0, 0);
                GL11.glRotated(-Math.toDegrees(yaw), 0, 1, 0);
                batch.run(() -> emit(new PreviewBackend.TimeSlice(deadline)));
                if (drawingContext && cursor == faces.size()) {
                    // 参照即使在镜头前也不能挡住选区内的方块。
                    GL11.glClearDepth(1);
                    GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
                }
            } finally {
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
            }
        }
        if (cursor < faces.size()) return false;
        pending = null;
        cursor = 0;
        return true;
    }

    private void emit(PreviewBackend.TimeSlice time) {
        batch.portrait();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        vertices.clear();
        GL11.glTexCoordPointer(3, PreviewSection.STRIDE, vertices);
        vertices.position(3);
        GL11.glColorPointer(4, PreviewSection.STRIDE, vertices);
        vertices.position(7);
        GL11.glVertexPointer(3, PreviewSection.STRIDE, vertices);
        vertices.clear();
        while (cursor < pending.size() && time.take()) {
            PreviewBackend.Face face = pending.get(cursor++);
            double[] p = face.vertices;
            // 原版与扩展模型已有逐顶点面明暗，自发光层也沿用原色；仅占位面需要补光。
            float shade = face.placeholder ? placeholderShade(p) : 1;
            for (int i = 0; i < 4; i++) {
                if (face.placeholder) {
                    vertices.put(0).put(0).put(1);
                    vertices.put(shade).put(.15f * shade).put(.7f * shade).put(1);
                } else {
                    vertices.put(face.uv, i * 2, 2).put(0);
                    vertices.put(face.colors, i * 4, 4);
                }
                vertices.put((float) (p[i * 3] - cx));
                vertices.put((float) (p[i * 3 + 1] - cy));
                vertices.put((float) (p[i * 3 + 2] - cz));
            }
            if (!vertices.hasRemaining()) flush();
        }
        if (vertices.position() != 0) flush();
    }

    private static float placeholderShade(double[] p) {
        if (p[0] == p[6]) return VanillaGhostGeometry.shade(5);
        if (p[2] == p[8]) return VanillaGhostGeometry.shade(3);
        return VanillaGhostGeometry.shade(1);
    }

    private void flush() {
        GL11.glDrawArrays(GL11.GL_QUADS, 0, vertices.position() * Float.BYTES / PreviewSection.STRIDE);
        vertices.clear();
    }

    /** 只有读回需要图形上下文，降采样与色彩换算归后台工作者。 */
    ByteBuffer capture() {
        ByteBuffer pixels = BufferUtils.createByteBuffer(edge * edge * 4);
        read(pixels);
        return pixels;
    }

    private void read(ByteBuffer pixels) {
        requireOpen();
        if (pending != null) throw new IllegalStateException("最后一个局部尚未绘完");
        try (Scope ignored = new Scope()) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, frame);
            int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
            try {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
                GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
                GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
                GL11.glReadPixels(0, 0, edge, edge, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            } finally {
                GL11.glPopClientAttrib();
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
            }
        }
    }

    static final byte[] EMPTY = new byte[0];

    /** 按可见像素居中，去掉选区外围的大块空气，不丢失内部空隙。只扫描固定尺寸的离屏结果。 */
    static byte[] resolve(ByteBuffer pixels) {
        int left = EDGE, bottom = EDGE, right = -1, top = -1;
        for (int y = 0; y < EDGE; y++) {
            int row = y * EDGE * 4;
            for (int x = 0; x < EDGE; x++) {
                if (pixels.get(row + x * 4 + 3) == 0) continue;
                left = Math.min(left, x);
                right = Math.max(right, x);
                bottom = Math.min(bottom, y);
                top = y;
            }
        }
        if (right < 0) return EMPTY;
        int extent = Math.max(right - left, top - bottom) + 1;
        int frame = Math.min(EDGE, (int) Math.ceil(extent / FILL));
        return resample(pixels, samples(left, right, frame), samples(bottom, top, frame));
    }

    private static int[] samples(int first, int last, int frame) {
        int start = Math.max(0, Math.min(EDGE - frame, (first + last + 1 - frame) / 2));
        int[] result = new int[EDGE];
        for (int i = 0; i < EDGE; i++) result[i] = start + (2 * i + 1) * frame / (2 * EDGE);
        return result;
    }

    /** 在预乘空间合并 2×2 样本，再转换成左上原点的 straight RGBA。 */
    private static byte[] resample(ByteBuffer pixels, int[] columns, int[] rows) {
        byte[] result = new byte[SIZE * SIZE * 4];
        int at = 0;
        for (int y = EDGE - 2; y >= 0; y -= 2) {
            int row = rows[y] * EDGE * 4;
            int dy = (rows[y + 1] - rows[y]) * EDGE * 4;
            for (int x = 0; x < EDGE; x += 2) {
                int index = row + columns[x] * 4;
                int dx = (columns[x + 1] - columns[x]) * 4;
                int alpha = sum(pixels, index + 3, dx, dy);
                if (alpha >= 2) {
                    for (int c = 0; c < 3; c++) {
                        int straight = (sum(pixels, index + c, dx, dy) * 255 + alpha / 2) / alpha;
                        result[at + c] = (byte) Math.min(255, straight);
                    }
                    result[at + 3] = (byte) ((alpha + 2) / 4);
                }
                at += 4;
            }
        }
        return result;
    }

    private static int sum(ByteBuffer pixels, int i, int dx, int dy) {
        return (pixels.get(i) & 255) + (pixels.get(i + dx) & 255)
            + (pixels.get(i + dy) & 255) + (pixels.get(i + dx + dy) & 255);
    }

    private void requireOpen() {
        if (frame == 0) throw new IllegalStateException("蓝图离屏绘制已关闭");
    }

    @Override
    public void close() {
        pending = null;
        if (frame != 0) GL30.glDeleteFramebuffers(frame);
        if (colorBuffer != 0) {
            gl.glDeleteRenderbuffers(colorBuffer);
        }
        if (depthBuffer != 0) {
            gl.glDeleteRenderbuffers(depthBuffer);
        }
        frame = colorBuffer = depthBuffer = 0;
    }

    /** 帧缓冲不在属性栈内。先恢复读写目标，再让属性栈恢复各自的读写通道。 */
    private static final class Scope implements AutoCloseable {

        private final int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        private final int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        private final int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        private final int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        private final int matrix = GL11.glGetInteger(GL11.GL_MATRIX_MODE);

        Scope() {
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glDepthMask(true);
        }

        @Override
        public void close() {
            try {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
                GL20.glUseProgram(program);
                GL13.glActiveTexture(unit);
                GL11.glMatrixMode(matrix);
            } finally {
                GL11.glPopAttrib();
            }
        }
    }
}
