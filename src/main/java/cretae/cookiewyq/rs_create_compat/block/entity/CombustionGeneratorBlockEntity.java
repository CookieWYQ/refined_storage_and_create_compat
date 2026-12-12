package cretae.cookiewyq.rs_create_compat.block.entity;

import com.mojang.logging.LogUtils;
import com.refinedmods.refinedstorage.common.support.network.AbstractBaseNetworkNodeContainerBlockEntity;
import com.refinedmods.refinedstorage.neoforge.api.RefinedStorageNeoForgeApi;
import cretae.cookiewyq.rs_create_compat.Config;
import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import cretae.cookiewyq.rs_create_compat.network.CombustionGeneratorNetworkNode;
import cretae.cookiewyq.rs_create_compat.support.CombustionFuelProfile;
import cretae.cookiewyq.rs_create_compat.support.CombustionFuelTable;
import cretae.cookiewyq.rs_create_compat.support.CombustionGeneratorSpec;
import cretae.cookiewyq.rs_create_compat.support.SafeChunkRead;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.energy.EnergyStorage;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
import net.neoforged.neoforge.items.ItemStackHandler;
import org.slf4j.Logger;

import java.util.List;

/**
 * 「燃烧发电机」方块实体（第 145 轮新增，第 146 轮扩容重平衡）：<b>固体燃料 16 格 + 流体燃料罐 + 只输出能量缓存</b>。
 *
 * <h2>「立刻消耗」的精确语义</h2>
 * <ul>
 *     <li>每个 tick 先看缓存剩余空间；<b>没有空间就一份燃料都不扣</b>（绝不「电丢了还吃燃料」）；</li>
 *     <li>有空间时，在<b>所有此刻可用</b>的燃料（16 格固体 + 罐里流体）里挑一份
 *     <b>每 tick 发电量最高</b>的（{@link CombustionFuelProfile#energyPerTick()}），找到就<b>立刻</b>扣
 *     {@code perTick} 份、<b>立刻</b>把 {@code 份数 × energy} 写进缓存；FE/t 相同时按环形游标轮转，
 *     不会永远只烧第一格；</li>
 *     <li>缓存剩余空间只够低热燃料时，<b>宁可烧低热的也不空转</b>；一份都装不下才暂停
 *     （{@link #FLAG_BUFFER_FULL}）；</li>
 *     <li>同一种燃料如果缓存只装得下半份，就<b>只消耗装得下的份数</b>（不浪费、也不卡死）。</li>
 * </ul>
 * <p>因此本机没有「燃烧进度」这个概念：燃料到位的下一 tick 就已经变成电。这与降解室发电机
 * （熔炉式进度条）是两种机器，用户第 145 轮明确要求「一旦有的话就立刻消耗」。</p>
 *
 * <h2>库存：什么都收，只烧认得的</h2>
 * <p>16 格固体燃料格（4 × 4）<b>不限制放入的物品</b>：玩家 / 漏斗 / 管道可以放进任何物品、
 * 也可以随时抽出（{@code ItemStackHandler} 的插入 / 抽取都完整暴露给 {@code Capabilities.ItemHandler.BLOCK}）；
 * 机器只会消耗数据包燃料表里认得的那些，不认得的物品原样留着。流体罐同理：燃料表认得的流体可以进 / 出，
 * 不认得的流体被安全拒绝（单流体罐，乱灌会把真正的燃料堵在外面）。</p>
 *
 * <h2>能量：只出不进，三条输出路径同一份账</h2>
 * <p>与 {@code DecompositionGeneratorBlockEntity} 逐字同口径：本机缓存只由燃料产生；
 * RS 网络节点 {@code implements EnergyProvider}；相邻六面按
 * {@link Config#combustionGeneratorPushPerTick} 推送；落盘只「设值」不走 {@code receiveEnergy}。</p>
 *
 * <h2>燃料表是数据包驱动的</h2>
 * <p>固体 / 流体的 {@code energy / amount / per_tick} 全部来自
 * {@code data/<namespace>/combustion_fuel/*.json}（见 {@link CombustionFuelTable}）。
 * 数据包重载后：槽里现有的「不再合法」燃料<b>原地保留</b>（不弹出、不销毁），只是不会被烧；
 * 罐里的旧流体同理。正在烧的那一份不受影响（tick 是即时的，没有跨重载的中间态）。</p>
 */
