package cretae.cookiewyq.rs_create_compat.menu;

import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import cretae.cookiewyq.rs_create_compat.block.entity.CombustionGeneratorBlockEntity;
import cretae.cookiewyq.rs_create_compat.support.CombustionGeneratorSpec;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.SlotItemHandler;
import org.jetbrains.annotations.Nullable;

/**
 * 燃烧发电机的菜单：<b>恒定 52 个槽</b> = 16 固体燃料 + 27 主背包 + 9 快捷栏。
 *
 * <h2>槽位下标布局（第 146 轮：固体燃料 9 → 16，与降解室发电机同口径）</h2>
 * <pre>
 * 0  .. 15   16 格固体燃料（4 列 × 4 行，<b>什么都能放</b>，机器只消耗燃料表认得的）
 * 16 .. 42   玩家主背包 3 行 × 9（容器下标 = 9 .. 35，跳过快捷栏）
 * 43 .. 51   玩家快捷栏（容器下标 = 0 .. 8）
 * </pre>
 *
 * <h2>两端槽位数量严格一致</h2>
 * <p>服务端直接包方块实体的 16 格真库存；客户端用<b>同尺寸的镜像</b>。数据槽（{@value #DATA_SLOT_COUNT}
 * 个）全部服务端权威：界面绝不读本地 Config、也绝不自己算电量 / 罐量。</p>
 *
 * <h2>插入 / 抽取都是完整暴露的</h2>
 * <p>用户第 146 轮口径：「inventory 是暴露的，可以从里面提取物品 / 流体，也可以从外面输入」。
 * 这个菜单的槽位不限制物品类型（与方块实体的 {@code ItemStackHandler} 一致），
 * 管道 / 漏斗走 {@code Capabilities.ItemHandler.BLOCK} 时插入与抽取都可用。</p>
 */
public class CombustionGeneratorMenu extends AbstractContainerMenu {
    /** 数据槽数量（必须与方块实体一致）。 */
    public static final int DATA_SLOT_COUNT = CombustionGeneratorBlockEntity.DATA_SLOT_COUNT;

    // ==================== 数据槽下标 ====================
    // 原版 ContainerData 同步走 short（16 位）⇒ 可能超过 32767 的值一律拆 low/high 两个槽，
    // 由下面的 read() 合并。方块实体端的写入口与这里逐下标对应（DATA_SLOT_COUNT = 26）。
    public static final int DATA_ENERGY_LO = 0;
    public static final int DATA_ENERGY_HI = 1;
    public static final int DATA_ENERGY_CAPACITY_LO = 2;
    public static final int DATA_ENERGY_CAPACITY_HI = 3;
    public static final int DATA_TANK_AMOUNT_LO = 4;
    public static final int DATA_TANK_AMOUNT_HI = 5;
    public static final int DATA_TANK_CAPACITY_LO = 6;
    public static final int DATA_TANK_CAPACITY_HI = 7;
    /** 罐内流体注册 id（-1 = 空罐；注册 id 远小于 short 上限）。 */
    public static final int DATA_TANK_FLUID_ID = 8;
    public static final int DATA_STATUS = 9;
    public static final int DATA_LAST_GENERATED_LO = 10;
    public static final int DATA_LAST_GENERATED_HI = 11;
    public static final int DATA_FE_PER_TICK_LO = 12;
    public static final int DATA_FE_PER_TICK_HI = 13;
    public static final int DATA_PUSH_PER_TICK_LO = 14;
    public static final int DATA_PUSH_PER_TICK_HI = 15;
    public static final int DATA_PUSHED_LAST_TICK_LO = 16;
    public static final int DATA_PUSHED_LAST_TICK_HI = 17;
    public static final int DATA_INPUT_COUNT = 18;
    public static final int DATA_OCCUPIED_INPUTS = 19;
    public static final int DATA_FUEL_KIND = 20;
    public static final int DATA_FUEL_AMOUNT_LO = 21;
    public static final int DATA_FUEL_AMOUNT_HI = 22;
    public static final int DATA_FUEL_ENERGY_LO = 23;
    public static final int DATA_FUEL_ENERGY_HI = 24;
    public static final int DATA_FUEL_PER_TICK = 25;

