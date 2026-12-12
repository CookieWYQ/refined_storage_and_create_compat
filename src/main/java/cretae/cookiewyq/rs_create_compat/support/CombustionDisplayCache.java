package cretae.cookiewyq.rs_create_compat.support;

import java.util.List;

/**
 * 客户端只读镜像：服务端下发的「JEI 展示用燃烧燃料条目」（见 {@link CombustionDisplayEntry}）。
 *
 * <p>与 {@link DecompositionDisplayCache} 同一套理由与降级策略：燃料表由数据包驱动、
 * 加载器只在服务端跑；专用服务器上客户端本机表为空，JEI 会静默变空页。服务端在
 * {@code OnDatapackSyncEvent}（进服 + {@code /reload}）下发整表，客户端落到这里。</p>
 *
 * <p>从未收到过镜像时退回 {@link CombustionFuelTable#displayEntries()}：
 * 单人游戏 / 局域网主机上两端同 JVM，本机表就是权威数据；JEI 也可能在镜像到达之前就建好列表。</p>
 */
public final class CombustionDisplayCache {
    /** 服务端下发过的镜像（不可变；永不为 null）。 */
    private static volatile List<CombustionDisplayEntry> synced = List.of();
    /** 是否至少收到过一次镜像（false = 退回本机表）。 */
    private static volatile boolean received;

    private CombustionDisplayCache() {
    }

    /** 收下一份服务端镜像（空列表也是合法结果 —— 「服务端表是空的」要如实反映）。 */
    public static void accept(final List<CombustionDisplayEntry> entries) {
        synced = entries == null || entries.isEmpty() ? List.of() : List.copyOf(entries);
        received = true;
    }

    /** 丢弃镜像（下次进服会重新取）。 */
    public static void clear() {
        synced = List.of();
        received = false;
    }

    /** 是否已收到过服务端镜像（调试 / 自检）。 */
    public static boolean received() {
        return received;
    }

    /** 当前应该展示的条目：优先服务端镜像，没有镜像时退回本机表。 */
    public static List<CombustionDisplayEntry> entries() {
        if (received) {
            return synced;
        }
        return CombustionFuelTable.displayEntries();
    }
}
