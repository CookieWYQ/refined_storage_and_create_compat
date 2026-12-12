# 第 147 轮：燃烧发电机界面重排 + 火焰精灵修复 + 真流体贴图

> 用户反馈（2026-12-12 11:54，两张截图）：
> ① 「这个界面（图 1）有点难看，尤其是箭头」；
> ② 「流体燃料槽里面的流体……必须要像精致存储一样是实打实的流体的纹理，而不是这样子白色的」；
> ③ 「能量槽就保持一致就可以了」。
>
> 落地版本：`1.2.4`。相关自检：`tools/selfcheck_round147_gui_arrow_fluid.py`（32 项）。

---

## 一、「箭头」到底是什么：旧火焰 uv 在资源包底图上抠错位置

旧 `CombustionGeneratorScreen#drawFlame` 用 **1.20.1 时代**的硬编码 uv 从
`minecraft:textures/gui/container/furnace.png` 里抠火焰：

```java
// 旧代码（已删除）
guiGraphics.blit(FURNACE_TEXTURE, x, y, 176, 0, 14, 14, 256, 256);
```

问题有两层：

1. **1.20.2 起原版把熔炉火焰 / 进度箭头拆成了独立 sprite**
   （`textures/gui/sprites/container/furnace/lit_progress.png`，
   `AbstractFurnaceScreen` 改用 `blitSprite`）。`furnace.png` 里 `(176, 0)` 这块已经不再是火焰；
2. 用户整合包启用了 **Create Style Interface** 资源包，它把整张 `furnace.png` 重画成 Create 风格
   （棕色面板），并在 `(176, 0)` 附近画了「白箭头」——所以旧代码抠出来的就是截图里那个
   **「棕色方块 + 白条箭头」**。

修复：改用 **GUI sprite 管理器里的 sprite**，资源包覆盖 sprite 时自动跟着换图：

```java
private static final ResourceLocation FLAME_SPRITE =
    ResourceLocation.withDefaultNamespace("container/furnace/lit_progress");
...
TextureAtlasSprite sprite = Minecraft.getInstance().getGuiSprites().getSprite(FLAME_SPRITE);
float tint = menu.isWorking() ? 1.0F : 0.35F;
guiGraphics.blit(x, y, 0, 14, 14, sprite, tint, tint, tint, 1.0F); // 带顶点色的重载
```

> 压暗为什么不用 `guiGraphics.setColor(...) + blitSprite(...)`：翻 `GuiGraphics` 字节码后确认
> 无色的 `blitSprite` 重载走 `innerBlit(..., POSITION_TEX)`，**根本不读** `RenderSystem.setShaderColor`；
> 只有 `blit(x, y, z, w, h, sprite, r, g, b, a)` 这个重载会写 `POSITION_TEX_COLOR` 顶点色。
> 用 `setColor` 压暗实测「看起来没压」，所以最终改用带颜色参数的 blit。

不工作时用同一枚精灵压暗，位置仍是 JEI 燃烧配方的可点区域。

## 二、顶部布局重排：四组元素一字排开

旧布局（1.2.3）：4×4 燃料格 8..80，罐 96..112、能量条 120..136（都只有 51 高），
火焰孤零零放在 146,18 —— 右侧一大片空灰，火焰还和两条「条」不在一个垂直中线上，观感散。

新布局（`CombustionGeneratorSpec` 是唯一事实来源）：

| 元素 | x 范围 | y / 高 | 说明 |
| --- | --- | --- | --- |
| 固体燃料 4×4 | 8..80 | 18 / 70 | 第 146 轮的 16 格不变 |
| 流体罐 | 94..110 | 18 / 70 | 宽度 16，与能量条同宽同高 |
| 火焰 | 124..138 | 46 / 14 | 落在 70 高条的垂直中线上 |
| 能量条 | 152..168 | 18 / 70 | RS 原版 sprite 本身就是 16×70，正好整幅可用 |

- 三处间距**统一 14px**，左右留白**各 8px**（全部由常量推导，自检 A1–A7 会算）；
- 罐 / 能量条高度 = 70 = 燃料格 4 行的实际高度（4×16 + 3×2），三组上下对齐；
- 阅读顺序：**固体燃料 + 流体燃料 → 燃烧 → 电力**，从左到右。

> 能量条本身**没有改**：仍是 `RsccEnergyBar`（RS 原版 `ProgressWidget`，1px 黑框 + `#2C2C2C` 槽底），
> 与范围充电器 / 降解室发电机 / FE 能量立方完全同源 —— 对应「能量槽保持一致就可以了」。
> 只是高度从 51 变成 70（RS sprite 天然 16×70，之前 51 只用了中间一段）。

## 三、流体罐改成 RS 同款「真流体贴图」

旧实现（1.2.3）：

```java
int tint = IClientFluidTypeExtensions.of(fluid.getFluid()).getTintColor(fluid);
int color = 0xFF000000 | (tint & 0x00FFFFFF);
guiGraphics.fill(x, y + height - filled, x + width, y + height, color); // 一条 tint 纯色柱
```

柴油 / 汽油这类流体的 `tint` 是白色（纹理本身带颜色），所以界面里就是**一根白条**，和精致存储 /
JEI 里看到的流体图标完全不是一回事。

新实现（`drawTankFluid`）照抄 RS `AbstractFluidRenderer` 的顶点画法：

1. `IClientFluidTypeExtensions#getStillTexture(fluid)` 取 still 贴图（资源包 / 模组流体自动生效）；
2. `getTintColor` 取 tint，写成 `POSITION_TEX_COLOR` 顶点色（alpha 强制 255，RS 同口径）；
3. **16×16 从罐底向上平铺**，顶部不足一格时只采该贴图的「底部若干行」，保持平铺连续、不纵向拉伸；
4. 贴图缺失的自定义流体仍保留 tint 纯色兜底。

### 渲染顺序的坑

液体是直接用 `Tesselator` + `BufferUploader` 画的（RS 同款），而背景贴图 / 槽底是
`GuiGraphics` 的**缓冲**绘制。若直接画，液体先落屏、缓冲里的槽底后刷，会把液体盖掉。
因此 `renderBg` 里在画完背景 + 罐槽底 + 能量条槽底之后显式调用一次 `guiGraphics.flush()`，
再画液体与火焰（自检 C5 盯这条）。

## 四、自检清单（`tools/selfcheck_round147_gui_arrow_fluid.py`）

- A1–A7：新布局的坐标 / 间距 / 同高 / 中线全部由常量推导；
- A8：旧坐标（96 / 120 / 146 / 51）不许残留；
- B1–B4：火焰走 `blitSprite(container/furnace/lit_progress)`，不再有旧 `furnace.png` uv；
- C1–C8：真 still 贴图 + 顶点色 + 16px 平铺 + 先 flush + 不再有纯色柱；
- D1–D4：能量条仍是唯一的 `RsccEnergyBar`；
- E1–E3：旧火焰 uv、纯色柱、不 flush 三个反例都会被判负。
