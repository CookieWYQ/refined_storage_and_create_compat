package cretae.cookiewyq.rs_create_compat.client;

import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.gui.widgets.IRecipeExtrasBuilder;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.AbstractRecipeCategory;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;

/**
 * JEI「燃烧发电」分类页（第 145 轮）：<b>烧什么 → 每 tick 消耗多少 → 发多少电</b>。
 *
 * <h2>这一页回答的就是用户第 145 轮那句话</h2>
 * <p>「使用 JEI 界面查看它的发电需求：每 t 消耗的物品数，或者说消耗多少 mB 的燃料、然后能发多少电」：</p>
 * <pre>
 * +------------------------------------------------------------------+  WIDTH = 200
 * | [输入]  ->  每 tick 消耗：1 个                                      |  y = 4
 * |         ->  发电：16,000 FE/t                                      |  y = 15
 * |         ->  单份：16,000 FE / 个                                   |  y = 26
 * +------------------------------------------------------------------+  HEIGHT = 42
 * </pre>
 * <p>流体条目同一布局，只是把「个」换成「mB」、并在「单份」行写出 {@code amount mB → energy FE}。</p>
 *
 * <h2>为什么数值是文字而不是输出槽</h2>
 * <p>本机产物是 <b>FE</b>，JEI 没有「能量」ingredient（原版 / RS 都没注册过）；拿假物品当能量图标会让
 * 玩家以为能把它抠出来。因此能量与消耗量一律画成文字，输入才是真正的 ingredient（物品 / 流体）。</p>
 *
 * <h2>tooltip：整页任意空白处都给完整「发电需求」</h2>
 * <p>第 145 轮用户反馈「ToolTip 没有被渲染」——旧版（降解室 JEI 页）只在 24×16 的箭头矩形里 add，
 * 玩家把鼠标停在文字 / 槽位上就永远看不到。本页的 {@link #getTooltip} 判据是<b>整页范围</b>
 * （JEI 只在鼠标不在槽位上时才调用它），并把「每 tick 消耗 + 发电 + 单份口径」全部再给一遍；
 * tag 条目额外说明「任意匹配的燃料都可以」。</p>
 */
public final class CombustionGeneratorJeiCategory extends AbstractRecipeCategory<CombustionJeiRecipe> {
    /** 页面宽（200 是量出来的：最长一行英文 {@code "Single: 100 mB -> 120,000 FE"} ≈ 150px）。 */
    public static final int WIDTH = 200;
    /** 页面高三行文字（4 / 15 / 26，行距 11）+ 底部留白。 */
    public static final int HEIGHT = 42;

    /** 输入槽左上角（JEI 槽背景会自动 -1，因此这里写的就是「图标」位置）。 */
    private static final int INPUT_X = 2;
    private static final int INPUT_Y = 12;
    /** 箭头（复用原版配方箭头的尺寸）。 */
    private static final int ARROW_X = 26;
    private static final int ARROW_Y = 13;
    /** 文字列左边界（箭头右侧留 6px）。 */
    private static final int TEXT_X = 56;
    private static final int TEXT_Y_1 = 4;
    private static final int TEXT_Y_2 = 15;
    private static final int TEXT_Y_3 = 26;
    /** 文字可用宽度（到页面右边再留 2px）。 */
    private static final int TEXT_WIDTH = WIDTH - TEXT_X - 2;
    /** 正文颜色（JEI 默认背景是浅色）。 */
    private static final int TEXT_COLOR = 0xFF404040;

    // ==================== 语言键（zh_cn / en_us 成对） ====================
    public static final String KEY_PER_TICK_ITEM = "jei.rs_create_compat.combustion_generator.per_tick_item";
    public static final String KEY_PER_TICK_FLUID = "jei.rs_create_compat.combustion_generator.per_tick_fluid";
    public static final String KEY_ENERGY = "jei.rs_create_compat.combustion_generator.energy";
    public static final String KEY_SINGLE_ITEM = "jei.rs_create_compat.combustion_generator.single_item";
    public static final String KEY_SINGLE_FLUID = "jei.rs_create_compat.combustion_generator.single_fluid";
    public static final String KEY_TAG_HINT = "jei.rs_create_compat.combustion_generator.tag_hint";
    public static final String KEY_TAG = "jei.rs_create_compat.combustion_generator.tag";
    /** 第 146 轮：多燃料并存时的「高热量优先」规则（数据无关，写在每条 tooltip 里）。 */
    public static final String KEY_PRIORITY = "jei.rs_create_compat.combustion_generator.priority";

    public CombustionGeneratorJeiCategory(final RecipeType<CombustionJeiRecipe> recipeType,
                                          final Component title, final IDrawable icon) {
        super(recipeType, title, icon, WIDTH, HEIGHT);
    }

    /** 配方 id：JEI 书签 / 复制功能靠它；同一 key 必须永远得到同一个 id。 */
    @Override
    public net.minecraft.resources.ResourceLocation getRegistryName(final CombustionJeiRecipe recipe) {
        return recipe.id();
    }

