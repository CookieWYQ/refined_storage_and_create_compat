package cretae.cookiewyq.rs_create_compat.support;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 一条「JEI 展示用的燃料条目」：把 {@link CombustionFuelTable} 里的数据展开成
 * 「注册 id 字符串 + 数值」的形状，专门给 JEI 分类页与网络传输用。
 *
 * <p>与 {@link DecompositionDisplayEntry} 同一套理由：{@code Item} / {@code Fluid} 是注册表对象，
 * 不能直接过网；先摊平成字符串，网络层与解析层彻底解耦。tag 条目在<b>服务端同步那一刻</b>
 * 展开成整组 id（与 JEI 的 tag 轮播同源）。</p>
 *
 * <p>本类必须保持纯数据（只有 String / int / boolean），{@code support/} 包禁止客户端类型。</p>
 *
 * @param key      唯一键：精确条目 = 注册 id；tag 条目 = {@code #tag id}（物品）或 {@code fluid#tag id}（流体）
 * @param fluid    true = 流体燃料；false = 固体燃料
 * @param ids      适用的注册 id 列表（tag 条目 = 服务端展开结果；可为空 = tag 里没有可解析项）
 * @param energy   一份燃料的发电量（FE，数据包原值）
 * @param amount   一份燃料的量（固体 1；流体 = mB）
 * @param perTick  每 tick 消耗几份
 */
public record CombustionDisplayEntry(String key, boolean fluid, List<String> ids,
                                     int energy, int amount, int perTick) {
    public CombustionDisplayEntry {
        key = key == null ? "" : key;
        ids = ids == null || ids.isEmpty() ? List.of() : List.copyOf(nonNull(ids));
        energy = Math.max(1, energy);
        amount = Math.max(1, amount);
        perTick = Math.max(1, perTick);
    }

    private static <T> List<T> nonNull(final List<T> source) {
        final List<T> copy = new ArrayList<>(source.size());
        for (final T element : source) {
            if (element != null) {
                copy.add(element);
            }
        }
        return copy;
    }

    /** 一个 tick 的发电量（FE/t）。 */
    public long energyPerTick() {
        return (long) energy * (long) perTick;
    }

    /** 是不是 tag 条目。 */
    public boolean isTag() {
        return key.startsWith("#") || key.startsWith("fluid#");
    }

    /** 展示用的「每 tick 消耗量」文案（固体 = 个，流体 = mB）。 */
    public String perTickText() {
        return (long) amount * perTick + (fluid ? " mB" : "");
    }

    /** 防御：id 里不该出现空串（空串只可能来自坏数据包）。 */
    public static boolean validId(final String id) {
        return id != null && !id.isEmpty() && Objects.equals(id, id.trim());
    }
}