public class CombustionGeneratorBlockEntity
    extends AbstractBaseNetworkNodeContainerBlockEntity<CombustionGeneratorNetworkNode> {
    private static final Logger LOGGER = LogUtils.getLogger();

    // ==================== 数据槽（客户端界面唯一数据来源） ====================

    /**
     * 数据槽数量（必须与 {@code CombustionGeneratorMenu.DATA_SLOT_COUNT} 一致）。
     *
     * <p><b>为什么大数值要拆成 low/high 两个槽</b>：原版 {@code ContainerData} 的网络同步走
     * {@code ClientboundContainerSetDataPacket}，它把值写成 <b>short</b>（16 位有符号）。
     * 本机缓存上限默认 50,000,000 FE，直接放一个槽会在客户端被截断成任意负数 —— 界面读数就全错。
     * 因此所有可能超过 32767 的值（存量 / 容量 / 罐量 / 单次发电 …）都拆成低 16 位 + 高 16 位两个槽，
     * 由 {@code CombustionGeneratorMenu} 的读取器合并。0..65535 的低位经 short 传输后
     * 再 {@code & 0xFFFF} 还原，负数也不会丢信息。</p>
     */
    public static final int DATA_SLOT_COUNT = 26;

    /** 数据槽 5 的位：缓存满（有燃料但装不下，暂停消耗）。 */
    public static final int FLAG_BUFFER_FULL = 1;
    /** 数据槽 5 的位：本 tick 真的烧掉了一份燃料。 */
    public static final int FLAG_WORKING = 1 << 1;
    /** 数据槽 5 的位：已接进 RS 网络。 */
    public static final int FLAG_NETWORK = 1 << 2;
    /** 数据槽 5 的位：机器里有可用燃料（固体或流体）。 */
    public static final int FLAG_FUEL_PRESENT = 1 << 3;

    /** 燃料种类：没有。 */
    public static final int FUEL_KIND_NONE = 0;
    /** 燃料种类：固体物品。 */
    public static final int FUEL_KIND_ITEM = 1;
    /** 燃料种类：流体。 */
    public static final int FUEL_KIND_FLUID = 2;

    // ==================== NBT 键 ====================

    /** 16 格固体燃料库存。 */
    public static final String TAG_INVENTORY = "Inventory";
    /** 流体燃料罐。 */
    public static final String TAG_TANK = "Tank";
    /** 本机缓存电量。 */
    public static final String TAG_ENERGY = "Energy";
    /** 环形扫描游标。 */
    public static final String TAG_SCAN_CURSOR = "ScanCursor";
    /** 上一次真正烧掉一份时的发电量（界面显示用）。 */
    public static final String TAG_LAST_GENERATED = "LastGenerated";

    // ==================== 状态 ====================

    /**
     * 16 格固体燃料库存（4 × 4）。
     *
     * <p><b>插入不设门槛</b>：用户第 146 轮口径「默认也是什么都放进去的，但只会消耗可以使用的」——
     * 因此这里<b>不覆写 {@code isItemValid}</b>（任何物品都能放进来 / 被管道灌进来），
     * 是否真的拿来发电完全由 {@link CombustionFuelTable#itemProfile(ItemStack)} 在 tick 里判定。
     * 抽取同样不设门槛（{@code ItemStackHandler#extractItem}），所以「从里面提取物品」也成立。</p>
     */
    private final ItemStackHandler inventory = new ItemStackHandler(CombustionGeneratorSpec.INVENTORY_SIZE) {
        @Override
        public int getSlotLimit(final int slot) {
            return CombustionGeneratorSpec.INPUT_LIMIT;
        }

        @Override
        protected void onContentsChanged(final int slot) {
            setChanged();
        }
    };

    /** 流体燃料罐：只收数据包表里的流体；容量走配置。 */
    private final FluidTank tank = new FluidTank(Math.max(1, Config.combustionGeneratorTankCapacity),
        stack -> CombustionFuelTable.isFuelFluid(stack)) {
        @Override
        protected void onContentsChanged() {
            setChanged();
        }
    };

    /** 只输出、不可输入的能量缓存。 */
    private final OutputOnlyEnergyStorage energyStorage;

    /** 环形扫描游标：同 FE/t 的燃料按它轮转起点，避免永远只吃第一格；跨 tick 持久化。 */
    private int scanCursor;
    /** 上一次真正烧掉一份时的发电量（FE）。 */
    private int lastGenerated;
    /** 本 tick 是否真的烧掉了一份燃料（方块 ACTIVE 状态 = 本 tick 在工作）。 */
    private boolean burnedThisTick;
    /** 本 tick 是否因为缓存满而暂停。 */
    private boolean bufferFull;
    /** 上一次相邻推送实际送出的 FE（界面 / 自检用）。 */
    private int pushedLastTick;
    /** 上一次烧的是哪一种燃料（0 / 1 / 2，见 FUEL_KIND_*）。 */
    private int lastFuelKind = FUEL_KIND_NONE;
    /** 上一次烧掉的燃料「量」（固体 = 个数；流体 = mB）。 */
    private int lastFuelAmount;
    /** 上一次烧掉的燃料单份发电量（FE / 个 或 FE / 份）。 */
    private int lastFuelEnergy;
    /** 上一次烧掉的燃料每 tick 消耗几份。 */
    private int lastFuelPerTick = 1;
    /** 本机 tick 计数（每 20 tick 标一次脏，让数值落盘但不至于每 tick 都写）。 */
    private long ticks;
    /** 首次 tick 打一条「燃料表已就绪」日志。 */
    private boolean loggedTableState;

    public CombustionGeneratorBlockEntity(final BlockPos pos, final BlockState state) {
        super(RS_Create_Compat.COMBUSTION_GENERATOR_BLOCK_ENTITY.get(), pos, state,
            new CombustionGeneratorNetworkNode());
        this.mainNetworkNode.setBlockEntity(this);
        this.energyStorage = new OutputOnlyEnergyStorage(Config.combustionGeneratorCapacity);
    }

    // ==================== 访问器（能力 / 菜单 / 拆方块结算共用同一份） ====================

    public ItemStackHandler getInventory() {
        return inventory;
    }

    public FluidTank getTank() {
        return tank;
    }

    /** 对外暴露给 NeoForge 流体能力（与内部罐同一份实例）。 */
    public IFluidHandler getFluidHandler() {
        return tank;
    }

    public IEnergyStorage getExternalEnergyStorage() {
        return energyStorage;
    }

    public int getEnergyStored() {
        return energyStorage.getEnergyStored();
    }

    public int getEnergyCapacity() {
        return energyStorage.getMaxEnergyStored();
    }

    public int getTankAmount() {
        return tank.getFluidAmount();
    }

    public int getTankCapacity() {
        return tank.getCapacity();
    }

    /** 罐里流体的注册 id（空罐 = -1；界面用数据槽同步它）。 */
    public int getTankFluidRegistryId() {
        final FluidStack fluid = tank.getFluid();
        if (fluid.isEmpty()) {
            return -1;
        }
        return BuiltInRegistries.FLUID.getId(fluid.getFluid());
    }

    /** 是否有可用燃料（固体或流体）。 */
    public boolean hasFuel() {
        for (int index = 0; index < CombustionGeneratorSpec.INPUT_COUNT; index++) {
            if (CombustionFuelTable.itemProfile(inventory.getStackInSlot(index)) != null) {
                return true;
            }
        }
        return CombustionFuelTable.fluidProfile(tank.getFluid()) != null;
    }

    public boolean hasNetwork() {
        return mainNetworkNode.getNetwork() != null;
    }

    public boolean isWorking() {
        return burnedThisTick;
    }

    public boolean isBufferFull() {
        return bufferFull;
    }

    public int getLastGenerated() {
        return lastGenerated;
    }

    public int getPushedLastTick() {
        return pushedLastTick;
    }

    public int getOccupiedInputCount() {
        int occupied = 0;
        for (int index = 0; index < CombustionGeneratorSpec.INPUT_COUNT; index++) {
            if (!inventory.getStackInSlot(index).isEmpty()) {
                occupied++;
            }
        }
        return occupied;
    }

    // ==================== 能量导出 ====================

    /** 由网络节点调用：从本机缓存扣电（网络耗能路径）。 */
    public long extractForNetwork(final long amount) {
        if (level == null || level.isClientSide() || amount <= 0L) {
            return 0L;
        }
        final int got = energyStorage.extractInternal((int) Math.min(amount, Integer.MAX_VALUE));
        if (got > 0) {
            setChanged();
        }
        return got;
    }

    // ==================== 每 tick 逻辑（由网络节点 doWork 调用） ====================

    /**
     * 服务端每 tick：立刻把燃料换成电 → 向相邻六面推送。
     * <p>由 {@link CombustionGeneratorNetworkNode#doWork()} 调用；<b>没接网络也会跑</b>。</p>
     */
    public void serverTick() {
        if (level == null || level.isClientSide()) {
            return;
        }
        ticks++;
        if (!loggedTableState) {
            loggedTableState = true;
            final CombustionFuelTable.LoadReport report = CombustionFuelTable.lastReport();
            LOGGER.info("[rs_create_compat] 燃烧发电机 @{} 就绪：燃料表 item={} fluid={} itemTag={} "
                    + "fluidTag={} 错误={}",
                worldPosition, CombustionFuelTable.itemCount(), CombustionFuelTable.fluidCount(),
                CombustionFuelTable.itemTagCount(), CombustionFuelTable.fluidTagCount(),
                report.entryErrors() + report.skipped());
        }
        burnedThisTick = false;
        lastGenerated = 0;
        bufferFull = false;
        final int capacity = getEnergyCapacity();
        final int room = capacity - getEnergyStored();
        if (room > 0) {
            consumeFuel(room);
        } else {
            bufferFull = hasFuel();
        }
        pushedLastTick = pushToNeighbours();
        if (ticks % 20 == 0) {
            setChanged();
        }
    }

    /**
     * 立刻消耗一份燃料（固体 / 流体统一选择）。
     *
     * <h2>选择规则（用户第 146 轮口径）</h2>
     * <ol>
     *     <li>候选 = 16 格里所有「非空且数据包表认得」的物品 + 罐里「表认得」的流体；</li>
     *     <li>排序键 = {@link CombustionFuelProfile#energyPerTick()}（每 tick 发电量），<b>越大越先烧</b>；
     *     固体 / 流体放在一起比较，所以罐里的高热燃料同样会被优先烧掉；</li>
     *     <li>键相同时按环形游标 {@link #scanCursor} 轮转（不会永远只烧第一格）；
     *     固体与流体键相同时固体先烧（同热值下先消化物品栏，玩家更好观察）；</li>
     *     <li>只考虑「这一 tick 至少能烧 1 份」的候选：缓存空间只够低热燃料时宁可烧低热的也不空转；
     *     一份都装不下 ⇒ {@link #bufferFull} = true（暂停，绝不把电丢掉）。</li>
     * </ol>
     *
     * @param room 本 tick 缓存剩余空间（FE）
     * @return 是否真的烧掉了至少一份
     */
    private boolean consumeFuel(final int room) {
        FuelCandidate best = null;
        // ---- ① 固体：从游标起环形扫描；严格更大才替换（同值保留环上先遇到的那格）----
        for (int offset = 0; offset < CombustionGeneratorSpec.INPUT_COUNT; offset++) {
            final int slot = (scanCursor + offset) % CombustionGeneratorSpec.INPUT_COUNT;
            final ItemStack stack = inventory.getStackInSlot(slot);
            if (stack.isEmpty()) {
                continue;
            }
            final CombustionFuelProfile profile = CombustionFuelTable.itemProfile(stack);
            if (profile == null) {
                continue;
            }
            final int operations = itemOperations(room, profile, stack.getCount());
            if (operations <= 0) {
                continue;
            }
            if (best == null || profile.energyPerTick() > best.profile.energyPerTick()) {
                best = new FuelCandidate(true, slot, profile, operations);
            }
        }
        // ---- ② 流体：只有比当前最优更热才替换（同热值下固体优先）----
        final FluidStack fluid = tank.getFluid();
        final CombustionFuelProfile fluidProfile = CombustionFuelTable.fluidProfile(fluid);
        if (fluidProfile != null) {
            final int operations = fluidOperations(room, fluidProfile, fluid.getAmount());
            if (operations > 0
                && (best == null || fluidProfile.energyPerTick() > best.profile.energyPerTick())) {
                best = new FuelCandidate(false, -1, fluidProfile, operations);
            }
        }
        if (best == null) {
            // 有燃料但这一 tick 一份都装不下 ⇒ 明确「缓存满暂停」（而不是假装没燃料）
            bufferFull = hasFuel();
            return false;
        }
        final CombustionFuelProfile profile = best.profile;
        final long generated = (long) best.operations * profile.energy();
        if (best.item) {
            inventory.extractItem(best.slot, best.operations, false);
            scanCursor = (best.slot + 1) % CombustionGeneratorSpec.INPUT_COUNT;
            lastFuelKind = FUEL_KIND_ITEM;
            lastFuelAmount = best.operations;
        } else {
            tank.drain(profile.amount() * best.operations, IFluidHandler.FluidAction.EXECUTE);
            lastFuelKind = FUEL_KIND_FLUID;
            lastFuelAmount = profile.amount() * best.operations;
        }
        energyStorage.addInternal((int) Math.min(Integer.MAX_VALUE, generated));
        burnedThisTick = true;
        lastGenerated = (int) Math.min(Integer.MAX_VALUE, generated);
        lastFuelEnergy = profile.energy();
        lastFuelPerTick = profile.perTick();
        return true;
    }

    /** 固体：这一 tick 最多能烧几份（per_tick / 槽内数量 / 缓存空间三重限流）。 */
    private static int itemOperations(final int room, final CombustionFuelProfile profile,
                                      final int available) {
        final int roomOps = (int) Math.min(Integer.MAX_VALUE, room / Math.max(1, profile.energy()));
        return Math.min(Math.min(profile.perTick(), available), roomOps);
    }

    /** 流体：这一 tick 最多能烧几份（per_tick / 罐内份数 / 缓存空间三重限流）。 */
    private static int fluidOperations(final int room, final CombustionFuelProfile profile,
                                       final int amountAvailable) {
        final int roomOps = (int) Math.min(Integer.MAX_VALUE, room / Math.max(1, profile.energy()));
        final int amountOps = amountAvailable / Math.max(1, profile.amount());
        return Math.min(Math.min(profile.perTick(), amountOps), roomOps);
    }

    /** 本 tick 选中的燃料（不可变快照；{@code item=false} 时 {@code slot=-1}）。 */
    private record FuelCandidate(boolean item, int slot, CombustionFuelProfile profile, int operations) {
    }

    /** 向相邻六面推送电量（与降解室发电机逐字同口径）。 */
    private int pushToNeighbours() {
        if (getEnergyStored() <= 0) {
            return 0;
        }
        final int limit = Math.max(1, Config.combustionGeneratorPushPerTick);
        int budget = limit;
        int total = 0;
        for (final Direction direction : Direction.values()) {
            if (budget <= 0 || getEnergyStored() <= 0) {
                break;
            }
            final BlockPos target = worldPosition.relative(direction);
            final BlockEntity neighbour = SafeChunkRead.blockEntityNow(level, target);
            if (neighbour == null) {
                continue;
            }
            final IEnergyStorage storage = level.getCapability(Capabilities.EnergyStorage.BLOCK, target,
                neighbour.getBlockState(), neighbour, direction.getOpposite());
            if (storage == null || !storage.canReceive()) {
                continue;
            }
            final int offer = Math.min(budget, getEnergyStored());
            if (offer <= 0) {
                continue;
            }
            final int accepted = storage.receiveEnergy(offer, true);
            if (accepted <= 0) {
                continue;
            }
            final int taken = energyStorage.extractInternal(accepted);
            if (taken <= 0) {
                continue;
            }
            final int actual = storage.receiveEnergy(taken, false);
            if (actual < taken) {
                // 守恒兜底：模拟与实际不一致时把差额收回本机，绝不让电消失
                energyStorage.addInternal(taken - actual);
            }
            final int moved = Math.max(0, actual);
            total += moved;
            budget -= moved;
        }
        if (total > 0) {
            setChanged();
        }
        return total;
    }

    /** 方块名（基类实现了 Nameable，默认不会从方块名派生，必须显式覆写）。 */
    @Override
    public Component getName() {
        return getBlockState().getBlock().getName();
    }

    /** 方块 ACTIVE 状态 = 本 tick 真的烧掉了燃料（工作时亮）。 */
    @Override
    protected boolean calculateActive() {
        return level != null && !level.isClientSide() && burnedThisTick;
    }

    // ==================== 落盘 ====================

    @Override
    public void saveAdditional(final CompoundTag tag, final HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.put(TAG_INVENTORY, inventory.serializeNBT(registries));
        final CompoundTag tankTag = new CompoundTag();
        tank.writeToNBT(registries, tankTag);
        tag.put(TAG_TANK, tankTag);
        tag.putInt(TAG_ENERGY, energyStorage.getEnergyStored());
        tag.putInt(TAG_SCAN_CURSOR, scanCursor);
        tag.putInt(TAG_LAST_GENERATED, lastGenerated);
    }

    @Override
    public void loadAdditional(final CompoundTag tag, final HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.contains(TAG_INVENTORY)) {
            inventory.deserializeNBT(registries, tag.getCompound(TAG_INVENTORY));
        }
        if (tag.contains(TAG_TANK)) {
            tank.readFromNBT(registries, tag.getCompound(TAG_TANK));
            // 防御：旧档 / 手工 NBT 里可能有超过当前配置容量的量
            if (tank.getFluidAmount() > tank.getCapacity()) {
                tank.setFluid(tank.getFluid().copyWithAmount(tank.getCapacity()));
            }
        }
        // 读档是「设定值」语义：直接设值，绝不走 receiveEnergy（那会被 maxReceive 截断）
        energyStorage.setInternal(Math.max(0, tag.getInt(TAG_ENERGY)));
        scanCursor = Math.floorMod(tag.getInt(TAG_SCAN_CURSOR), CombustionGeneratorSpec.INPUT_COUNT);
        lastGenerated = Math.max(0, tag.getInt(TAG_LAST_GENERATED));
    }

    /** 拆方块时把罐里流体整份交给结算器（绝不销毁）。 */
    public void drainTankInto(final List<FluidStack> out) {
        if (!tank.isEmpty()) {
            out.add(tank.getFluid().copy());
            tank.setFluid(FluidStack.EMPTY);
        }
    }

    /** 拆方块结算器发现网络写不下时，把余量放回本机罐（随后整体存进方块物品 NBT）。 */
    public List<FluidStack> receiveFluidsBack(final List<FluidStack> stacks) {
        final List<FluidStack> remaining = new java.util.ArrayList<>(stacks.size());
        for (final FluidStack stack : stacks) {
            final int accepted = tank.fill(stack, IFluidHandler.FluidAction.EXECUTE);
            if (accepted < stack.getAmount()) {
                remaining.add(stack.copyWithAmount(stack.getAmount() - accepted));
            }
        }
        return remaining;
    }

    // ==================== 数据槽 ====================

    /**
     * 界面数据槽（<b>服务端权威</b>，客户端绝不本地算）。
     * <p>槽位语义：0 存量 / 1 容量 / 2 罐量 / 3 罐容量 / 4 流体注册 id（-1 空）/
     * 5 状态位 / 6 上次发电 / 7 上次 FE/t / 8 推送上限 / 9 上一 tick 推送 /
     * 10 输入格数 / 11 非空格数 / 12 上次燃料种类 / 13 上次燃料量 / 14 单份发电 /
     * 15 每 tick 份数。</p>
     */
    public ContainerData getContainerData() {
        return new ContainerData() {
            private long snapshotTick = Long.MIN_VALUE;
            private int stored;
            private int capacity;
            private int tankAmount;
            private int tankCapacity;
            private int fluidId;
            private int flags;
            private int last;
            private int fePerTick;
            private int pushLimit;
            private int pushed;
            private int occupied;
            private int kind;
            private int fuelAmount;
            private int fuelEnergy;
            private int fuelPerTick;

            /** 低 16 位（0..65535；经 short 传输后客户端按 & 0xFFFF 还原）。 */
            private static int low(final int value) {
                return value & 0xFFFF;
            }

            /** 高 16 位（值 >>> 16）。 */
            private static int high(final int value) {
                return (value >>> 16) & 0xFFFF;
            }

            private void refresh() {
                final long now = level == null ? Long.MIN_VALUE : level.getGameTime();
                if (now == snapshotTick) {
                    return;
                }
                snapshotTick = now;
                stored = getEnergyStored();
                capacity = getEnergyCapacity();
                tankAmount = getTankAmount();
                tankCapacity = getTankCapacity();
                fluidId = getTankFluidRegistryId();
                flags = (bufferFull ? FLAG_BUFFER_FULL : 0)
                    | (burnedThisTick ? FLAG_WORKING : 0)
                    | (hasNetwork() ? FLAG_NETWORK : 0)
                    | (hasFuel() ? FLAG_FUEL_PRESENT : 0);
                last = lastGenerated;
                fePerTick = (int) Math.min(Integer.MAX_VALUE,
                    (long) lastFuelEnergy * Math.max(1, lastFuelPerTick));
                pushLimit = Config.combustionGeneratorPushPerTick;
                pushed = pushedLastTick;
                occupied = getOccupiedInputCount();
                kind = lastFuelKind;
                fuelAmount = lastFuelAmount;
                fuelEnergy = lastFuelEnergy;
                fuelPerTick = lastFuelPerTick;
            }

            @Override
            public int get(final int index) {
                refresh();
                return switch (index) {
                    case 0 -> low(stored);
                    case 1 -> high(stored);
                    case 2 -> low(capacity);
                    case 3 -> high(capacity);
                    case 4 -> low(tankAmount);
                    case 5 -> high(tankAmount);
                    case 6 -> low(tankCapacity);
                    case 7 -> high(tankCapacity);
                    case 8 -> fluidId;
                    case 9 -> flags;
                    case 10 -> low(last);
                    case 11 -> high(last);
                    case 12 -> low(fePerTick);
                    case 13 -> high(fePerTick);
                    case 14 -> low(pushLimit);
                    case 15 -> high(pushLimit);
                    case 16 -> low(pushed);
                    case 17 -> high(pushed);
                    case 18 -> CombustionGeneratorSpec.INPUT_COUNT;
                    case 19 -> occupied;
                    case 20 -> kind;
                    case 21 -> low(fuelAmount);
                    case 22 -> high(fuelAmount);
                    case 23 -> low(fuelEnergy);
                    case 24 -> high(fuelEnergy);
                    case 25 -> fuelPerTick;
                    default -> 0;
                };
            }

            @Override
            public void set(final int index, final int value) {
                // 只读：全部由服务端逻辑决定，界面没有任何可写数据槽
            }

            @Override
            public int getCount() {
                return DATA_SLOT_COUNT;
            }
        };
    }

    // ==================== 能力注册 ====================

    /** 物品 handler / 流体 handler / 能量（只出）/ RS 网络节点容器四条能力。 */
    public static void registerCapabilities(final RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(
            Capabilities.ItemHandler.BLOCK,
            RS_Create_Compat.COMBUSTION_GENERATOR_BLOCK_ENTITY.get(),
            (blockEntity, direction) -> blockEntity.getInventory()
        );
        event.registerBlockEntity(
            Capabilities.FluidHandler.BLOCK,
            RS_Create_Compat.COMBUSTION_GENERATOR_BLOCK_ENTITY.get(),
            (blockEntity, direction) -> blockEntity.getFluidHandler()
        );
        event.registerBlockEntity(
            Capabilities.EnergyStorage.BLOCK,
            RS_Create_Compat.COMBUSTION_GENERATOR_BLOCK_ENTITY.get(),
            (blockEntity, direction) -> blockEntity.getExternalEnergyStorage()
        );
        event.registerBlockEntity(
            RefinedStorageNeoForgeApi.INSTANCE.getNetworkNodeContainerProviderCapability(),
            RS_Create_Compat.COMBUSTION_GENERATOR_BLOCK_ENTITY.get(),
            (blockEntity, direction) -> blockEntity.getContainerProvider()
        );
    }

    /**
     * 只输出、不可输入的能量缓存（与降解室发电机同一份实现）。
     * <p>{@code receiveEnergy} 恒 0、{@code canReceive} 恒 false：管道 / 立方 / 充电器从任何一面都灌不进来。</p>
     */
    private static final class OutputOnlyEnergyStorage extends EnergyStorage {
        OutputOnlyEnergyStorage(final int capacity) {
            super(Math.max(1, capacity), 0, Integer.MAX_VALUE);
        }

        @Override
        public int receiveEnergy(final int toReceive, final boolean simulate) {
            return 0;
        }

        @Override
        public boolean canReceive() {
            return false;
        }

        @Override
        public boolean canExtract() {
            return true;
        }

        /** 内部发电写入口（只夹 [0, capacity]，与 maxReceive 无关）。 */
        void addInternal(final int amount) {
            if (amount <= 0) {
                return;
            }
            final long next = (long) this.energy + amount;
            this.energy = (int) Math.min(this.capacity, next);
        }

        /** 读档「设值」入口（只夹 [0, capacity]）。 */
        void setInternal(final int amount) {
            this.energy = Math.max(0, Math.min(this.capacity, amount));
        }

        /** 内部扣电（相邻推送 / 网络抽取共用；返回真实扣掉的量）。 */
        int extractInternal(final int amount) {
            return extractEnergy(amount, false);
        }
    }
}
