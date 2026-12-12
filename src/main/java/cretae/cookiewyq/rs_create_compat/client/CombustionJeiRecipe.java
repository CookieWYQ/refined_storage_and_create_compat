package cretae.cookiewyq.rs_create_compat.client;

import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import cretae.cookiewyq.rs_create_compat.support.CombustionDisplayCache;
import cretae.cookiewyq.rs_create_compat.support.CombustionDisplayEntry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条「JEI 展示用燃烧配方」：把 {@link CombustionDisplayEntry}（服务端下发 / 本机表展开）转成
 * 可直接交给 JEI 的 {@link ItemStack} / {@link FluidStack} 形状。
 *
 * <h2>数值口径：只有一份真相</h2>
 * <p>{@code energy / amount / perTick} <b>逐字照抄</b>数据包原值，本类不做任何换算；
 * {@link #energyPerTick()} 只是 {@code energy × perTick} 的展示用派生值
 * （机器实际记账也是同一个乘法，见 {@code CombustionGeneratorBlockEntity#consumeItemFuel}）。</p>
 *
 * <p>本类只被 JEI 插件加载（JEI 是可选依赖），因此可以自由用 JEI 相关类型？—— 不，本类刻意
 * <b>不 import 任何 JEI 类型</b>：它只是数据适配，让「配方数据」与「JEI API」保持一层隔离。</p>
 */
public record CombustionJeiRecipe(String key, boolean fluid, List<String> ids,
                                  int energy, int amount, int perTick) {
    public CombustionJeiRecipe {
        key = key == null ? "" : key;
        ids = ids == null ? List.of() : List.copyOf(ids);
        energy = Math.max(1, energy);
        amount = Math.max(1, amount);
        perTick = Math.max(1, perTick);
    }

    /** 一个 tick 的发电量（FE/t）。 */
    public long energyPerTick() {
        return (long) energy * (long) perTick;
    }

    /** 一个 tick 消耗的量（固体 = 个；流体 = mB）。 */
    public long fuelPerTick() {
        return (long) amount * (long) perTick;
    }

    /** 所有条目（JEI 配方注册时调用）。跳过展开后一个 id 都没有的 tag 条目。 */
    public static List<CombustionJeiRecipe> all() {
        final List<CombustionJeiRecipe> recipes = new ArrayList<>();
        for (final CombustionDisplayEntry entry : CombustionDisplayCache.entries()) {
            if (entry.ids().isEmpty()) {
                continue; // tag 展开为空：没有可展示的输入，JEI 侧跳过（条目本身不丢）
            }
            recipes.add(new CombustionJeiRecipe(entry.key(), entry.fluid(), entry.ids(),
                entry.energy(), entry.amount(), entry.perTick()));
        }
        return recipes;
    }

    /** 是 tag 条目（展示 / tooltip 用）。 */
    public boolean isTag() {
        return key.startsWith("#") || key.startsWith("fluid#");
    }

    /** 解析成物品输入（流体条目返回空表）。 */
    public List<ItemStack> itemStacks() {
        if (fluid) {
            return List.of();
        }
        final List<ItemStack> stacks = new ArrayList<>(ids.size());
        for (final String id : ids) {
            final ResourceLocation location = ResourceLocation.tryParse(id);
            final Item item = location == null ? null : BuiltInRegistries.ITEM.getOptional(location).orElse(null);
            if (item != null) {
                stacks.add(new ItemStack(item));
            }
        }
        return stacks;
    }

    /** 解析成流体输入（物品条目返回空表）。 */
    public List<FluidStack> fluidStacks() {
        if (!fluid) {
            return List.of();
        }
        final List<FluidStack> stacks = new ArrayList<>(ids.size());
        for (final String id : ids) {
            final ResourceLocation location = ResourceLocation.tryParse(id);
            final Fluid fluid = location == null ? null
                : BuiltInRegistries.FLUID.getOptional(location).orElse(null);
            if (fluid != null) {
                stacks.add(new FluidStack(BuiltInRegistries.FLUID.wrapAsHolder(fluid), amount));
            }
        }
        return stacks;
    }

    /** JEI 书签 / 复制用的稳定 id（同一 key 必须永远得到同一个 id）。 */
    public ResourceLocation id() {
        final StringBuilder path = new StringBuilder("combustion/");
        for (int index = 0; index < key.length(); index++) {
            final char character = Character.toLowerCase(key.charAt(index));
            if (character == ':') {
                path.append('/');
            } else if (character == '#') {
                path.append("tag/");
            } else if ((character >= 'a' && character <= 'z') || (character >= '0' && character <= '9')
                || character == '_' || character == '-' || character == '.' || character == '/') {
                path.append(character);
            } else {
                path.append('_');
            }
        }
        return ResourceLocation.fromNamespaceAndPath(RS_Create_Compat.MODID, path.toString());
    }
}
