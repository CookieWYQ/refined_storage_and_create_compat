package cretae.cookiewyq.rs_create_compat.network;

import com.refinedmods.refinedstorage.api.network.energy.EnergyProvider;
import com.refinedmods.refinedstorage.api.network.impl.node.AbstractNetworkNode;
import cretae.cookiewyq.rs_create_compat.block.entity.CombustionGeneratorBlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * 燃烧发电机的 RS 网络节点：把自己当成网络能量池里的一个 {@link EnergyProvider}（<b>发电方</b>）。
 *
 * <p>与 {@link DecompositionGeneratorNetworkNode} 逐字同口径：只报「本块」的存量 / 容量
 * （网络会把所有 provider 求和，报整张网会重复计数）；不消耗网络能量；每 tick 的机器逻辑
 * 由方块实体承担（没接网络也照常发电）。</p>
 */
public class CombustionGeneratorNetworkNode extends AbstractNetworkNode implements EnergyProvider {
    @Nullable
    private CombustionGeneratorBlockEntity blockEntity;

    /** 由方块实体构造期绑定（唯一的反向引用）。 */
    public void setBlockEntity(final CombustionGeneratorBlockEntity blockEntity) {
        this.blockEntity = blockEntity;
    }

    @Nullable
    public CombustionGeneratorBlockEntity getBlockEntity() {
        return blockEntity;
    }

    @Override
    public long getStored() {
        return blockEntity == null ? 0L : blockEntity.getEnergyStored();
    }

    @Override
    public long getCapacity() {
        return blockEntity == null ? 0L : blockEntity.getEnergyCapacity();
    }

    /** 网络耗能时从本机缓存扣电；区块卸载 / 客户端侧返回 0（绝不写别人的世界）。 */
    @Override
    public long extract(final long amount) {
        if (blockEntity == null || amount <= 0L) {
            return 0L;
        }
        return blockEntity.extractForNetwork(amount);
    }

    @Override
    public long getEnergyUsage() {
        // 发电机不耗电：它只输出。
        return 0L;
    }

    @Override
    public void doWork() {
        // 不调用父类：本节点不是「消费者」，没有固定能耗要扣。
        if (blockEntity == null) {
            return;
        }
        blockEntity.serverTick();
    }
}