    // ==================== 配方布局（JEI 做「燃料 → 配方」反查靠这里） ====================

    @Override
    public void setRecipe(final IRecipeLayoutBuilder builder, final CombustionJeiRecipe recipe,
                          final IFocusGroup focuses) {
        final var slot = builder.addInputSlot(INPUT_X, INPUT_Y).setStandardSlotBackground();
        if (recipe.fluid()) {
            for (final FluidStack stack : recipe.fluidStacks()) {
                slot.addFluidStack(stack.getFluid(), stack.getAmount());
            }
            // 流体格按「一格 + 数量」渲染：visible amount = 一份的 mB，高度 16、宽度 16
            slot.setFluidRenderer(Math.max(1, recipe.amount()), false, 16, 16);
        } else {
            slot.addItemStacks(recipe.itemStacks());
        }
    }

    // ==================== 文字 / 箭头（每条配方各自的值） ====================

    @Override
    public void createRecipeExtras(final IRecipeExtrasBuilder builder, final CombustionJeiRecipe recipe,
                                   final IFocusGroup focuses) {
        builder.addRecipeArrow().setPosition(ARROW_X, ARROW_Y);
        final Component perTick = recipe.fluid()
            ? Component.translatable(KEY_PER_TICK_FLUID, RsccJeiText.grouped((int) recipe.fuelPerTick()))
            : Component.translatable(KEY_PER_TICK_ITEM, RsccJeiText.grouped((int) recipe.fuelPerTick()));
        builder.addText(perTick, TEXT_WIDTH, 10).setPosition(TEXT_X, TEXT_Y_1).setColor(TEXT_COLOR);
        builder.addText(Component.translatable(KEY_ENERGY, RsccJeiText.grouped((int) recipe.energyPerTick())),
                TEXT_WIDTH, 10)
            .setPosition(TEXT_X, TEXT_Y_2)
            .setColor(TEXT_COLOR);
        final Component single = recipe.fluid()
            ? Component.translatable(KEY_SINGLE_FLUID, RsccJeiText.grouped(recipe.amount()),
                RsccJeiText.grouped(recipe.energy()))
            : Component.translatable(KEY_SINGLE_ITEM, RsccJeiText.grouped(recipe.energy()));
        builder.addText(single, TEXT_WIDTH, 10).setPosition(TEXT_X, TEXT_Y_3).setColor(TEXT_COLOR);
    }

    // ==================== 悬停 tooltip：整页都给完整发电需求 ====================

    @Override
    public void getTooltip(final ITooltipBuilder tooltip, final CombustionJeiRecipe recipe,
                           final IRecipeSlotsView recipeSlotsView, final double mouseX, final double mouseY) {
        if (mouseX < 0.0D || mouseX >= WIDTH || mouseY < 0.0D || mouseY >= HEIGHT) {
            return;
        }
        // 完整的「发电需求」：每 tick 消耗多少 → 发多少电；单份口径也一并给出。
        if (recipe.fluid()) {
            tooltip.add(Component.translatable(KEY_PER_TICK_FLUID,
                RsccJeiText.grouped((int) recipe.fuelPerTick())));
            tooltip.add(Component.translatable(KEY_SINGLE_FLUID,
                RsccJeiText.grouped(recipe.amount()), RsccJeiText.grouped(recipe.energy())));
        } else {
            tooltip.add(Component.translatable(KEY_PER_TICK_ITEM,
                RsccJeiText.grouped((int) recipe.fuelPerTick())));
            tooltip.add(Component.translatable(KEY_SINGLE_ITEM,
                RsccJeiText.grouped(recipe.energy())));
        }
        tooltip.add(Component.translatable(KEY_ENERGY,
            RsccJeiText.grouped((int) recipe.energyPerTick())));
        // 第 146 轮：机器里同时有多种燃料时按 FE/t 从高到低烧（与画面数据无关的固定规则）
        tooltip.add(Component.translatable(KEY_PRIORITY));
        if (recipe.isTag()) {
            tooltip.add(Component.translatable(KEY_TAG));
            tooltip.add(Component.translatable(KEY_TAG_HINT));
        }
    }

    /** 供自检：一条配方的「每 tick 消耗量」是否为正（防止 0 除 / 显示 0）。 */
    public static boolean hasPositiveRate(final CombustionJeiRecipe recipe) {
        return recipe.fuelPerTick() > 0 && recipe.energyPerTick() > 0;
    }

    /** 供自检：把固定输入槽位置暴露出来（不写裸数字的第二处）。 */
    public static int inputX() {
        return INPUT_X;
    }

    public static int inputY() {
        return INPUT_Y;
    }

    /** 防御：流体 id 是否存在（自检用）。 */
    public static boolean knownFluid(final String id) {
        final net.minecraft.resources.ResourceLocation location =
            net.minecraft.resources.ResourceLocation.tryParse(id);
        if (location == null) {
            return false;
        }
        final Fluid fluid = net.minecraft.core.registries.BuiltInRegistries.FLUID.getOptional(location)
            .orElse(null);
        return fluid != null;
    }
}
