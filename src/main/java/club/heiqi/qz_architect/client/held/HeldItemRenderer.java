package club.heiqi.qz_architect.client.held;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BiFunction;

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
import net.minecraft.item.Item;
import net.minecraft.item.ItemMap;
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

import club.heiqi.qz_architect.client.ShaderProgram;

/** 仅在客户端为明确绑定的物品装配刚性 GLB。调用者提供姿势资源与各持有者的独立轨道。 */
public final class HeldItemRenderer implements IItemRenderer, IResourceManagerReloadListener {

    private static final Logger LOG = LogManager.getLogger(HeldItemRenderer.class);
    private final Map<Item, Binding> items = new IdentityHashMap<>();
    private final Map<ResourceLocation, HeldDrawable> models = new HashMap<>();
    private final ResourceLocation shaders;
    private int program, parts, surfaces, ambient, vertical;
    private boolean installed;

    private static final class Binding {

        final ResourceLocation model, profile;
        final String idle;
        final BiFunction<EntityPlayer, ItemStack, HeldAnimation> playback;
        HeldDisplay display;
        HeldDrawable drawable;

        Binding(ResourceLocation model, ResourceLocation profile, String idle,
            BiFunction<EntityPlayer, ItemStack, HeldAnimation> playback) {
            this.model = model;
            this.profile = profile;
            this.idle = idle;
            this.playback = playback;
        }
    }

    /** 着色器路径不含扩展名；传入空值时只走游戏原生绘制。 */
    public HeldItemRenderer(ResourceLocation shaders) {
        this.shaders = shaders;
    }

    /** 只绑定自己拥有的物品。地图和已有专用渲染器的物品保持原处理，静态模型可省略播放源。 */
    public void bind(Item item, ResourceLocation model, ResourceLocation profile, String idle,
        BiFunction<EntityPlayer, ItemStack, HeldAnimation> playback) {
        if (installed) throw new IllegalStateException("请在安装前绑定物品");
        if (item instanceof ItemMap || items.containsKey(item)) return;
        ItemStack probe = new ItemStack(item);
        for (ItemRenderType type : ItemRenderType.values()) {
            if (MinecraftForgeClient.getItemRenderer(probe, type) != null) {
                LOG.info("物品已有渲染器，保留原处理：" + model);
                return;
            }
        }
        items.put(item, new Binding(model, profile, idle, playback));
    }

    public void install() {
        if (installed || items.isEmpty()) return;
        installed = true;
        ((IReloadableResourceManager) Minecraft.getMinecraft().getResourceManager()).registerReloadListener(this);
        for (Item item : items.keySet()) MinecraftForgeClient.registerItemRenderer(item, this);
    }

    @Override
    public void onResourceManagerReload(IResourceManager resources) {
        for (HeldDrawable model : models.values()) model.close();
        models.clear();
        if (program != 0) GL20.glDeleteProgram(program);
        program = 0;
        if (shaders != null) loadProgram(resources);
        for (Binding binding : items.values()) {
            binding.drawable = null;
            try (InputStream input = resources.getResource(binding.profile).getInputStream()) {
                binding.display = HeldDisplay.read(input);
                binding.drawable = load(resources, binding.model);
            } catch (IOException | RuntimeException error) {
                LOG.warn("持物资源不可用，回退原版：" + binding.model + " / " + binding.profile, error);
            }
        }
    }

    private void loadProgram(IResourceManager resources) {
        try {
            program = ShaderProgram.link(shader(resources, "vert"), shader(resources, "frag"));
            parts = GL20.glGetUniformLocation(program, "parts[0]");
            surfaces = GL20.glGetUniformLocation(program, "surfaces[0]");
            ambient = GL20.glGetUniformLocation(program, "ambient");
            vertical = GL20.glGetUniformLocation(program, "vertical");
        } catch (IOException | RuntimeException error) {
            if (program != 0) GL20.glDeleteProgram(program);
            program = 0;
            LOG.warn("持物着色器不可用，改用游戏原生材质通道", error);
        }
    }

    private String shader(IResourceManager resources, String suffix) throws IOException {
        ResourceLocation location = new ResourceLocation(shaders.getResourceDomain(), shaders.getResourcePath() + "." + suffix);
        try (InputStream input = resources.getResource(location).getInputStream()) {
            return new String(ByteStreams.toByteArray(input), StandardCharsets.UTF_8);
        }
    }

    private HeldDrawable load(IResourceManager resources, ResourceLocation location) throws IOException {
        HeldDrawable model = models.get(location);
        if (model != null) return model;
        try (InputStream input = resources.getResource(location).getInputStream()) {
            HeldGlb glb = HeldGlb.read(input);
            model = new HeldDrawable(new HeldRig(glb), new HeldMesh(glb));
            models.put(location, model);
            return model;
        }
    }

    @Override
    public boolean handleRenderType(ItemStack stack, ItemRenderType type) {
        Binding binding = items.get(stack.getItem());
        return binding != null && binding.drawable != null && binding.display.view(type) != null;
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
        Binding binding = items.get(stack.getItem());
        Minecraft mc = Minecraft.getMinecraft();
        HeldDrawable model = binding.drawable;
        boolean inventory = type == ItemRenderType.INVENTORY;
        boolean first = type == ItemRenderType.EQUIPPED_FIRST_PERSON;
        EntityPlayer holder = first ? mc.thePlayer : null;
        if (type == ItemRenderType.EQUIPPED && data.length > 1 && data[1] instanceof EntityPlayer) {
            holder = (EntityPlayer) data[1];
        }
        HeldAnimation track = holder != null && binding.playback != null ? binding.playback.apply(holder, stack) : null;
        FloatBuffer pose = model.rig.sample(track, binding.idle);
        // 光影包可能正写多张缓冲或绘制阴影；不能替换它的程序，也不能把光照坐标当成切线。
        boolean host = program == 0 || !inventory && HeldWorldMesh.shaderPackActive();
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
                if (binding.display.arm && holder != null && !holder.isInvisible()) {
                    renderArm(mc, host ? 0 : binding.display.handLight * 16);
                }
            }
            binding.display.view(type).apply(type);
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
    private static void renderArm(Minecraft mc, int minimumLight) {
        Render renderer = RenderManager.instance.getEntityRenderObject(mc.thePlayer);
        if (!(renderer instanceof RenderPlayer)) return;
        float block = OpenGlHelper.lastBrightnessX, sky = OpenGlHelper.lastBrightnessY;
        // 深暗环境下物品灯提供少量近处补光。只改当前手臂，不改玩家、世界亮度或光影包。
        boolean fill = block < minimumLight;
        GL11.glPushMatrix();
        try {
            if (fill) OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, minimumLight, sky);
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
}
