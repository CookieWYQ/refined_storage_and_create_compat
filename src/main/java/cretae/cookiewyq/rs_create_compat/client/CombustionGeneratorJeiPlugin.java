package cretae.cookiewyq.rs_create_compat.client;

import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import cretae.cookiewyq.rs_create_compat.client.screen.CombustionGeneratorScreen;
import cretae.cookiewyq.rs_create_compat.support.CombustionGeneratorSpec;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.handlers.IGuiClickableArea;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.recipe.IFocusFactory;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.runtime.IRecipesGui;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.Collection;
import java.util.List;

/**
 * JEI 集成（第 145 轮）：给「燃烧发电机」加一个真正的配方分类 ——
 * 「烧什么 → 每 tick 消耗多少 → 发多少电」，并且<b>点机器界面右下角那枚火焰</b>就能跳过来。
 *
 * <h2>与降解室发电机 JEI 的关系</h2>
 * <p>同一套骨架（分类 + 配方数据 + 页面 + 点击链路 + 数据下发），但本页的数值口径是
 * <b>「每 tick」</b>而不是「每件耗时 N 刻」：固体 {@code energy × per_tick}、流体
 * {@code amount × per_tick} mB，正是用户第 145 轮要的「发电需求」。</p>
 *
 * <h2>为什么本类可以直接 import JEI 类型</h2>
 * <p>本类只被 JEI 加载（{@code @JeiPlugin}），没有 JEI 时根本不会被加载；机器界面 / 主类
 * <b>不</b>引用它。JEI 自始至终是本工程的可选依赖（见 {@code build.gradle}）。</p>
 */
@JeiPlugin
public final class CombustionGeneratorJeiPlugin implements IModPlugin {
    /** 分类的配方类型 id（也会出现在书签 / 复制的 id 里，改它等于让旧书签失效）。 */
    public static final ResourceLocation RECIPE_TYPE_ID =
        ResourceLocation.fromNamespaceAndPath(RS_Create_Compat.MODID, "combustion_generator");

    /** 配方类型：{@code T} 是本工程自己的展示 record（不是原版 Recipe）。 */
    public static final RecipeType<CombustionJeiRecipe> RECIPE_TYPE =
        RecipeType.create(RECIPE_TYPE_ID.getNamespace(), RECIPE_TYPE_ID.getPath(),
            CombustionJeiRecipe.class);

    /** 分类标题键。 */
    private static final String KEY_TITLE = "jei.rs_create_compat.combustion_generator.title";
    private static final String KEY_INFO_IMMEDIATE = "jei.rs_create_compat.combustion_generator.info_immediate";
    private static final String KEY_INFO_DATA = "jei.rs_create_compat.combustion_generator.info_data";
    private static final String KEY_INFO_OUTPUT = "jei.rs_create_compat.combustion_generator.info_output";

    /** 已注册的分类实例（点击处理体用）。只由 JEI 在客户端主线程写一次。 */
    private static volatile CombustionGeneratorJeiCategory category;

    @Override
    public ResourceLocation getPluginUid() {
        return ResourceLocation.fromNamespaceAndPath(RS_Create_Compat.MODID, "combustion_generator_jei");
    }

    @Override
    public void registerCategories(final IRecipeCategoryRegistration registration) {
        final CombustionGeneratorJeiCategory created = new CombustionGeneratorJeiCategory(
            RECIPE_TYPE,
            Component.translatable(KEY_TITLE),
            registration.getJeiHelpers().getGuiHelper()
                .createDrawableItemStack(new ItemStack(RS_Create_Compat.COMBUSTION_GENERATOR_ITEM.get())));
        category = created;
        registration.addRecipeCategories(created);
    }

    @Override
    public void registerRecipes(final IRecipeRegistration registration) {
        registration.addRecipes(RECIPE_TYPE, CombustionJeiRecipe.all());
        // 机器物品自己的「信息页」：三条最容易误解的规则。
        registration.addIngredientInfo(new ItemStack(RS_Create_Compat.COMBUSTION_GENERATOR_ITEM.get()),
            VanillaTypes.ITEM_STACK,
            Component.translatable(KEY_INFO_IMMEDIATE),
            Component.translatable(KEY_INFO_DATA),
            Component.translatable(KEY_INFO_OUTPUT));
    }

    @Override
    public void registerRecipeCatalysts(final IRecipeCatalystRegistration registration) {
        registration.addRecipeCatalyst(new ItemStack(RS_Create_Compat.COMBUSTION_GENERATOR_ITEM.get()),
            RECIPE_TYPE);
    }

    @Override
    public void registerGuiHandlers(final IGuiHandlerRegistration registration) {
        registration.addGuiContainerHandler(CombustionGeneratorScreen.class, new FlameClickHandler());
    }

    /** 「机器界面里可点的配方区域」——只有那枚火焰。 */
    private static final class FlameClickHandler
        implements IGuiContainerHandler<CombustionGeneratorScreen> {

        @Override
        public Collection<IGuiClickableArea> getGuiClickableAreas(final CombustionGeneratorScreen screen,
                                                                  final double guiMouseX,
                                                                  final double guiMouseY) {
            return List.of(new IGuiClickableArea() {
                @Override
                public Rect2i getArea() {
                    // 与机器界面画火焰用的是同一份常量（Spec），不在这里另写一套数字。
                    return new Rect2i(CombustionGeneratorSpec.FLAME_X, CombustionGeneratorSpec.FLAME_Y,
                        CombustionGeneratorSpec.FLAME_SIZE, CombustionGeneratorSpec.FLAME_SIZE);
                }

                @Override
                public boolean isTooltipEnabled() {
                    // 界面自己画「上一 tick 燃料 / 点击提示」；这里关掉，免得两个 tooltip 叠一起。
                    return false;
                }

                @Override
                public void onClick(final IFocusFactory focusFactory, final IRecipesGui recipesGui) {
                    // 点击 = 打开整个分类（与熔炉箭头一致的行为；本机客户端不知道「哪一条正在烧」，
                    // 也不该猜 —— 直接给全表最稳）。
                    recipesGui.showTypes(List.of(RECIPE_TYPE));
                }
            });
        }
    }

    /** 供自检：分类是否已经注册（JEI 不在场时恒 false）。 */
    public static boolean registered() {
        return category != null;
    }
}