    // ==================== 状态位 ====================
    public static final int FLAG_BUFFER_FULL = 1;
    public static final int FLAG_WORKING = 1 << 1;
    public static final int FLAG_NETWORK = 1 << 2;
    public static final int FLAG_FUEL_PRESENT = 1 << 3;

    // ==================== 槽位下标布局 ====================
    public static final int MACHINE_SLOT_START = 0;
    public static final int MACHINE_SLOT_COUNT = CombustionGeneratorSpec.INVENTORY_SIZE;
    public static final int MACHINE_SLOT_END = MACHINE_SLOT_START + MACHINE_SLOT_COUNT;
    public static final int PLAYER_MAIN_SLOT_COUNT = CombustionGeneratorSpec.PLAYER_MAIN_COUNT;
    public static final int PLAYER_HOTBAR_SLOT_COUNT = CombustionGeneratorSpec.PLAYER_HOTBAR_COUNT;
    public static final int PLAYER_SLOT_COUNT =
        PLAYER_MAIN_SLOT_COUNT + PLAYER_HOTBAR_SLOT_COUNT;
    public static final int PLAYER_SLOT_START = MACHINE_SLOT_END;
    public static final int PLAYER_SLOT_END = PLAYER_SLOT_START + PLAYER_SLOT_COUNT;
    /** 总槽数（52 = 16 机器 + 36 玩家；必须等于构造器 addSlot 的实际次数）。 */
    public static final int TOTAL_SLOT_COUNT = PLAYER_SLOT_END;

    /** 服务端持有的方块实体；<b>客户端恒为 null</b>。 */
    @Nullable
    private final CombustionGeneratorBlockEntity generator;
    private final ContainerData data;
    /** 客户端 16 格镜像；服务端为 null。 */
    @Nullable
    private final ItemStackHandler clientMirror;

    /** 客户端重建菜单用（无方块实体，数据由数据槽同步）。 */
    public CombustionGeneratorMenu(final int id, final Inventory inventory) {
        this(id, inventory, null);
    }

    public CombustionGeneratorMenu(final int id, final Inventory inventory,
                                   @Nullable final CombustionGeneratorBlockEntity generator) {
        super(RS_Create_Compat.COMBUSTION_GENERATOR_MENU.get(), id);
        this.generator = generator;
        this.data = generator != null ? generator.getContainerData() : new SimpleContainerData(DATA_SLOT_COUNT);
        addDataSlots(data);

        // ---- ① 16 格固体燃料（4 × 4，什么都能放；只消耗燃料表认得的）----
        final IItemHandler machineHandler;
        if (generator != null) {
            machineHandler = generator.getInventory();
            this.clientMirror = null;
        } else {
            this.clientMirror = new ClientInventoryMirror();
            machineHandler = this.clientMirror;
        }
        for (int index = 0; index < CombustionGeneratorSpec.INPUT_COUNT; index++) {
            addSlot(new SlotItemHandler(machineHandler, index,
                slotX(CombustionGeneratorSpec.INPUT_X, index, CombustionGeneratorSpec.INPUT_COLS),
                slotY(CombustionGeneratorSpec.INPUT_Y, index, CombustionGeneratorSpec.INPUT_COLS)));
        }

        // ---- ② 玩家背包 + 快捷栏（与原版完全相同的几何）----
        for (int row = 0; row < CombustionGeneratorSpec.PLAYER_INV_ROWS; row++) {
            for (int col = 0; col < CombustionGeneratorSpec.PLAYER_COLS; col++) {
                addSlot(new Slot(inventory,
                    col + row * CombustionGeneratorSpec.PLAYER_COLS + PLAYER_HOTBAR_SLOT_COUNT,
                    CombustionGeneratorSpec.PLAYER_INV_X + col * CombustionGeneratorSpec.SLOT_PITCH,
                    CombustionGeneratorSpec.PLAYER_INV_Y + row * CombustionGeneratorSpec.SLOT_PITCH));
            }
        }
        for (int col = 0; col < PLAYER_HOTBAR_SLOT_COUNT; col++) {
            addSlot(new Slot(inventory, col,
                CombustionGeneratorSpec.PLAYER_INV_X + col * CombustionGeneratorSpec.SLOT_PITCH,
                CombustionGeneratorSpec.HOTBAR_Y));
        }
    }

