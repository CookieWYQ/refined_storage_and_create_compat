package cretae.cookiewyq.rs_create_compat.support;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.mojang.logging.LogUtils;
import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import org.slf4j.Logger;

import java.util.Map;

/**
 * 燃烧燃料表的数据包加载器：扫描 {@code data/<namespace>/combustion_fuel/*.json} 并喂给
 * {@link CombustionFuelTable#apply}。
 *
 * <p>与 {@link DecompositionDataLoader} 同一套机制（{@link SimpleJsonResourceReloadListener} +
 * {@code AddReloadListenerEvent} = 只有服务端会跑）；区别只在目录名与表实现。
 * 解析容错全部在 {@link CombustionFuelTable#apply} 内逐条 try/catch，这里只兜底
 * 「绝不让一次重载因为本模组而中断」。</p>
 */
@EventBusSubscriber(modid = RS_Create_Compat.MODID)
public final class CombustionFuelDataLoader extends SimpleJsonResourceReloadListener {
    /** 数据包目录名（固定：{@code data/<ns>/combustion_fuel/*.json}）。 */
    public static final String DIRECTORY = "combustion_fuel";

    /** 宽松 Gson：允许 NaN / 尾逗号等手写 JSON 常见笔误。 */
    private static final Gson GSON = new GsonBuilder().setLenient().create();
    private static final Logger LOGGER = LogUtils.getLogger();
    /** 唯一实例（监听器无状态）。 */
    private static final CombustionFuelDataLoader INSTANCE = new CombustionFuelDataLoader();

    private CombustionFuelDataLoader() {
        super(GSON, DIRECTORY);
    }

    /** 把本监听器挂进「服务端数据重载」流程（每次 {@code /reload} 与开服都会跑一遍）。 */
    @SubscribeEvent
    public static void onAddReloadListeners(final AddReloadListenerEvent event) {
        event.addListener(INSTANCE);
    }

    @Override
    protected void apply(final Map<ResourceLocation, JsonElement> files,
                         final ResourceManager resourceManager,
                         final ProfilerFiller profiler) {
        try {
            CombustionFuelTable.apply(files, GSON);
        } catch (final RuntimeException exception) {
            // 兜底：保留旧表不动（宁可用上一份，也不要变出一张空表把全服机器停掉）。
            LOGGER.error("[rs_create_compat] 燃烧燃料表重载失败，保留上一份数据", exception);
        }
    }
}
