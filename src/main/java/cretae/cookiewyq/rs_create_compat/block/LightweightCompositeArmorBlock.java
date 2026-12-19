package cretae.cookiewyq.rs_create_compat.block;

import net.minecraft.world.level.block.Block;

/**
 * <b>轻质复合装甲块</b>（第 147 轮新增，给 Create 航空学做机体 / 外壳建材）。
 *
 * <h2>用户口径</h2>
 * <p>航空学的方块「撞一下就断」，而硬度高的方块（石头 / 黑曜石一类）在 Sable 物理里又很重；
 * 用户要一种<b>又轻、又撞不碎</b>的建材。具体名字 / 外观 / 合成由本实现先定一版，后续可改。</p>
 *
 * <h2>「轻 + 撞不碎」是怎么实现的（一行 Java 逻辑都没有）</h2>
 * <p>两条都完全由数据包交给 Sable 的物理属性系统决定，方块类只负责「我是个普通完整方块」：</p>
 * <ul>
 *     <li><b>轻</b>：{@code data/sable/physics_block_properties/rscc_lightweight_composite_armor.json}
 *     以 {@code priority: 1002}（高于 Sable {@code super_light.json} 的 1001）直接覆盖本方块，
 *     把 {@code sable:mass} 定为 <b>0.1</b>（石头 = 2.0、木板 = 0.5、羊毛 = 0.25）。
 *     同时它仍登记在 {@code #sable:super_light}（{@code data/sable/tags/block/super_light.json}）
 *     作为兜底：覆盖文件缺失时，Sable 的 {@code super_light.json} 会给出 0.25。</li>
 *     <li><b>撞不碎</b>：Sable 只在方块带 {@code #sable:fragile}（或自己实现
 *     {@code BlockWithSubLevelCollisionCallback}）时才注册碰撞破碎回调
 *     {@code FragileBlockCallback}（阈值 4 m/s）。本方块<b>既不在 fragile 标签里，也不实现回调</b>，
 *     所以在航空学里是实打实的碰撞体：撞上地形 / 别的飞行器时不会碎，也不会让船穿过去。</li>
 * </ul>
 * <p><b>不要</b>为了「更硬」去实现 {@code BlockWithSubLevelCollisionCallback}：Sable 会把带回调的
 * 方块当成「不参与实体碰撞」的角点（{@code VoxelNeighborhoodState.CORNER}），那样飞行器会直接
 * 穿过装甲。硬度（挖掘 / 爆炸抗性）走普通 {@code BlockBehaviour.Properties} 即可。</p>
 *
 * <h2>数值</h2>
 * <ul>
 *     <li>硬度 5.0（铁块级，需要铁镐及以上；{@code #minecraft:needs_iron_tool}）；</li>
 *     <li>爆炸抗性 1200（黑曜石级，抗炸）；</li>
 *     <li>声音 {@code METAL}、地图色 {@code METAL}，与钢制外观一致。</li>
 * </ul>
 */
public class LightweightCompositeArmorBlock extends Block {
    public LightweightCompositeArmorBlock(final Properties properties) {
        super(properties);
    }
}
