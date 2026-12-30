package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

import com.google.common.io.ByteStreams;

/**
 * 构建独立着色器程序，不更改当前绑定。返回的程序由调用方负责释放。
 * Angelica 为 GLSL 1.20 补入主颜色和雾坐标。两端都使用它们，D3D12 才能对齐后续属性。
 * 雾坐标在手持物中传材质不透明度，在投影中传扫描距离。LWJGL 2 按单字节编码源码，说明留在这里。
 */
public final class ShaderProgram {

    private ShaderProgram() {}

    private interface Source {
        InputStream open(ResourceLocation location) throws IOException;
    }

    public static int load(IResourceManager resources, ResourceLocation base) {
        return load(base, location -> resources.getResource(location).getInputStream());
    }

    static int bundled(ResourceLocation base) {
        return load(base, location -> ShaderProgram.class.getResourceAsStream(
            "/assets/" + location.getResourceDomain() + "/" + location.getResourcePath()));
    }

    private static int load(ResourceLocation base, Source source) {
        try {
            return link(read(source, base, "vert"), read(source, base, "frag"));
        } catch (IOException error) {
            throw new IllegalStateException("无法读取着色器 " + base, error);
        }
    }

    private static String read(Source source, ResourceLocation base, String suffix) throws IOException {
        ResourceLocation location = new ResourceLocation(base.getResourceDomain(), base.getResourcePath() + "." + suffix);
        try (InputStream input = source.open(location)) {
            if (input == null) {
                throw new IOException("缺少着色器 " + location);
            }
            return new String(ByteStreams.toByteArray(input), StandardCharsets.UTF_8);
        }
    }

    public static int requiredUniform(int program, String name) {
        int location = GL20.glGetUniformLocation(program, name);
        if (location < 0) {
            throw new IllegalStateException("着色器缺少参数 " + name);
        }
        return location;
    }

    public static int link(String vertexSource, String fragmentSource) {
        int vertex = 0, fragment = 0, candidate = 0;
        try {
            // 宿主转译源码时也可能直接抛异常。先记录句柄，再统一交给 finally 释放。
            vertex = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
            compile(vertex, vertexSource);
            fragment = GL20.glCreateShader(GL20.GL_FRAGMENT_SHADER);
            compile(fragment, fragmentSource);
            candidate = GL20.glCreateProgram();
            if (candidate == 0) {
                throw new IllegalStateException("无法创建着色器程序");
            }
            GL20.glAttachShader(candidate, vertex);
            GL20.glAttachShader(candidate, fragment);
            GL20.glLinkProgram(candidate);
            if (GL20.glGetProgrami(candidate, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                throw new IllegalStateException("着色器程序链接失败：" + GL20.glGetProgramInfoLog(candidate, 8192));
            }
            int program = candidate;
            candidate = 0;
            return program;
        } finally {
            if (vertex != 0) GL20.glDeleteShader(vertex);
            if (fragment != 0) GL20.glDeleteShader(fragment);
            if (candidate != 0) GL20.glDeleteProgram(candidate);
        }
    }

    private static void compile(int shader, String source) {
        if (shader == 0) {
            throw new IllegalStateException("无法创建着色器");
        }
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("着色器编译失败：" + GL20.glGetShaderInfoLog(shader, 8192));
        }
    }
}
