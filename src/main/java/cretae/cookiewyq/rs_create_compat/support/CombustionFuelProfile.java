package cretae.cookiewyq.rs_create_compat.support;

/**
 * 一种燃料的数值（数据包一条 entry 的<b>不可变</b>快照）。
 *
 * <h2>字段（两种燃料共用一个 record）</h2>
 * <ul>
 *     <li><b>energy</b>：一「份」燃料发多少 FE。固体 = 1 个物品；流体 = {@link #amount()} mB。</li>
 *     <li><b>amount</b>：一份是多少。固体恒 1；流体是数据包写的 mB（例如柴油 100 mB）。</li>
 *     <li><b>perTick</b>：每 tick 消耗几份（默认 1）。JEI 页的「每 tick 消耗多少」直接来自它。</li>
 *     <li><b>fluid</b>：true = 流体燃料（GUi 走流体罐），false = 固体燃料（走物品槽）。</li>
 * </ul>
 *
 * <p>本类<b>只存数值</b>，不引用 Item / Fluid / 任何注册表对象（专服安全规则：
 * {@code support/} 包不得出现客户端类型；注册表对象由 {@link CombustionFuelTable} 在查询时持有）。</p>
 */
public record CombustionFuelProfile(int energy, int amount, int perTick, boolean fluid) {
    /** 一个 tick 最多产出多少 FE（long：energy × perTick 可能超过 int）。 */
    public long energyPerTick() {
        return (long) energy * (long) Math.max(1, perTick);
    }

    /** 一份燃料的「量」（固体 1 个 / 流体 amount mB），供界面文案用。 */
    public int fuelAmountPerOperation() {
        return Math.max(1, amount);
    }
}
