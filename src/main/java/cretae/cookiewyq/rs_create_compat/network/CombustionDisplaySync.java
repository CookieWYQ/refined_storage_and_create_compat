package cretae.cookiewyq.rs_create_compat.network;

import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import cretae.cookiewyq.rs_create_compat.support.CombustionDisplayEntry;
import cretae.cookiewyq.rs_create_compat.support.CombustionFuelTable;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.List;

/**
 * 服务端：把「燃烧燃料表」展开成 JEI 展示条目，在数据包同步时推给客户端
 * （{@link SyncCombustionDisplayPacket}）。
 *
 * <p>时机与 {@link DecompositionDisplaySync} 完全相同：{@link OnDatapackSyncEvent} 在
 * <b>进服</b>（只含该玩家）与 {@code /reload} / 开服（全体在线玩家）时触发，是「数据包已加载完、
 * 该把派生数据同步给玩家」的唯一时机。空表也照发（客户端据此清掉旧镜像）。</p>
 */
@EventBusSubscriber(modid = RS_Create_Compat.MODID)
public final class CombustionDisplaySync {
    private CombustionDisplaySync() {
    }

    /** 数据包已加载（进服 / {@code /reload}）→ 把当前表展开后推给相关玩家。 */
    @SubscribeEvent
    public static void onDatapackSync(final OnDatapackSyncEvent event) {
        final List<CombustionDisplayEntry> entries = CombustionFuelTable.displayEntries();
        final SyncCombustionDisplayPacket packet = new SyncCombustionDisplayPacket(entries);
        event.getRelevantPlayers().forEach(player -> PacketDistributor.sendToPlayer(player, packet));
    }
}
