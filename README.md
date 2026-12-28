<p align="center">
  <img src="assets/flight.png" width="100%" alt="Elytraverse · 翼途，一条飞越雪山和湖泊、落在小屋旁的航线">
</p>

<h1 align="center">翼途 · Elytraverse</h1>

<p align="center">
  <strong>选好落点，剩下的路交给鞘翅。</strong><br>
  Minecraft Java 1.21.1 / 1.21.11 / 26.2 / 26.3 / 26.4 / 26.4.1　·　Fabric　·　单人世界
</p>

<p align="center">
  <a href="README.en.md">English</a>　·　
  <a href="docs/user/guide.md">飞行手册</a>　·　
  <a href="docs/developer/build.md">从源码构建</a>　·　
  <a href="research/README.md">飞行研究</a>
</p>

从矿洞口起飞，越过山脊，回到几千格外的家。**翼途**会帮你起跳、展开鞘翅、使用烟花，最后减速落地。飞行时可以自由转动视角看风景，临时想换个目的地，也不用先降落。

### 第一次起飞

将与你的游戏版本匹配的 **Elytraverse** 和 [Fabric API](https://modrinth.com/mod/fabric-api) 放入 [Fabric](https://fabricmc.net/use/installer/) 实例的 `mods` 目录。还没有 JAR？[从源码构建](docs/developer/build.md)。穿好鞘翅，带上普通烟花，在开阔处站稳。

| | 操作 |
| --- | --- |
| **记下一个地方** | 按 <kbd>G</kbd>，在「地点」里保存当前位置或输入坐标。 |
| **出发或改道** | 按住 <kbd>&#96;</kbd>（Esc 下方），滚动选点，松开确认。短按可搜索地点。 |
| **接回控制** | 双击 <kbd>左 Ctrl</kbd>。只想退出选点，按住选点键时按 <kbd>Esc</kbd>。 |

> **自动飞行有风险，仍可能撞墙、摔伤或损失物品。** 翼途只能在有限时间内检查已加载的地形，无法保证每次都能安全抵达。请选头顶和前方都开阔、远离岩浆和悬崖的地方起飞，第一次先飞向看得见的宽阔落点。飞行会消耗烟花和鞘翅耐久，请留在电脑前，随时准备接管。

### 飞出视距，也能找到回家的路

**目的地还没加载？** 保存坐标就能出发。翼途会根据当前速度和眼前的地形试飞一小段，沿途读入新地形，再决定何时爬升、绕行和制动。目标区块加载后，如果原坐标被挡住或脚下没有支撑，翼途会先尝试在目的地附近找地方落脚。

**想把烟花留给回程？** 在策略里设置使用上限，或在主世界开启「长距节省」，利用俯冲和拉升延长滑翔距离。普通烟花放在背包里就能用，需要时也可以更换备用鞘翅。

**已经在飞？** 等烟花推力结束、滑翔稳定后，照常选点就能开始导航。途中改道会先检查新航线，预检失败就继续原航程。

---

正式版支持未开放局域网的单人世界。26.2 测试版还提供[联机试飞](docs/user/guide.md#联机试飞)。复杂洞穴里可能找不到通路。[使用边界与常见问题](docs/user/guide.md) · [参与开发](CONTRIBUTING.md) · [GPL-3.0-only](LICENSE)
