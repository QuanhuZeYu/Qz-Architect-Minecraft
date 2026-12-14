package club.heiqi.qz_architect.client.item;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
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
            if (program != 0) GL20.glDeleteProgram(program);
            program = 0;
            LOG.warn("工具着色器不可用，改用游戏原生材质通道", error);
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
        boolean first = type == ItemRenderType.EQUIPPED_FIRST_PERSON;
        EntityPlayer holder = first ? mc.thePlayer : null;
        if (type == ItemRenderType.EQUIPPED && data.length > 1 && data[1] instanceof EntityPlayer) {
            holder = (EntityPlayer) data[1];
        }
        FloatBuffer pose = model.rig.sample(holder == null ? null : motion.current(holder, kind));
        // 光影包可能正写多张缓冲或绘制阴影；不能替换它的程序，也不能把光照坐标当成切线。
        boolean host = program == 0 || !inventory && ToolWorldMesh.shaderPackActive();
        int previous = host ? 0 : GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int array = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int elements = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        int texture = GL11.glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            if (first) {
                // 在挥动后的共同坐标系里分别定位手臂和物品，握柄的倾角不应跟着扭转袖口。
                GL11.glTranslatef(0.5f, 0.5f, 0.5f);
                GL11.glRotatef(-45, 0, 1, 0);
                if (holder != null && !holder.isInvisible()) renderArm(mc, host);
            }
            transform(type, kind);
            if (host) {
                model.drawWorld(pose);
            } else {
                GL20.glUseProgram(program);
                GL20.glUniform4(parts, pose);
                GL20.glUniform4(surfaces, model.materials);
                GL20.glUniform1f(vertical, inventory ? -1 : 1);
                Entity light = data.length > 1 && data[1] instanceof Entity ? (Entity) data[1] : holder;
                float brightness = inventory || light == null ? 1 : light.getBrightness(1);
                GL20.glUniform1f(ambient, 0.32f + brightness * 0.68f);
                model.draw();
            }
        } finally {
            GL11.glPopMatrix();
            GL11.glPopClientAttrib();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, array);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elements);
            GL13.glClientActiveTexture(texture);
            GL13.glActiveTexture(active);
            if (!host) GL20.glUseProgram(previous);
            GL11.glPopAttrib();
        }
    }

    // 1.7.10 的空手和持物是互斥分支。这里沿用玩家皮肤与渲染器，和物品共用原版挥动变换。
    private static void renderArm(Minecraft mc, boolean host) {
        Render renderer = RenderManager.instance.getEntityRenderObject(mc.thePlayer);
        if (!(renderer instanceof RenderPlayer)) return;
        float block = OpenGlHelper.lastBrightnessX, sky = OpenGlHelper.lastBrightnessY;
        // 深暗环境下工具灯提供少量近处补光。只改当前手臂，不改玩家、世界亮度或光影包。
        boolean fill = !host && block < 160;
        GL11.glPushMatrix();
        try {
            if (fill) OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 160, sky);
            mc.getTextureManager().bindTexture(mc.thePlayer.getLocationSkin());
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(true);
            // 撤销原版只给物品的 0.4 倍缩放，补偿空手与持物的平移差，沿用原版右臂姿势。
            GL11.glScalef(2.5f, 2.5f, 2.5f);
            GL11.glTranslatef(0.08f, -0.08f, 0);
            GL11.glRotatef(45, 0, 1, 0);
            GL11.glTranslatef(-1, 3.6f, 3.5f);
            GL11.glRotatef(120, 0, 0, 1);
            GL11.glRotatef(200, 1, 0, 0);
            GL11.glRotatef(-135, 0, 1, 0);
            GL11.glTranslatef(5.6f, 0, 0);
            ((RenderPlayer) renderer).renderFirstPersonArm(mc.thePlayer);
        } finally {
            if (fill) OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, block, sky);
            GL11.glPopMatrix();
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
                // 终端由手掌托底，捕获器和控制器以把手入掌；皮肤与手型在三者间保持一致。
                if (terminal) GL11.glTranslatef(0.14f, 0.88f, -0.51f);
                else GL11.glTranslatef(0.11f, 0.64f, -0.56f);
                GL11.glScalef(1.125f, 1.125f, 1.125f);
                GL11.glRotatef(terminal ? 9 : 4, 1, 0, 0);
                GL11.glRotatef(terminal ? 4 : 6, 0, 1, 0);
                GL11.glRotatef(terminal ? 3 : 13, 0, 0, 1);
                break;
            case EQUIPPED:
                // 玩家持方块的变换同时翻转了 X、Y 轴，不能沿用第一人称的反向偏航。
                GL11.glTranslatef(0.5f, 0.5f, 0.5f);
                GL11.glRotatef(225, 0, 1, 0);
                GL11.glRotatef(terminal ? 7 : 23, 1, 0, 0);
                GL11.glRotatef(terminal ? 0 : 10, 0, 0, 1);
                GL11.glScalef(1.54f, 1.54f, 1.54f);
                GL11.glTranslatef(0, terminal ? 0.29f : 0.22f, 0);
                break;
            case ENTITY:
                GL11.glScalef(0.86f, 0.86f, 0.86f);
                GL11.glTranslatef(0, 0.28f, 0);
                break;
            default:
                break;
        }
    }
}