    private static int slotX(final int originX, final int index, final int cols) {
        return originX + (index % cols) * CombustionGeneratorSpec.SLOT_PITCH;
    }

    private static int slotY(final int originY, final int index, final int cols) {
        return originY + (index / cols) * CombustionGeneratorSpec.SLOT_PITCH;
    }

    public static CombustionGeneratorMenu create(final int id, final Inventory inventory,
                                                 final CombustionGeneratorBlockEntity generator) {
        return new CombustionGeneratorMenu(id, inventory, generator);
    }

    @Nullable
    public CombustionGeneratorBlockEntity getGenerator() {
        return generator;
    }

    // ==================== 数据槽读取 ====================

    /**
     * 合并 low/high 两个 16 位槽（原版 ContainerData 走 short；客户端收到的低位是 short 扩展，
     * 因此两边都 {@code & 0xFFFF}）。
     */
    private int read(final int lowIndex, final int highIndex) {
        final int low = data.get(lowIndex) & 0xFFFF;
        final int high = data.get(highIndex) & 0xFFFF;
        return low | (high << 16);
    }

    public int getEnergyStored() {
        return read(DATA_ENERGY_LO, DATA_ENERGY_HI);
    }

    public int getEnergyCapacity() {
        return read(DATA_ENERGY_CAPACITY_LO, DATA_ENERGY_CAPACITY_HI);
    }

    public int getTankAmount() {
        return read(DATA_TANK_AMOUNT_LO, DATA_TANK_AMOUNT_HI);
    }

    public int getTankCapacity() {
        return read(DATA_TANK_CAPACITY_LO, DATA_TANK_CAPACITY_HI);
    }

    /** 罐内流体注册 id（-1 = 空罐）。 */
    public int getTankFluidId() {
        return data.get(DATA_TANK_FLUID_ID);
    }

    public int getLastGenerated() {
        return read(DATA_LAST_GENERATED_LO, DATA_LAST_GENERATED_HI);
    }

    public int getFePerTick() {
        return read(DATA_FE_PER_TICK_LO, DATA_FE_PER_TICK_HI);
    }

    public int getPushPerTick() {
        return read(DATA_PUSH_PER_TICK_LO, DATA_PUSH_PER_TICK_HI);
    }

    public int getPushedLastTick() {
        return read(DATA_PUSHED_LAST_TICK_LO, DATA_PUSHED_LAST_TICK_HI);
    }

    public int getInputSlotCount() {
        return data.get(DATA_INPUT_COUNT);
    }

    public int getOccupiedInputCount() {
        return data.get(DATA_OCCUPIED_INPUTS);
    }

    /** 上次燃料种类（0 无 / 1 固体 / 2 流体）。 */
    public int getFuelKind() {
        return data.get(DATA_FUEL_KIND);
    }

    /** 上次烧掉的燃料量（固体 = 个；流体 = mB）。 */
    public int getFuelAmount() {
        return read(DATA_FUEL_AMOUNT_LO, DATA_FUEL_AMOUNT_HI);
    }

    /** 上次燃料的「单份」发电量（FE）。 */
    public int getFuelEnergy() {
        return read(DATA_FUEL_ENERGY_LO, DATA_FUEL_ENERGY_HI);
    }

    /** 上次燃料每 tick 消耗几份。 */
    public int getFuelPerTick() {
        return data.get(DATA_FUEL_PER_TICK);
    }

    public boolean isBufferFull() {
        return (data.get(DATA_STATUS) & FLAG_BUFFER_FULL) != 0;
    }

