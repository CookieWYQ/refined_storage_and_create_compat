package cretae.cookiewyq.rs_create_compat.block;

import com.refinedmods.refinedstorage.common.support.network.NetworkNodeBlockEntityTicker;
import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import cretae.cookiewyq.rs_create_compat.block.entity.CombustionGeneratorBlockEntity;
import cretae.cookiewyq.rs_create_compat.support.BlockContentReleaser;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidUtil;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 「燃烧发电机」方块：接入 RS 网络、右键打开界面。
 *
 * <ul>
 *     <li>{@link ModBlockStateProperties#ACTIVE}：<b>本 tick 真的烧掉了燃料</b>时亮
 *     （idle / active 两张贴图，由 {@link CombustionGeneratorBlockEntity#isWorking()} 决定）；</li>
 *     <li>方块实体 ticker 用 RS 的 {@link NetworkNodeBlockEntityTicker}（与其它机器同一套）；</li>
 *     <li>被拆时按 {@link BlockContentReleaser} 结算 <b>16 格固体燃料 + 1 罐流体燃料 + 能量缓存</b>
 *     （回网 / 爆出 / 存进方块物品三档），<b>不丢</b>；{@link #getDrops} 与它配套。</li>
 * </ul>
 */
public class CombustionGeneratorBlock extends Block implements EntityBlock {
    private static final BlockEntityTicker<CombustionGeneratorBlockEntity> TICKER =
        new NetworkNodeBlockEntityTicker<>(
            () -> RS_Create_Compat.COMBUSTION_GENERATOR_BLOCK_ENTITY.get(),
            ModBlockStateProperties.ACTIVE);

    public CombustionGeneratorBlock(final Properties properties) {
        super(properties);
        // 默认未工作：使用 idle 贴图（没有这一行 = 缺 active 属性变体 ⇒ 紫黑方块）
        registerDefaultState(defaultBlockState().setValue(ModBlockStateProperties.ACTIVE, false));
    }

    @Override
    protected void createBlockStateDefinition(final StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(ModBlockStateProperties.ACTIVE);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(final BlockPos pos, final BlockState state) {
        return new CombustionGeneratorBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(final Level level,
                                                                  final BlockState state,
                                                                  final BlockEntityType<T> type) {
        // 只在服务端 tick：客户端不需要跑机器逻辑（数据和状态位都由菜单/方块状态同步）
        if (level.isClientSide()) {
            return null;
        }
        return (BlockEntityTicker<T>) TICKER;
    }

    /**
     * 手持桶 / 流体容器右键：把流体倒进燃料罐（或从罐里装出来）。
     *
     * <p>只接管「FluidUtil 真的完成了交互」的情况；水 / 牛奶等不在燃料表里的流体由罐的
     * validator 拒绝（{@code fill} 返回 0 ⇒ FluidUtil 返回 false ⇒ 继续走原版交互）。
     * 没有这一条，玩家只能用管道往罐里灌燃料 —— 与「输入流体就能发电」的用户口径不符。</p>
     */
    @Override
    protected ItemInteractionResult useItemOn(final ItemStack stack,
                                              final BlockState state,
                                              final Level level,
                                              final BlockPos pos,
                                              final Player player,
                                              final InteractionHand hand,
                                              final BlockHitResult hitResult) {
        if (!stack.isEmpty()
            && level.getBlockEntity(pos) instanceof CombustionGeneratorBlockEntity generator
            && FluidUtil.interactWithFluidHandler(player, hand, generator.getFluidHandler())) {
            return ItemInteractionResult.sidedSuccess(level.isClientSide());
        }
        return super.useItemOn(stack, state, level, pos, player, hand, hitResult);
    }

    @Override
    protected InteractionResult useWithoutItem(final BlockState state,
                                               final Level level,
                                               final BlockPos pos,
                                               final Player player,
                                               final BlockHitResult hitResult) {
        if (!level.isClientSide()) {
            player.openMenu(state.getMenuProvider(level, pos), pos);
        }
        return InteractionResult.sidedSuccess(level.isClientSide());
    }

    /**
     * 被破坏时结算 <b>16 格固体燃料</b>与 <b>流体罐</b>（三档口径见 {@link BlockContentReleaser}）。
     * <p>流体永远不「喷一地」：能回网就回网，否则整份存进方块物品 NBT（见该类的流体硬规则）。</p>
     */
    @Override
    public void onRemove(final BlockState state,
                         final Level level,
                         final BlockPos pos,
                         final BlockState newState,
                         final boolean movedByPiston) {
        if (!state.is(newState.getBlock())
            && level.getBlockEntity(pos) instanceof CombustionGeneratorBlockEntity generator) {
            BlockContentReleaser.release(level, pos, generator,
                new ItemStack(RS_Create_Compat.COMBUSTION_GENERATOR_ITEM.get()),
                new BlockContentReleaser.Host() {
                    @Override
                    public void collectItems(final List<ItemStack> out) {
                        BlockContentReleaser.collectHandler(generator.getInventory(), out);
                    }

                    @Override
                    public void collectPatterns(final List<ItemStack> out) {
                        // 本方块不含样板
                    }

                    @Override
                    public void collectFluids(final List<FluidStack> out) {
                        generator.drainTankInto(out);
                    }

                    @Override
                    public List<FluidStack> receiveFluids(final List<FluidStack> stacks) {
                        return generator.receiveFluidsBack(stacks);
                    }
                });
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    /** 需要「存方块」时抑制原版掉落，改由 {@link BlockContentReleaser#release} 补掉带 NBT 的方块物品。 */
    @Override
    public List<ItemStack> getDrops(final BlockState state, final LootParams.Builder params) {
        final BlockEntity blockEntity = params.getOptionalParameter(LootContextParams.BLOCK_ENTITY);
        return BlockContentReleaser.filterLoot(params.getLevel(), blockEntity,
            new java.util.ArrayList<>(super.getDrops(state, params)));
    }

    @Nullable
    @Override
    protected MenuProvider getMenuProvider(final BlockState state,
                                           final Level level,
                                           final BlockPos pos) {
        final BlockEntity blockEntity = level.getBlockEntity(pos);
        if (!(blockEntity instanceof CombustionGeneratorBlockEntity generator)) {
            return null;
        }
        return new SimpleMenuProvider(
            (id, inventory, player) -> cretae.cookiewyq.rs_create_compat.menu.CombustionGeneratorMenu.create(
                id, inventory, generator
            ),
            Component.translatable("block.rs_create_compat.combustion_generator")
        );
    }
}
