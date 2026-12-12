package cretae.cookiewyq.rs_create_compat.support;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 「燃烧燃料表」—— 燃烧发电机唯一的数据来源（<b>整张表由数据包驱动</b>）。
 *
 * <h2>文件格式</h2>
 * <p>扫描 {@code data/<namespace>/combustion_fuel/*.json}（见 {@link CombustionFuelDataLoader}）：</p>
 * <pre>
 * {
 *   "replace": false,               // true = 先清空已累积的表（默认 false = 追加）
 *   "mod_loaded": "createdieselgenerators",  // 可选：该 mod 没装就整份跳过
 *   "remove": ["minecraft:oak_log", "#minecraft:planks", "fluid:minecraft:lava"],  // 可选
 *   "entries": [
 *     {"item": "minecraft:coal", "energy": 16000},                       // 1 个 → 16000 FE，每 tick 1 个
 *     {"tag": "minecraft:logs", "energy": 4000, "per_tick": 1},          // tag（任意原木）
 *     {"fluid": "createdieselgenerators:diesel", "amount": 100, "energy": 120000},
 *     {"fluid_tag": "c:diesel", "amount": 100, "energy": 120000, "per_tick": 1}
 *   ]
 * }
 * </pre>
 *
 * <h2>覆盖顺序（与降解表同一套「后写覆盖先写」）</h2>
 * <ol>
 *     <li>文件排序：本模组 {@code rs_create_compat} 的内置表<b>永远最先</b>，其余命名空间按字母序；</li>
 *     <li>同一命名空间内按路径字母序；</li>
 *     <li>同一物品 / 流体被多次声明时<b>后出现的赢</b>；查询时<b>精确 id 永远优先于所有 tag</b>；</li>
 *     <li>{@code "replace": true} 清空此前累积的全部条目（含内置表）；{@code remove} 在它之后、
 *     {@code entries} 之前生效。</li>
 * </ol>
 * <p>于是玩家可以用一个只含「柴油删掉、岩浆加强」的数据包精确控制默认表 —— 这正是用户
 * 「柴油太强我会删掉、岩浆太弱我会加强」的要求，不需要改代码。</p>
 *
 * <h2>容错（别人的数据包写错不许炸服务器）</h2>
 * <p>逐文件、逐条目 try/catch：缺 id / 缺 energy / 数值越界都只跳过或夹回<b>这一条</b>；
 * tag 是懒匹配（重载时 TagManager 可能还没跑完，展开会得到空集合）。</p>
 *
 * <h2>客户端为什么「放行」</h2>
 * <p>专用服务器上客户端拿不到服务端的 {@code data/} 数据包，本机表为空。若把「查不到」当成
 * 「不是燃料」，客户端会拒绝把燃料放进槽（而真正的判定在服务端）。因此表没被重载过时
 * {@code isFuelItem / isFuelFluid} 返回 true：客户端放行、服务端权威。
 * JEI 用的数据由服务端在 {@code OnDatapackSyncEvent} 下发（{@link CombustionDisplayCache}）。</p>
 */
public final class CombustionFuelTable {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** 本模组命名空间（内置默认表所在，排序时永远最先）。 */
    private static final String BUILTIN_NAMESPACE = RS_Create_Compat.MODID;

    /** 空表（重载前的初始状态）。 */
    private static final State EMPTY = new State(List.of(), Map.of(), List.of(), Map.of(), List.of());
    /** 当前生效的表（整体替换，绝不就地修改）。 */
    private static volatile State state = EMPTY;
    /** 是否至少完成过一次数据包重载（false = 专用服务器的客户端，见类注释）。 */
    private static volatile boolean applied;
    /** 重载版本号（每完成一次 +1）。 */
    private static volatile long revision;
    /** 最近一次重载的汇总。 */
    private static volatile LoadReport lastReport = new LoadReport(0, 0, 0, 0, 0, 0L);

    private CombustionFuelTable() {
    }

    /** 一次重载的结果汇总（日志 / 自检共用）。 */
    public record LoadReport(int files, int applied, int skipped, int entryErrors, int clamped,
                             long elapsedMs) {
        /** 是否一切正常。 */
        public boolean clean() {
            return skipped == 0 && entryErrors == 0 && clamped == 0;
        }
    }

    /** 物品 tag 绑定（懒匹配）。 */
    public record ItemTagBinding(TagKey<Item> tag, CombustionFuelProfile profile) {
    }

    /** 流体 tag 绑定（懒匹配）。 */
    public record FluidTagBinding(TagKey<Fluid> tag, CombustionFuelProfile profile) {
    }

    /**
     * 表快照。
     *
     * @param ordered      声明顺序（JEI 展示顺序；同一 key 后写覆盖先写后只剩最后一条）
     * @param byItem       精确物品
     * @param byItemTag    物品 tag（按声明顺序）
     * @param byFluid      精确流体
     * @param byFluidTag   流体 tag（按声明顺序）
     */
    public record State(List<Binding> ordered, Map<Item, CombustionFuelProfile> byItem,
                        List<ItemTagBinding> byItemTag,
                        Map<Fluid, CombustionFuelProfile> byFluid,
                        List<FluidTagBinding> byFluidTag) {
        public State(final List<Binding> ordered, final Map<Item, CombustionFuelProfile> byItem,
                     final List<ItemTagBinding> byItemTag,
                     final Map<Fluid, CombustionFuelProfile> byFluid,
                     final List<FluidTagBinding> byFluidTag) {
            this.ordered = List.copyOf(ordered);
            this.byItem = Collections.unmodifiableMap(new LinkedHashMap<>(byItem));
            this.byItemTag = List.copyOf(byItemTag);
            this.byFluid = Collections.unmodifiableMap(new LinkedHashMap<>(byFluid));
            this.byFluidTag = List.copyOf(byFluidTag);
        }
    }

    /** 声明顺序里的一条（用于 JEI 展示；查询仍走 Map / tag 列表）。 */
    public record Binding(@Nullable ResourceLocation itemId, @Nullable TagKey<Item> itemTag,
                          @Nullable ResourceLocation fluidId, @Nullable TagKey<Fluid> fluidTag,
                          CombustionFuelProfile profile) {
    }

    // ==================== 查询 ====================

    /** 查这个物品的燃料数值（null = 不是燃料）。 */
    @Nullable
    public static CombustionFuelProfile itemProfile(@Nullable final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        final State snapshot = state;
        final CombustionFuelProfile exact = snapshot.byItem().get(stack.getItem());
        if (exact != null) {
            return exact;
        }
        for (final ItemTagBinding binding : snapshot.byItemTag()) {
            if (stack.is(binding.tag())) {
                return binding.profile();
            }
        }
        return null;
    }

    /** 查这个流体的燃料数值（null = 不是燃料）。 */
    @Nullable
    public static CombustionFuelProfile fluidProfile(@Nullable final FluidStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        final State snapshot = state;
        final CombustionFuelProfile exact = snapshot.byFluid().get(stack.getFluid());
        if (exact != null) {
            return exact;
        }
        for (final FluidTagBinding binding : snapshot.byFluidTag()) {
            if (stack.is(binding.tag())) {
                return binding.profile();
            }
        }
        return null;
    }

    /** 这个物品能不能当燃料（表未重载时放行，见类注释）。 */
    public static boolean isFuelItem(@Nullable final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return !applied || itemProfile(stack) != null;
    }

    /** 这个流体能不能当燃料（表未重载时放行，见类注释）。 */
    public static boolean isFuelFluid(@Nullable final FluidStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return !applied || fluidProfile(stack) != null;
    }

    /** 是否完成过至少一次重载。 */
    public static boolean applied() {
        return applied;
    }

    /** 重载版本号。 */
    public static long revision() {
        return revision;
    }

    /** 最近一次重载汇总。 */
    public static LoadReport lastReport() {
        return lastReport;
    }

    /** 精确物品条目数（调试 / 自检）。 */
    public static int itemCount() {
        return state.byItem().size();
    }

    /** 精确流体条目数。 */
    public static int fluidCount() {
        return state.byFluid().size();
    }

    /** 物品 tag 条目数。 */
    public static int itemTagCount() {
        return state.byItemTag().size();
    }

    /** 流体 tag 条目数。 */
    public static int fluidTagCount() {
        return state.byFluidTag().size();
    }

    /** 表里显式包含的物品（自检用）。 */
    public static List<Item> explicitItems() {
        return List.copyOf(state.byItem().keySet());
    }

    /** 表里显式包含的流体（自检用）。 */
    public static List<Fluid> explicitFluids() {
        return List.copyOf(state.byFluid().keySet());
    }

    /**
     * 展开成 JEI 展示条目（tag 条目按<b>当前注册表</b>展开）。
     * <p>只在服务端数据包同步 / 单人 JEI 注册时调用，量很小；不缓存，避免和 TagManager 的
     * 重载时序打架。</p>
     */
    public static List<CombustionDisplayEntry> displayEntries() {
        final State snapshot = state;
        final List<CombustionDisplayEntry> out = new ArrayList<>(snapshot.ordered().size());
        for (final Binding binding : snapshot.ordered()) {
            final CombustionFuelProfile profile = binding.profile();
            if (binding.itemId() != null) {
                out.add(new CombustionDisplayEntry(binding.itemId().toString(), false,
                    List.of(binding.itemId().toString()), profile.energy(), profile.amount(),
                    profile.perTick()));
            } else if (binding.itemTag() != null) {
                out.add(new CombustionDisplayEntry("#" + binding.itemTag().location(), false,
                    expandItemTag(binding.itemTag()), profile.energy(), profile.amount(),
                    profile.perTick()));
            } else if (binding.fluidId() != null) {
                out.add(new CombustionDisplayEntry(binding.fluidId().toString(), true,
                    List.of(binding.fluidId().toString()), profile.energy(), profile.amount(),
                    profile.perTick()));
            } else if (binding.fluidTag() != null) {
                out.add(new CombustionDisplayEntry("fluid#" + binding.fluidTag().location(), true,
                    expandFluidTag(binding.fluidTag()), profile.energy(), profile.amount(),
                    profile.perTick()));
            }
        }
        return out;
    }

    private static List<String> expandItemTag(final TagKey<Item> tag) {
        final Optional<HolderSet.Named<Item>> holders = BuiltInRegistries.ITEM.getTag(tag);
        if (holders.isEmpty()) {
            return List.of();
        }
        final List<String> ids = new ArrayList<>();
        for (final Holder<Item> holder : holders.get()) {
            holder.unwrapKey().ifPresent(key -> ids.add(key.location().toString()));
        }
        return ids;
    }

    private static List<String> expandFluidTag(final TagKey<Fluid> tag) {
        final Optional<HolderSet.Named<Fluid>> holders = BuiltInRegistries.FLUID.getTag(tag);
        if (holders.isEmpty()) {
            return List.of();
        }
        final List<String> ids = new ArrayList<>();
        for (final Holder<Fluid> holder : holders.get()) {
            holder.unwrapKey().ifPresent(key -> ids.add(key.location().toString()));
        }
        return ids;
    }

    // ==================== 加载 ====================

    /**
     * 数据包重载入口（由 {@link CombustionFuelDataLoader} 调用）。
     * <p>逐文件 / 逐条目容错；整体失败时<b>保留旧表</b>（宁可用上一份，也不要变出一张空表把全服机器停掉）。</p>
     */
    public static void apply(final Map<ResourceLocation, JsonElement> files, final Gson gson) {
        final long started = System.currentTimeMillis();
        final List<ResourceLocation> orderedIds = new ArrayList<>(files.keySet());
        orderedIds.sort(Comparator
            .comparing((ResourceLocation id) -> !id.getNamespace().equals(BUILTIN_NAMESPACE))
            .thenComparing(ResourceLocation::getNamespace)
            .thenComparing(ResourceLocation::getPath));

        final List<Binding> ordered = new ArrayList<>();
        final Map<Item, CombustionFuelProfile> byItem = new LinkedHashMap<>();
        final List<ItemTagBinding> byItemTag = new ArrayList<>();
        final Map<Fluid, CombustionFuelProfile> byFluid = new LinkedHashMap<>();
        final List<FluidTagBinding> byFluidTag = new ArrayList<>();
        int appliedFiles = 0;
        int skippedFiles = 0;
        int entryErrors = 0;
        int clamped = 0;

        for (final ResourceLocation fileId : orderedIds) {
            final JsonElement rootElement = files.get(fileId);
            if (rootElement == null || !rootElement.isJsonObject()) {
                skippedFiles++;
                LOGGER.warn("[rs_create_compat] 燃烧燃料表 {} 不是 JSON 对象，已跳过", fileId);
                continue;
            }
            final JsonObject root = rootElement.getAsJsonObject();
            try {
                final String modLoaded = optString(root, "mod_loaded");
                if (modLoaded != null && !modLoaded.isBlank()
                    && (ModList.get() == null || !ModList.get().isLoaded(modLoaded))) {
                    skippedFiles++;
                    continue;
                }
                if (root.has("replace") && root.get("replace").isJsonPrimitive()
                    && root.get("replace").getAsBoolean()) {
                    ordered.clear();
                    byItem.clear();
                    byItemTag.clear();
                    byFluid.clear();
                    byFluidTag.clear();
                }
                if (root.has("remove") && root.get("remove").isJsonArray()) {
                    for (final JsonElement removeElement : root.getAsJsonArray("remove")) {
                        if (removeElement.isJsonPrimitive()) {
                            removeKey(removeElement.getAsString(), ordered, byItem, byItemTag,
                                byFluid, byFluidTag);
                        }
                    }
                }
                if (root.has("entries") && root.get("entries").isJsonArray()) {
                    for (final JsonElement entryElement : root.getAsJsonArray("entries")) {
                        final ParseResult result = parseEntry(entryElement, ordered, byItem,
                            byItemTag, byFluid, byFluidTag);
                        if (result == ParseResult.ERROR) {
                            entryErrors++;
                        } else if (result == ParseResult.CLAMPED) {
                            clamped++;
                        }
                    }
                }
                appliedFiles++;
            } catch (final RuntimeException exception) {
                skippedFiles++;
                LOGGER.warn("[rs_create_compat] 燃烧燃料表 {} 解析失败，整份跳过", fileId, exception);
            }
        }

        state = new State(ordered, byItem, byItemTag, byFluid, byFluidTag);
        applied = true;
        revision++;
        lastReport = new LoadReport(orderedIds.size(), appliedFiles, skippedFiles, entryErrors,
            clamped, System.currentTimeMillis() - started);
        final LoadReport report = lastReport;
        LOGGER.info("[rs_create_compat] 燃烧燃料表就绪：文件 {}（生效 {} / 跳过 {}），条目 item={} fluid={} "
                + "itemTag={} fluidTag={}，条目错误 {}，数值裁剪 {}，耗时 {}ms",
            report.files(), report.applied(), report.skipped(), byItem.size(), byFluid.size(),
            byItemTag.size(), byFluidTag.size(), report.entryErrors(), report.clamped(),
            report.elapsedMs());
    }

    /** 清空表（单元测试 / 自检用；正常游戏流程不会调用）。 */
    public static void resetForTests() {
        state = EMPTY;
        applied = false;
        revision = 0L;
    }

    // ==================== 内部解析 ====================

    private enum ParseResult {
        OK, CLAMPED, ERROR
    }

    private static ParseResult parseEntry(final JsonElement element, final List<Binding> ordered,
                                  final Map<Item, CombustionFuelProfile> byItem,
                                  final List<ItemTagBinding> byItemTag,
                                  final Map<Fluid, CombustionFuelProfile> byFluid,
                                  final List<FluidTagBinding> byFluidTag) {
        if (!element.isJsonObject()) {
            return ParseResult.ERROR;
        }
        final JsonObject entry = element.getAsJsonObject();
        final String itemId = optString(entry, "item");
        final String itemTag = optString(entry, "tag");
        final String fluidId = optString(entry, "fluid");
        final String fluidTag = optString(entry, "fluid_tag");
        final int kinds = (itemId != null ? 1 : 0) + (itemTag != null ? 1 : 0)
            + (fluidId != null ? 1 : 0) + (fluidTag != null ? 1 : 0);
        if (kinds != 1) {
            return ParseResult.ERROR;
        }
        final int declaredEnergy = optInt(entry, "energy", Integer.MIN_VALUE);
        if (declaredEnergy == Integer.MIN_VALUE || declaredEnergy <= 0) {
            return ParseResult.ERROR;
        }
        final int rawPerTick = optInt(entry, "per_tick", 1);
        final int perTick = Math.max(1, Math.min(CombustionGeneratorSpec.MAX_PER_TICK, rawPerTick));
        final int energy = (int) Math.min(CombustionGeneratorSpec.MAX_ENERGY_PER_UNIT, declaredEnergy);
        final boolean clamped = perTick != rawPerTick || energy != declaredEnergy;

        if (itemId != null) {
            final ResourceLocation id = ResourceLocation.tryParse(itemId);
            final Item item = id == null ? null : BuiltInRegistries.ITEM.getOptional(id).orElse(null);
            if (item == null) {
                LOGGER.warn("[rs_create_compat] 燃烧燃料表：不存在的物品 {}，已跳过", itemId);
                return ParseResult.ERROR;
            }
            final CombustionFuelProfile profile = new CombustionFuelProfile(energy, 1, perTick, false);
            byItem.put(item, profile);
            replaceOrderedItem(ordered, item, profile);
            return clamped ? ParseResult.CLAMPED : ParseResult.OK;
        }
        if (itemTag != null) {
            final ResourceLocation id = parseTagId(itemTag);
            if (id == null) {
                return ParseResult.ERROR;
            }
            final TagKey<Item> tag = TagKey.create(Registries.ITEM, id);
            final CombustionFuelProfile profile = new CombustionFuelProfile(energy, 1, perTick, false);
            byItemTag.add(new ItemTagBinding(tag, profile));
            ordered.add(new Binding(null, tag, null, null, profile));
            return clamped ? ParseResult.CLAMPED : ParseResult.OK;
        }
        final int rawAmount = optInt(entry, "amount", Integer.MIN_VALUE);
        if (rawAmount == Integer.MIN_VALUE || rawAmount <= 0) {
            return ParseResult.ERROR;
        }
        final int amount = Math.max(1, rawAmount);
        if (fluidId != null) {
            final ResourceLocation id = ResourceLocation.tryParse(fluidId);
            final Fluid fluid = id == null ? null : BuiltInRegistries.FLUID.getOptional(id).orElse(null);
            if (fluid == null) {
                LOGGER.warn("[rs_create_compat] 燃烧燃料表：不存在的流体 {}，已跳过", fluidId);
                return ParseResult.ERROR;
            }
            final CombustionFuelProfile profile =
                new CombustionFuelProfile(energy, amount, perTick, true);
            byFluid.put(fluid, profile);
            replaceOrderedFluid(ordered, fluid, profile);
            return clamped || amount != rawAmount ? ParseResult.CLAMPED : ParseResult.OK;
        }
        final ResourceLocation id = parseTagId(fluidTag);
        if (id == null) {
            return ParseResult.ERROR;
        }
        final TagKey<Fluid> tag = TagKey.create(Registries.FLUID, id);
        final CombustionFuelProfile profile = new CombustionFuelProfile(energy, amount, perTick, true);
        byFluidTag.add(new FluidTagBinding(tag, profile));
        ordered.add(new Binding(null, null, null, tag, profile));
        return clamped ? ParseResult.CLAMPED : ParseResult.OK;
    }

    private static void replaceOrderedItem(final List<Binding> ordered, final Item item,
                                           final CombustionFuelProfile profile) {
        final ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        for (final Binding binding : ordered) {
            if (id.equals(binding.itemId())) {
                ordered.remove(binding);
                break;
            }
        }
        ordered.add(new Binding(id, null, null, null, profile));
    }

    private static void replaceOrderedFluid(final List<Binding> ordered, final Fluid fluid,
                                            final CombustionFuelProfile profile) {
        final ResourceLocation id = BuiltInRegistries.FLUID.getKey(fluid);
        for (final Binding binding : ordered) {
            if (id.equals(binding.fluidId())) {
                ordered.remove(binding);
                break;
            }
        }
        ordered.add(new Binding(null, null, id, null, profile));
    }

    private static void removeKey(final String raw, final List<Binding> ordered,
                                  final Map<Item, CombustionFuelProfile> byItem,
                                  final List<ItemTagBinding> byItemTag,
                                  final Map<Fluid, CombustionFuelProfile> byFluid,
                                  final List<FluidTagBinding> byFluidTag) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        if (raw.startsWith("fluid#")) {
            final ResourceLocation id = parseTagId(raw.substring("fluid#".length()));
            if (id != null) {
                byFluidTag.removeIf(binding -> binding.tag().location().equals(id));
                ordered.removeIf(binding -> binding.fluidTag() != null
                    && binding.fluidTag().location().equals(id));
            }
            return;
        }
        if (raw.startsWith("fluid:")) {
            final ResourceLocation id = ResourceLocation.tryParse(raw.substring("fluid:".length()));
            final Fluid fluid = id == null ? null : BuiltInRegistries.FLUID.getOptional(id).orElse(null);
            if (fluid != null) {
                byFluid.remove(fluid);
                ordered.removeIf(binding -> id.equals(binding.fluidId()));
            }
            return;
        }
        if (raw.startsWith("#")) {
            final ResourceLocation id = parseTagId(raw.substring(1));
            if (id != null) {
                byItemTag.removeIf(binding -> binding.tag().location().equals(id));
                ordered.removeIf(binding -> binding.itemTag() != null
                    && binding.itemTag().location().equals(id));
            }
            return;
        }
        final ResourceLocation id = ResourceLocation.tryParse(raw);
        final Item item = id == null ? null : BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        if (item != null) {
            byItem.remove(item);
            ordered.removeIf(binding -> id.equals(binding.itemId()));
        }
    }

    private static ResourceLocation parseTagId(final String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        final String text = raw.startsWith("#") ? raw.substring(1) : raw;
        // 省略命名空间时按 minecraft 处理（与 MC 的 tag 语法一致）
        return text.indexOf(':') < 0
            ? ResourceLocation.tryParse("minecraft:" + text)
            : ResourceLocation.tryParse(text);
    }

    private static String optString(final JsonObject object, final String key) {
        if (!object.has(key) || object.get(key).isJsonNull()) {
            return null;
        }
        try {
            return object.get(key).getAsString();
        } catch (final RuntimeException ignored) {
            return null;
        }
    }

    private static int optInt(final JsonObject object, final String key, final int fallback) {
        if (!object.has(key) || object.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return object.get(key).getAsInt();
        } catch (final RuntimeException ignored) {
            return fallback;
        }
    }

}