    public boolean isWorking() {
        return (data.get(DATA_STATUS) & FLAG_WORKING) != 0;
    }

    public boolean hasNetwork() {
        return (data.get(DATA_STATUS) & FLAG_NETWORK) != 0;
    }

    public boolean hasFuel() {
        return (data.get(DATA_STATUS) & FLAG_FUEL_PRESENT) != 0;
    }

    // ==================== 快速移动 ====================

    @Override
    public boolean stillValid(final Player player) {
        return generator != null
            && generator.getLevel() != null
            && generator.getLevel().getBlockEntity(generator.getBlockPos()) == generator
            && player.distanceToSqr(generator.getBlockPos().getX() + 0.5,
            generator.getBlockPos().getY() + 0.5,
            generator.getBlockPos().getZ() + 0.5) <= 64.0;
    }

    /**
     * Shift + 左键：机器 ↔ 玩家背包。
     * <p>第 146 轮起机器<b>不限制物品类型</b>（用户口径：「默认也是什么都放进去的，但只会消耗可以使用的」），
     * 所以玩家 → 机器任何物品都会尝试放进去；机器满了再在玩家背包内互换。</p>
     */
    @Override
    public ItemStack quickMoveStack(final Player player, final int index) {
        if (index < 0 || index >= this.slots.size()) {
            return ItemStack.EMPTY;
        }
        final Slot slot = this.slots.get(index);
        if (!slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        // 所有区间都与真实槽数取交（兜底，只收不放）：越界只表现为「挪不动」
        final int machineStart = Math.min(MACHINE_SLOT_START, this.slots.size());
        final int machineEnd = Math.min(MACHINE_SLOT_END, this.slots.size());
        final int playerStart = Math.min(PLAYER_SLOT_START, this.slots.size());
        final int playerEnd = Math.min(PLAYER_SLOT_END, this.slots.size());
        final int mainEnd = Math.min(playerStart + PLAYER_MAIN_SLOT_COUNT, playerEnd);
        if (machineStart >= machineEnd || playerStart >= playerEnd) {
            return ItemStack.EMPTY;
        }
        final ItemStack slotStack = slot.getItem();
        final ItemStack original = slotStack.copy();
        if (index >= machineStart && index < machineEnd) {
            // 机器 → 玩家背包（reverse=true：先填快捷栏，再自下而上回填主背包）
            if (!moveItemStackTo(slotStack, playerStart, playerEnd, true)) {
                return ItemStack.EMPTY;
            }
        } else if (index >= playerStart && index < playerEnd) {
            // 机器不限制物品类型（第 146 轮）：Shift 点击任何物品都先尝试进机器；
            // 机器满了再在玩家背包内互换（主背包 ↔ 快捷栏）。
            if (!moveItemStackTo(slotStack, machineStart, machineEnd, false)) {
                final boolean fromMain = index < mainEnd;
                final boolean moved = fromMain
                    ? moveItemStackTo(slotStack, mainEnd, playerEnd, false)
                    : moveItemStackTo(slotStack, playerStart, mainEnd, false);
                if (!moved) {
                    return ItemStack.EMPTY;
                }
            }
        } else {
            return ItemStack.EMPTY;
        }
        if (slotStack.isEmpty()) {
            slot.set(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        if (slotStack.getCount() == original.getCount()) {
            return ItemStack.EMPTY;
        }
        slot.onTake(player, slotStack);
        return original;
    }

    // ==================== 槽实现 ====================

    /**
     * 客户端 16 格镜像：<b>与服务端同尺寸、同样不限制物品类型</b>（两边都不覆写
     * {@code isItemValid}），保证 Shift 点击的两端预测一致。
     */
    private static final class ClientInventoryMirror extends ItemStackHandler {
        ClientInventoryMirror() {
            super(CombustionGeneratorSpec.INVENTORY_SIZE);
        }

        @Override
        public int getSlotLimit(final int slot) {
            return CombustionGeneratorSpec.INPUT_LIMIT;
        }
    }
}
