package club.heiqi.qz_architect.client.item;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.IItemRenderer;
import net.minecraftforge.client.MinecraftForgeClient;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

import com.google.common.io.ByteStreams;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ShaderProgram;
import club.heiqi.qz_architect.platform.forge.ArchitectTools;
import club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind;
import club.heiqi.qz_architect.platform.forge.ToolItem;

/** 物品模型仅安装在客户端。资源重载重新装配，缺失或不兼容的资源仍交给原有图标。 */
public final class ToolItemRenderer implements IItemRenderer, IResourceManagerReloadListener {

    private static final Logger LOG = LogManager.getLogger("QzArchitect");
    private final ToolMotion motion;
    private final EnumMap<Kind, ToolDrawable> models = new EnumMap<>(Kind.class);
    private int program, parts, surfaces, ambient, vertical;

    private ToolItemRenderer(ToolMotion motion) {
        this.motion = motion;
    }

    public static void register(ToolMotion motion) {
        ToolItemRenderer renderer = new ToolItemRenderer(motion);
        ((IReloadableResourceManager) Minecraft.getMinecraft().getResourceManager()).registerReloadListener(renderer);
        MinecraftForgeClient.registerItemRenderer(ArchitectTools.CAPTURE, renderer);
        MinecraftForgeClient.registerItemRenderer(ArchitectTools.LIBRARY, renderer);
        MinecraftForgeClient.registerItemRenderer(ArchitectTools.INTERACT, renderer);
    }

    @Override
    public void onResourceManagerReload(IResourceManager resources) {
        for (ToolDrawable model : models.values()) model.close();
        models.clear();
        if (program != 0) GL20.glDeleteProgram(program);
        program = 0;
        try {
            program = ShaderProgram.link(shader(resources, "vert"), shader(resources, "frag"));
            parts = GL20.glGetUniformLocation(program, "parts[0]");
            surfaces = GL20.glGetUniformLocation(program, "surfaces[0]");
            ambient = GL20.glGetUniformLocation(program, "ambient");
            vertical = GL20.glGetUniformLocation(program, "vertical");
        } catch (IOException | RuntimeException error) {
            LOG.warn("工具着色器不可用，使用物品图标", error);
            return;
        }
        load(resources, Kind.CAPTURE, "selection_tool");
        load(resources, Kind.LIBRARY, "library_tool");
        load(resources, Kind.INTERACT, "interaction_tool");
    }

    private static String shader(IResourceManager resources, String suffix) throws IOException {
        ResourceLocation location = new ResourceLocation(QzArchitect.MOD_ID, "shaders/tool." + suffix);
        try (InputStream input = resources.getResource(location).getInputStream()) {
            return new String(ByteStreams.toByteArray(input), StandardCharsets.UTF_8);
        }
    }

    private void load(IResourceManager resources, Kind kind, String name) {
        ResourceLocation location = new ResourceLocation(QzArchitect.MOD_ID, "models/item/" + name + ".glb");
        try (InputStream input = resources.getResource(location).getInputStream()) {
            ToolGlb glb = ToolGlb.read(input);
            models.put(kind, new ToolDrawable(new ToolRig(glb, kind), new ToolMesh(glb)));
        } catch (IOException | RuntimeException error) {
            LOG.warn("工具模型不可用，使用物品图标：" + location, error);
        }
    }

    @Override
    public boolean handleRenderType(ItemStack stack, ItemRenderType type) {
        return type != ItemRenderType.FIRST_PERSON_MAP && stack.getItem() instanceof ToolItem
            && models.containsKey(((ToolItem) stack.getItem()).kind);
    }

    @Override
    public boolean shouldUseRenderHelper(ItemRenderType type, ItemStack stack, ItemRendererHelper helper) {
        if (type == ItemRenderType.ENTITY)
            return helper == ItemRendererHelper.ENTITY_BOBBING || helper == ItemRendererHelper.ENTITY_ROTATION;
        return helper == ItemRendererHelper.EQUIPPED_BLOCK
            || type == ItemRenderType.EQUIPPED && helper == ItemRendererHelper.BLOCK_3D;
    }

    @Override
    public void renderItem(ItemRenderType type, ItemStack stack, Object... data) {
        Kind kind = ((ToolItem) stack.getItem()).kind;
        Minecraft mc = Minecraft.getMinecraft();
        ToolDrawable model = models.get(kind);
        boolean inventory = type == ItemRenderType.INVENTORY;
        boolean local = type == ItemRenderType.EQUIPPED_FIRST_PERSON
            || type == ItemRenderType.EQUIPPED && data.length > 1 && data[1] == mc.thePlayer;
        int previous = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int array = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int elements = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        int texture = GL11.glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            transform(type, kind);
            GL20.glUseProgram(program);
            GL20.glUniform4(parts, model.rig.sample(local ? motion.current(kind) : null, local, mc.currentScreen == null));
            GL20.glUniform4(surfaces, model.materials);
            GL20.glUniform1f(vertical, inventory ? -1 : 1);
            float brightness = inventory || mc.thePlayer == null ? 1 : mc.thePlayer.getBrightness(1);
            GL20.glUniform1f(ambient, inventory ? 1 : 0.32f + brightness * 0.68f);
            model.draw();
        } finally {
            GL11.glPopMatrix();
            GL11.glPopClientAttrib();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, array);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elements);
            GL13.glClientActiveTexture(texture);
            GL20.glUseProgram(previous);
            GL11.glPopAttrib();
        }
    }

    private static void transform(ItemRenderType type, Kind kind) {
        boolean terminal = kind == Kind.LIBRARY;
        switch (type) {
            case INVENTORY:
                GL11.glTranslatef(8, 8, 3);
                GL11.glScalef(13.6f, -13.6f, 13.6f);
                GL11.glRotatef(terminal ? 22 : 12, 1, 0, 0);
                GL11.glRotatef(terminal ? -29 : 20, 0, 1, 0);
                break;
            case EQUIPPED_FIRST_PERSON:
                // 原版已加入手臂摆动、45° 偏航和 0.4 倍缩放。这里仅校正握点，不替换挥手动画。
                GL11.glTranslatef(0.5f, 0.5f, 0.5f);
                GL11.glRotatef(-45, 0, 1, 0);
                GL11.glTranslatef(terminal ? -0.04f : -0.07f, terminal ? 0.86f : 0.62f, -0.31f);
                GL11.glRotatef(terminal ? 9 : 4, 1, 0, 0);
                GL11.glRotatef(terminal ? 4 : 6, 0, 1, 0);
                GL11.glRotatef(terminal ? 3 : 13, 0, 0, 1);
                break;
            case EQUIPPED:
                GL11.glTranslatef(0.5f, 0.5f, 0.5f);
                GL11.glRotatef(-45, 0, 1, 0);
                GL11.glRotatef(terminal ? 10 : 48, 1, 0, 0);
                GL11.glScalef(1.54f, 1.54f, 1.54f);
                GL11.glTranslatef(0, terminal ? 0.16f : 0.22f, 0);
                break;
            case ENTITY:
                GL11.glScalef(0.86f, 0.86f, 0.86f);
                GL11.glTranslatef(0, 0.21f, 0);
                break;
            default:
                break;
        }
    }
}
