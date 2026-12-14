package club.heiqi.qz_architect.client;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

/** 构建独立着色器程序，不更改当前绑定。返回的程序由调用方负责释放。 */
public final class ShaderProgram {

    private ShaderProgram() {}

    public static int link(String vertexSource, String fragmentSource) {
        int vertex = 0, fragment = 0, candidate = 0;
        try {
            vertex = shader(GL20.GL_VERTEX_SHADER, vertexSource);
            fragment = shader(GL20.GL_FRAGMENT_SHADER, fragmentSource);
            candidate = GL20.glCreateProgram();
            GL20.glAttachShader(candidate, vertex);
            GL20.glAttachShader(candidate, fragment);
            GL20.glLinkProgram(candidate);
            if (GL20.glGetProgrami(candidate, GL20.GL_LINK_STATUS) == GL11.GL_FALSE)
                throw new IllegalStateException("着色器程序链接失败：" + GL20.glGetProgramInfoLog(candidate, 8192));
            int program = candidate;
            candidate = 0;
            return program;
        } finally {
            if (vertex != 0) GL20.glDeleteShader(vertex);
            if (fragment != 0) GL20.glDeleteShader(fragment);
            if (candidate != 0) GL20.glDeleteProgram(candidate);
        }
    }

    private static int shader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String error = GL20.glGetShaderInfoLog(shader, 8192);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("着色器编译失败：" + error);
        }
        return shader;
    }
}
