package cretae.cookiewyq.rs_create_compat.support;

import com.refinedmods.refinedstorage.api.autocrafting.Pattern;
import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * <b>「RS 样板对象 → 本模组的序列装配配方 id」索引</b>（第 144 轮 A 项修复的数据来源）。
 *
 * <h2>为什么需要它（父订单 / 子样板场景）</h2>
 * <p>当本模组的序列装配件被当作<b>其它配方的原料</b>时，RS 的 {@code CraftingTree} 会把本模组的
 * EXTERNAL 样板选为<b>子样板</b>，并把它每轮的输入 {@code accept} 给执行器、drain 进网络。
 * 此时任务的<b>根产物</b>是上层物品，而本仓「有人为本产线下单」的旧判据
 * （{@code SequenceExecutionChamberBlockEntity#hasGoalTask()}）只看任务根产物 ⇒ 判成「无单」
 * ⇒ 整条产线不开工，父任务永远停在 RUNNING。</p>
 *
 * <p>修复需要两样东西：① RS 任务里「哪一个外部样板是本模组的」（{@code Pattern} 对象 → 配方 id）；
 * ② 该样板级的进度（计划迭代数 / 已收迭代数，由 {@code RsccTaskDeliveredMixin} 镜像）。
 * ① 由本索引提供：序列装配样板库（{@code SequenceAssemblyExecutorBlockEntity}）在把总样板注册进
 * 网络时，把 {@code pattern.id()} 与总样板里记录的配方 id 登记进来；执行仓据此就能把「子样板进度」
 * 归属到自己的配方。</p>
 *
 * <h2>口径：键必须是 {@code Pattern#id()}，不是样板物品的 {@code getId(stack)}</h2>
 * <p>{@code RefinedStorageApi#getPattern(stack, level)} 内部会缓存每个样板物品 id 对应的
 * {@code Pattern}，而 {@code PatternBuilder#build()} 生成的是<b>随机 UUID</b>；任务里用的正是这个
 * 网络注册对象。因此索引必须用 {@code Pattern#id()}（否则与任务里的 id 对不上）；
 * 同一份样板在 RS 的缓存里是同一个对象，所以库注册时拿到的 id 就是任务里的 id。</p>
 *
 * <h2>生命周期与边界</h2>
 * <ul>
 *     <li><b>只增不删的误判是安全的</b>：样板被移出网络后仍可能留在索引里，但执行仓只在
 *     「当前活着的 RS 任务」里查进度（见 {@code childOrderRemainingForRecipe}），
 *     因此残留条目不会被当成订单。</li>
 *     <li><b>服务端启停清理</b>：Pattern 的随机 id 每次进服 / 读档都会重新生成，因此
 *     {@link ServerStoppedEvent} 时整表清空，避免跨存档累积。</li>
 *     <li><b>只读、绝不改 RS / 世界</b>：本类只存两个字符串级别的映射，不碰任务、不碰资源。</li>
 * </ul>
 */
@EventBusSubscriber(modid = RS_Create_Compat.MODID)
public final class AssemblyPatternIndex {
    /**
     * 索引软上限：正常一个存档只有「样板库数量 × 54」量级（几十到几百），
     * 超过上限只会清空整表（极端刷样板场景的安全阀；清空后样板库下一次
     * {@code refreshPatterns} / 槽位变更会重新登记，功能自动恢复，绝不崩）。
     */
    private static final int LIMIT = 16384;

    /** {@code Pattern#id()} → 本模组的序列装配配方 id（{@code ResourceLocation} 字符串）。 */
    private static final Map<UUID, String> PATTERN_RECIPE = new ConcurrentHashMap<>();

    private AssemblyPatternIndex() {
    }

    /** 登记一条「样板对象 → 配方」映射（由样板库在注册 / 刷新总样板时调用；幂等）。 */
    public static void register(@Nullable final Pattern pattern, @Nullable final String recipeId) {
        if (pattern == null || pattern.id() == null || recipeId == null || recipeId.isEmpty()) {
            return;
        }
        if (PATTERN_RECIPE.size() >= LIMIT) {
            // 安全阀：极端情况下清空整表（下一次样板库刷新会重建）；
            // 绝不因为「表满」就把新样板静默丢掉 —— 清空后至少新的一批一定能登记成功。
            PATTERN_RECIPE.clear();
        }
        PATTERN_RECIPE.put(pattern.id(), recipeId);
    }

    /** 只读：这条配方对应的全部已登记样板对象 id（找不到返回空集，绝不返回 null）。 */
    public static Set<UUID> patternIdsOf(@Nullable final String recipeId) {
        if (recipeId == null || recipeId.isEmpty() || PATTERN_RECIPE.isEmpty()) {
            return Set.of();
        }
        final Set<UUID> result = new LinkedHashSet<>();
        for (final Map.Entry<UUID, String> entry : PATTERN_RECIPE.entrySet()) {
            if (recipeId.equals(entry.getValue())) {
                result.add(entry.getKey());
            }
        }
        return result;
    }

    /** 只读：这个样板对象是不是本模组装配样板（用于缩小任务进度镜像的写入范围）。 */
    public static boolean isRegistered(@Nullable final UUID patternId) {
        return patternId != null && PATTERN_RECIPE.containsKey(patternId);
    }

    /** 服务端停止：Pattern 的随机 id 与本次进程绑定，整表作废（避免跨存档累积）。 */
    @SubscribeEvent
    public static void onServerStopped(final ServerStoppedEvent event) {
        PATTERN_RECIPE.clear();
    }
}
