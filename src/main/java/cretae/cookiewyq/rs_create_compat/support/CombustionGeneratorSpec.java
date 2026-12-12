package cretae.cookiewyq.rs_create_compat.support;

/**
 * 「燃烧发电机」的<b>唯一数值来源</b>：库存布局、界面几何、消耗口径。
 *
 * <h2>为什么和降解室发电机一样单独抽 Spec</h2>
 * <p>库存下标（方块实体）、槽位坐标（Menu）、贴图槽位网格（{@code tools/make_gui_bg.py --slots-menu}）、
 * 屏幕文案区（Screen）四份数据必须逐像素 / 逐下标一致。历史缺陷（第 126 轮「背景画在 A 处、
 * 槽落在 B 处」）的根因就是四份各写一份；这里只写一份，其它地方只许引用。</p>
 *
 * <h2>机器形状（第 146 轮 16 格；第 147 轮把顶部重排成一行）</h2>
 * <pre>
 * +--------------------------------------------+  PANEL_WIDTH = 176
 * | 标题                                        |
 * |  ┌──┬──┬──┬──┐   ┌──┐   ┌──┐   ┌──┐        |  y = 18
 * |  ├──┼──┼──┼──┤   │流│   │火│   │能│        |
 * |  ├──┼──┼──┼──┤   │体│   │焰│   │量│        |
 * |  ├──┼──┼──┼──┤   │罐│   │  │   │条│        |
 * |  └──┴──┴──┴──┘   └──┘   └──┘   └──┘        |
 * |  4 × 4 = 16 格    70 高   14×14   70 高      |
 * |  玩家背包 3 × 9                              |  PLAYER_INV_Y = 100
 * |  快捷栏 1 × 9                                |  HOTBAR_Y = 158
 * +--------------------------------------------+  PANEL_HEIGHT = 182
 * </pre>
 * <p>顶部四组元素<b>横向一字排开</b>，间距统一 14px、左右留白各 8px：
 * 燃料格 8..80 → 流体罐 94..110 → 火焰 124..138 → 能量条 152..168。
 * 罐 / 能量条高度 = 70（= 燃料格 4 行的实际高度），三组上下对齐；火焰落在 70 高的
 * 垂直中线上（y = 46..60）。这样「固体燃料 + 流体燃料 → 燃烧 → 电力」从左到右一眼能读出来。</p>
 *
 * <h2>「立刻消耗」的口径</h2>
 * <p>本机不是熔炉式的「点火 → 烧 N 刻 → 结算」：每个 tick 只要缓存还有空间、手里有燃料，
 * 就<b>立刻</b>扣掉一份燃料、<b>立刻</b>把这一份的发电量写进缓存。单位由数据包定义：</p>
 * <ul>
 *     <li>固体：{@code energy} = 1 个物品发多少 FE；{@code per_tick} = 每 tick 消耗几个（默认 1）；</li>
 *     <li>流体：{@code amount} = 一次消耗多少 mB；{@code energy} = 这一份发多少 FE；
 *     {@code per_tick} = 每 tick 消耗几份（默认 1）。</li>
 * </ul>
 * <p>因此 JEI 页能明确写出「每 tick 消耗 X 个 / Y mB，发 Z FE/t」——这正是用户第 145 轮要的
 * 「发电需求」。</p>
 *
 * <p><b>本类必须保持纯常量 / 纯算术</b>：{@code support/} 包不得引入任何可能加载客户端类的类型
 * （专服安全硬规则，见 {@code selfcheck_round47_dedicated_server_safety.py}）。</p>
 */
public final class CombustionGeneratorSpec {
    private CombustionGeneratorSpec() {
    }

    // ==================== ① 库存布局 ====================

    /** 固体燃料格列数（第 146 轮起与降解室发电机同为 4 列）。 */
    public static final int INPUT_COLS = 4;
    /** 固体燃料格行数（4 行）。 */
    public static final int INPUT_ROWS = 4;
    /** 固体燃料格数（16）；与降解室发电机的 16 格输入同口径。 */
    public static final int INPUT_COUNT = INPUT_COLS * INPUT_ROWS;
    /** 物品库存格数（只有固体燃料输入格）。 */
    public static final int INVENTORY_SIZE = INPUT_COUNT;
    /** 每格上限（与其它机器的常规槽一致；燃料不装堆叠升级）。 */
    public static final int INPUT_LIMIT = 64;

