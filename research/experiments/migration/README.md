# 迁移对照

[研究索引](../../README.md) · [冻结数据](baseline.csv) · [复核工具](../../../tools/verify_baseline.py)

对照来自 Elytra Lab 0.31.0 的发布 JAR，在独立仓库迁移时生成。七个静态规划任务和四个固定操纵回放均为合成输入。从仓库根目录[完成构建](../../../docs/developer/build.md)后运行以下命令即可独立对比。

```sh
python tools/verify_baseline.py platforms/fabric/mc-26.2/build/libs/elytraverse-0.2.0+mc26.2-fabric.jar
```

验证器比较退出码、终止状态、规划的模拟步数，以及标准输出按 LF 换行后的 SHA-256。规划任务输出完整操纵，回放任务输出逐拍 CSV。运行毫秒数随环境变化，不进入指纹。五条静态航线通过，低顶任务拒绝，长距任务耗尽静态搜索预算。后者可用于对照专用长距策略。四条回放包含两条成功和两条按预期失败的航线。

输入从 [testing/scenarios](../../../testing/scenarios/) 读取。新增研究样例时另建目录，保留这组输入。需要评估算法变化时可用 `--csv` 输出候选结果，逐行解释变化，避免把新结果直接当作历史数据。

这组对照只覆盖可复现的离线行为。游戏时序、设置、装备交换和视角恢复由[客户端测试](../../../docs/developer/testing.md)另行验证。
