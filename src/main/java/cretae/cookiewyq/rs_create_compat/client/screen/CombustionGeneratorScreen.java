package cretae.cookiewyq.rs_create_compat.client.screen;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import cretae.cookiewyq.rs_create_compat.client.widget.RsccEnergyBar;
import cretae.cookiewyq.rs_create_compat.client.widget.RsccNumberField;
import cretae.cookiewyq.rs_create_compat.client.widget.RsccTextFit;
import cretae.cookiewyq.rs_create_compat.menu.CombustionGeneratorMenu;
import cretae.cookiewyq.rs_create_compat.support.CombustionGeneratorSpec;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 燃烧发电机界面（第 145 轮新增，第 146 轮扩成 16 格 / 176×182）：<b>九宫格贴图背景 + 16 格固体燃料 +
 * 流体罐 + 唯一一条能量条 + 火焰指示灯</b>。
 *
 * <h2>按用户约定好的画法</h2>
 * <ul>
 *     <li><b>背景</b>：{@code textures/gui/combustion_generator.png}（176×182，由
 *     {@code tools/make_gui_bg.py --slots-menu} 用 {@code pic/bg.png} 九宫格 + {@code pic/slot.png}
 *     烘焙槽框生成），{@code renderBg} 里<b>一次 9 参 blit</b> 画完 —— 不出现任何 {@code fill} 面板 /
 *     逐槽画框；</li>
 *     <li><b>能量条</b>：{@link RsccEnergyBar}（RS 原版 ProgressWidget + 同款 1px 黑框），
 *     与范围充电器 / 降解室发电机是同一实现、同一高度 51；悬停给出「存量 / 容量 FE」与本 tick 状态。
 *     位置 / 高度来自 {@link CombustionGeneratorSpec}；</li>
 *     <li><b>流体罐</b>：{@link RsccEnergyBar} 同高的 16×70 竖槽，罐内液体用 <b>RS 原版
 *     {@code AbstractFluidRenderer} 同款做法</b>现画 —— 取流体 still 贴图 + tint 顶点色，16×16
 *     从罐底向上平铺（第 147 轮修掉了「只画一根 tint 纯色柱 / 白条」的旧实现），
 *     悬停给「流体名 + 数量 / 容量」；</li>
 *     <li><b>火焰</b>：原版 1.20.2+ 的独立 sprite {@code container/furnace/lit_progress}
 *     （从 GUI sprite 管理器取，资源包可覆盖）；本 tick 烧了燃料就亮，闲着时用顶点色 tint 压暗
 *     （位置仍是 JEI 燃烧配方的可点区域）。</li>
 * </ul>
 *
 * <h2>数据全部来自服务端</h2>
 * <p>电量、罐量、燃料种类 / 数量 / 单份发电量、推送速率全部读 {@link CombustionGeneratorMenu}
 * 的数据槽（服务端权威）。界面<b>绝不</b>读本地 {@code Config}、也绝不自己算「每 tick 发多少电」——
 * 专服上客户端配置可能不同，各算一遍必然分叉。</p>
 *
 * <h2>工具提示</h2>
 * <p>1.21.1 的 {@code AbstractContainerScreen#render} <b>不会</b>自动调用 renderTooltip（见
 * {@code FEEnergyCubeScreen} / {@code tools/selfcheck_gui_tooltip_render.py}），因此本界面在
 * {@code render} 里<b>手动</b>调一次 {@code renderTooltip} 画槽位物品提示，再画罐 / 火焰自己的提示。</p>
 */
public class CombustionGeneratorScreen extends AbstractContainerScreen<CombustionGeneratorMenu> {
    /** 本界面背景贴图（176×182，与 {@link CombustionGeneratorSpec} 逐像素一致）。 */
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(
        RS_Create_Compat.MODID, "textures/gui/combustion_generator.png");

    /**
     * 原版熔炉「燃料燃烧」精灵（1.20.2 起从 {@code furnace.png} 拆出来的独立 sprite）。
     * <p><b>必须从 GUI sprite 管理器取这枚 sprite，不能再去 {@code furnace.png} 里按硬编码 uv 抠图</b>：
     * 1.21.1 的 {@code container/furnace.png} 里这块区域已经空掉；而资源包（本整合包就装了
     * Create 风格界面包）又会把整张 {@code furnace.png} 重画 —— 旧写法会从资源包底图里抠出
     * 「棕色方块 + 白条」（第 147 轮用户截图里被当成「箭头」的那块），sprite 才会跟着资源包换图。</p>
     */
    private static final ResourceLocation FLAME_SPRITE =
        ResourceLocation.withDefaultNamespace("container/furnace/lit_progress");
    /** 流体 still 贴图的平铺边长（原版流体贴图就是 16×16）。 */
    private static final int FLUID_TILE = 16;

    /** 英文 / 日文等长语言下的标题色（浅灰面板用深色字）。 */
    private static final int COLOR_TITLE = 0xFF404040;
    /** 罐轨道底色（与 RsccEnergyBar 的槽底同色）。 */
    private static final int COLOR_TRACK = 0xFF2C2C2C;
    /** 罐边框色（与 RsccEnergyBar 的 1px 黑框同色）。 */
    private static final int COLOR_FRAME = 0xFF000000;

    public CombustionGeneratorScreen(final CombustionGeneratorMenu menu, final Inventory inventory,
                                     final Component title) {
        super(menu, inventory, title);
        this.imageWidth = CombustionGeneratorSpec.PANEL_WIDTH;
        this.imageHeight = CombustionGeneratorSpec.PANEL_HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        // 整个界面唯一的一条「条」：RS 原版 ProgressWidget（1px 黑框 + #2C2C2C 槽底由 renderBg 的
        // drawTrack 画，亮起部分由 widget 自己画）。tooltip 里额外给「燃烧中 / 缓存满」状态，
        // 这样界面不需要再画任何固定文本行（用户在第 126 轮明确讨厌固定读数行）。
        addRenderableWidget(RsccEnergyBar.create(
            leftPos + CombustionGeneratorSpec.ENERGY_X,
            topPos + CombustionGeneratorSpec.ENERGY_Y,
            CombustionGeneratorSpec.ENERGY_HEIGHT,
            () -> menu.getEnergyStored(), () -> menu.getEnergyCapacity(),
            () -> energyTooltip()));
    }

    /** 能量条悬停提示：缓存读数 + 本 tick 状态（全部来自数据槽）。 */
    private List<Component> energyTooltip() {
        final List<Component> lines = new ArrayList<>(3);
        lines.add(Component.translatable(
            "gui.rs_create_compat.combustion_generator.energy",
            RsccNumberField.grouped(menu.getEnergyStored()),
            RsccNumberField.grouped(menu.getEnergyCapacity())));
        if (menu.isBufferFull()) {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.buffer_full"));
        } else if (menu.isWorking()) {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.working",
                RsccNumberField.grouped(menu.getFePerTick())));
        } else if (menu.hasFuel()) {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.waiting"));
        } else {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.no_fuel"));
        }
        if (menu.hasNetwork()) {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.network"));
        }
        return lines;
    }

    // ==================== 背景：一次 blit + 罐轨道 + 能量条轨道 + 火焰 ====================

    @Override
    protected void renderBg(final GuiGraphics guiGraphics, final float partialTick,
                            final int mouseX, final int mouseY) {
        // 整幅贴图一次 blit（面板 / 边框 / 16 个燃料槽框全在 PNG 里）
        guiGraphics.blit(TEXTURE, leftPos, topPos, 0, 0,
            CombustionGeneratorSpec.PANEL_WIDTH, CombustionGeneratorSpec.PANEL_HEIGHT,
            CombustionGeneratorSpec.PANEL_WIDTH, CombustionGeneratorSpec.PANEL_HEIGHT);
        // 流体罐：1px 黑框 + 深色槽底（液体本体在 drawTankFluid 里用真实贴图平铺）
        drawTankTrack(guiGraphics);
        // 能量条的 1px 黑框 + #2C2C2C 槽底（亮起部分由 widget 自己画；顺序必须在贴图之后）
        RsccEnergyBar.drawTrack(guiGraphics,
            leftPos + CombustionGeneratorSpec.ENERGY_X,
            topPos + CombustionGeneratorSpec.ENERGY_Y,
            CombustionGeneratorSpec.ENERGY_HEIGHT);
        // 液体是直接用 Tesselator 画的（RS AbstractFluidRenderer 同款，见 drawTankFluid）。
        // 必须先把上面这些还在缓冲里的背景 / 槽底顶点刷出去，否则液体先画、槽底后刷会把液体盖住。
        guiGraphics.flush();
        drawTankFluid(guiGraphics);
        drawFlame(guiGraphics);
    }

    /** 流体罐的 1px 黑框 + {@code #2C2C2C} 槽底（与能量条同一套色值）。 */
    private void drawTankTrack(final GuiGraphics guiGraphics) {
        final int x = leftPos + CombustionGeneratorSpec.TANK_X;
        final int y = topPos + CombustionGeneratorSpec.TANK_Y;
        final int width = CombustionGeneratorSpec.TANK_WIDTH;
        final int height = CombustionGeneratorSpec.TANK_HEIGHT;
        guiGraphics.fill(x - 1, y - 1, x + width + 1, y + height + 1, COLOR_FRAME);
        guiGraphics.fill(x, y, x + width, y + height, COLOR_TRACK);
    }

    /**
     * 罐内液体：<b>RS 原版 {@code AbstractFluidRenderer} 同款画法</b> ——
     * {@code IClientFluidTypeExtensions#getStillTexture} 取流体 still 贴图、
     * {@code getTintColor} 取顶点色，<b>16×16 从罐底向上平铺</b>，顶部不足一格时只采该贴图
     * 的「底部若干行」（保持从下往上平铺的连续性，不会把整张贴图纵向拉伸）。
     *
     * <p>第 147 轮修的就是这里：旧实现用 {@code fill} 画一根 tint 纯色柱，柴油这类
     * tint 为白色的流体在界面里就是一根<b>纯白条</b>（用户截图反馈）；现在画的是货真价实的
     * 流体贴图，和精致存储 / JEI 里看到的一致。</p>
     */
    private void drawTankFluid(final GuiGraphics guiGraphics) {
        final FluidStack fluid = tankFluid();
        if (fluid.isEmpty() || menu.getTankCapacity() <= 0) {
            return;
        }
        final int x = leftPos + CombustionGeneratorSpec.TANK_X;
        final int y = topPos + CombustionGeneratorSpec.TANK_Y;
        final int width = CombustionGeneratorSpec.TANK_WIDTH;
        final int height = CombustionGeneratorSpec.TANK_HEIGHT;
        final int filled = Math.max(1, Math.round(
            (float) menu.getTankAmount() / (float) menu.getTankCapacity() * height));
        final IClientFluidTypeExtensions ext = IClientFluidTypeExtensions.of(fluid.getFluid());
        final int tint = ext.getTintColor(fluid);
        final ResourceLocation still = ext.getStillTexture(fluid);
        if (still == null) {
            // 兜底：极少数自定义流体没给 still 贴图 —— 退化成 tint 色柱，至少能读出「有液体」
            guiGraphics.fill(x, y + height - filled, x + width, y + height,
                0xFF000000 | (tint & 0x00FFFFFF));
            return;
        }
        final TextureAtlasSprite sprite =
            Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(still);
        final int red = tint >> 16 & 255;
        final int green = tint >> 8 & 255;
        final int blue = tint & 255;
        RenderSystem.setShaderTexture(0, sprite.atlasLocation());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        final Matrix4f matrix = guiGraphics.pose().last().pose();
        final BufferBuilder buffer = Tesselator.getInstance().begin(
            VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        final int bottom = y + height;
        int covered = 0;
        while (covered < filled) {
            final int tileHeight = Math.min(FLUID_TILE, filled - covered);
            final int tileBottom = bottom - covered;
            final int tileTop = tileBottom - tileHeight;
            // 满格 = 整张 still 贴图；顶部残格 = 该贴图底部 tileHeight 行（平铺连续）
            final float v1 = sprite.getV1();
            final float v0 = v1 - (v1 - sprite.getV0()) * ((float) tileHeight / (float) FLUID_TILE);
            buffer.addVertex(matrix, x, tileBottom, 0)
                .setUv(sprite.getU0(), v1).setColor(red, green, blue, 255);
            buffer.addVertex(matrix, x + width, tileBottom, 0)
                .setUv(sprite.getU1(), v1).setColor(red, green, blue, 255);
            buffer.addVertex(matrix, x + width, tileTop, 0)
                .setUv(sprite.getU1(), v0).setColor(red, green, blue, 255);
            buffer.addVertex(matrix, x, tileTop, 0)
                .setUv(sprite.getU0(), v0).setColor(red, green, blue, 255);
            covered += tileHeight;
        }
        BufferUploader.drawWithShader(buffer.buildOrThrow());
    }

    /**
     * 火焰指示灯：本 tick 真的烧掉了一份燃料就亮（原版熔炉的同一枚 sprite）。
     * <p>闲着时用<b>顶点色 tint</b>压暗（同一个 sprite，仍可悬停 / 点进 JEI），不再像旧实现那样从
     * {@code furnace.png} 的硬编码 uv 处抠图 —— 资源包一改底图就抠出「棕色方块 + 白条」。</p>
     * <p>压暗必须走 {@code blit(..., sprite, r, g, b, a)} 这个带颜色的重载：它内部用
     * {@code POSITION_TEX_COLOR} 顶点色；而 {@code blitSprite} 的无色重载根本不读
     * {@code RenderSystem.setShaderColor}（试过 {@code setColor} 压暗，没有效果）。</p>
     */
    private void drawFlame(final GuiGraphics guiGraphics) {
        final int x = leftPos + CombustionGeneratorSpec.FLAME_X;
        final int y = topPos + CombustionGeneratorSpec.FLAME_Y;
        final int size = CombustionGeneratorSpec.FLAME_SIZE;
        final TextureAtlasSprite sprite = Minecraft.getInstance().getGuiSprites().getSprite(FLAME_SPRITE);
        final float tint = menu.isWorking() ? 1.0F : 0.35F;
        guiGraphics.blit(x, y, 0, size, size, sprite, tint, tint, tint, 1.0F);
    }

    // ==================== 前景 / 文字 / 工具提示 ====================

    @Override
    public void render(final GuiGraphics guiGraphics, final int mouseX, final int mouseY,
                       final float partialTick) {
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        // 1.21.1 的 AbstractContainerScreen#render 不调用 renderTooltip（原版留给子类的钩子）：
        // 不手动调，16 格燃料里的物品永远没有悬浮提示。必须先于自绘提示（物品提示优先）。
        renderTooltip(guiGraphics, mouseX, mouseY);
        drawTankTooltip(guiGraphics, mouseX, mouseY);
        drawFlameTooltip(guiGraphics, mouseX, mouseY);
    }

    /** 标题：放不下缩字号，绝不截断（宽度 = 面板宽 - 两侧留白）。 */
    @Override
    protected void renderLabels(final GuiGraphics guiGraphics, final int mouseX, final int mouseY) {
        RsccTextFit.drawFitLine(guiGraphics, font, title, titleLabelX, titleLabelY,
            CombustionGeneratorSpec.PANEL_WIDTH - CombustionGeneratorSpec.CONTENT_INSET * 2,
            COLOR_TITLE);
    }

    /** 悬停流体罐：流体名 + 数量 / 容量（空罐时明确说「空」）。 */
    private void drawTankTooltip(final GuiGraphics guiGraphics, final int mouseX, final int mouseY) {
        final int x = leftPos + CombustionGeneratorSpec.TANK_X;
        final int y = topPos + CombustionGeneratorSpec.TANK_Y;
        if (!isHovering(CombustionGeneratorSpec.TANK_X, CombustionGeneratorSpec.TANK_Y,
            CombustionGeneratorSpec.TANK_WIDTH, CombustionGeneratorSpec.TANK_HEIGHT, mouseX, mouseY)) {
            return;
        }
        final List<Component> lines = new ArrayList<>(2);
        final FluidStack fluid = tankFluid();
        if (fluid.isEmpty()) {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.tank.empty"));
        } else {
            lines.add(fluid.getHoverName());
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.tank.amount",
                RsccNumberField.grouped(menu.getTankAmount()),
                RsccNumberField.grouped(menu.getTankCapacity())));
        }
        guiGraphics.renderTooltip(font, lines, Optional.empty(), mouseX, mouseY);
    }

    /** 悬停火焰：上一 tick 烧掉的燃料口径（「每 tick 消耗多少 → 发多少电」）。 */
    private void drawFlameTooltip(final GuiGraphics guiGraphics, final int mouseX, final int mouseY) {
        if (!isHovering(CombustionGeneratorSpec.FLAME_X, CombustionGeneratorSpec.FLAME_Y,
            CombustionGeneratorSpec.FLAME_SIZE, CombustionGeneratorSpec.FLAME_SIZE, mouseX, mouseY)) {
            return;
        }
        final List<Component> lines = new ArrayList<>(2);
        if (menu.getFuelKind() == 2) {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.last_fluid",
                RsccNumberField.grouped(menu.getFuelAmount()),
                RsccNumberField.grouped(menu.getFuelEnergy()),
                RsccNumberField.grouped(menu.getFePerTick())));
        } else if (menu.getFuelKind() == 1) {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.last_item",
                RsccNumberField.grouped(menu.getFuelAmount()),
                RsccNumberField.grouped(menu.getFuelEnergy()),
                RsccNumberField.grouped(menu.getFePerTick())));
        } else {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.no_fuel"));
        }
        if (jeiPresent()) {
            lines.add(Component.translatable("gui.rs_create_compat.combustion_generator.jei_hint"));
        }
        guiGraphics.renderTooltip(font, lines, Optional.empty(), mouseX, mouseY);
    }

    /** JEI 是否在场（只问加载器，不引用任何 JEI 类型 —— JEI 是本工程可选依赖）。 */
    private static boolean jeiPresent() {
        return net.neoforged.fml.ModList.get() != null
            && net.neoforged.fml.ModList.get().isLoaded("jei");
    }

    /** 罐内流体（客户端用数据槽里的注册 id 重新解析；绝不本地读方块实体）。 */
    private FluidStack tankFluid() {
        final int id = menu.getTankFluidId();
        if (id < 0 || menu.getTankAmount() <= 0) {
            return FluidStack.EMPTY;
        }
        final Fluid fluid = BuiltInRegistries.FLUID.byId(id);
        if (fluid == null || fluid == Fluids.EMPTY) {
            return FluidStack.EMPTY;
        }
        return new FluidStack(BuiltInRegistries.FLUID.wrapAsHolder(fluid), menu.getTankAmount());
    }

    /** 调试 / 自检用：界面槽数与菜单声明必须一致。 */
    public static int expectedSlotCount() {
        return CombustionGeneratorMenu.TOTAL_SLOT_COUNT;
    }
}