    /** 数据包里 {@code per_tick} 的允许上限（防一个坏数据包让一 tick 扣掉整箱燃料）。 */
    public static final int MAX_PER_TICK = 64;
    /** 数据包里单份 {@code energy} 的允许上限（再大就夹到 Integer.MAX_VALUE）。 */
    public static final long MAX_ENERGY_PER_UNIT = Integer.MAX_VALUE;

    // ==================== ② 界面几何 ====================

    /** 面板宽。 */
    public static final int PANEL_WIDTH = 176;
    /** 面板高（4 行燃料格 + 3 行主背包 + 快捷栏；第 146 轮从 166 增高到 182）。 */
    public static final int PANEL_HEIGHT = 182;
    /** 槽位间距（原版 18）。 */
    public static final int SLOT_PITCH = 18;

    /** 固体燃料格第一格左上角 x。 */
    public static final int INPUT_X = 8;
    /** 固体燃料格第一格左上角 y。 */
    public static final int INPUT_Y = 18;

    /** 流体罐内容区左上角 x（宽固定 16，与 {@code RsccEnergyBar.WIDTH} 同宽）。 */
    public static final int TANK_X = 94;
    /** 流体罐内容区左上角 y（与燃料格第一行、能量条同高）。 */
    public static final int TANK_Y = 18;
    /** 流体罐内容区宽。 */
    public static final int TANK_WIDTH = 16;
    /** 流体罐内容区高（= 燃料格 4 行的实际高度 70，与能量条等高）。 */
    public static final int TANK_HEIGHT = 70;

    /** 能量条内容区左上角 x。 */
    public static final int ENERGY_X = 152;
    /** 能量条内容区左上角 y。 */
    public static final int ENERGY_Y = 18;
    /** 能量条高（= 罐高 70；RS 原版 sprite 本身 16×70，正好整幅可用）。 */
    public static final int ENERGY_HEIGHT = 70;

    /** 原版熔炉火焰精灵的左上角 x（只作「本 tick 是否在烧」的指示灯）。 */
    public static final int FLAME_X = 124;
    /** 原版火焰精灵左上角 y：70 高条的垂直中线（18 + (70 - 14) / 2 = 46）。 */
    public static final int FLAME_Y = 46;
    /** 原版火焰精灵尺寸（14×14，不许改）。 */
    public static final int FLAME_SIZE = 14;

    /** 内容区左右留白（标题宽度 = 面板宽 - 2 × 本值）。 */
    public static final int CONTENT_INSET = 8;

    /** 玩家主背包行数（原版 3 行）。 */
    public static final int PLAYER_INV_ROWS = 3;
    /** 每行槽数（主背包与快捷栏都是 9）。 */
    public static final int PLAYER_COLS = 9;
    /** 玩家主背包槽数（27）。 */
    public static final int PLAYER_MAIN_COUNT = PLAYER_INV_ROWS * PLAYER_COLS;
    /** 快捷栏槽数（9）。 */
    public static final int PLAYER_HOTBAR_COUNT = PLAYER_COLS;
    /** 玩家区槽数 = 27 + 9 = 36（只许由行列推导）。 */
    public static final int PLAYER_SLOT_COUNT = PLAYER_MAIN_COUNT + PLAYER_HOTBAR_COUNT;

    /** 玩家主背包第一行左上角 x。 */
    public static final int PLAYER_INV_X = 8;
    /** 玩家主背包第一行左上角 y（16 格燃料区底边 ≈ 89，留 11px 间距）。 */
    public static final int PLAYER_INV_Y = 100;
    /** 快捷栏左上角 y。 */
    public static final int HOTBAR_Y = 158;

    // ==================== ③ 查询 ====================

    /** 固体燃料区第 {@code index}（0..15）格在库存里的下标。 */
    public static int inputSlot(final int index) {
        return index;
    }

    /** 这个库存下标是不是固体燃料格。 */
    public static boolean isInputSlot(final int slot) {
        return slot >= 0 && slot < INPUT_COUNT;
    }
}
