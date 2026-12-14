# PLAN C：已有本机服务器的五分钟复测

这里只测试用户已运行的 **127.0.0.1:25565**，不会启动服务器、改配置或白名单、发管理命令、变更游戏模式、使用实际账号凭证。测试名字为 `SchismC1`、`SchismC2`，每个名字一个完整 Minecraft JVM 和独立临时目录。两名玩家须能按服务端既有访问规则进入生存模式。若任何一方拒绝登录，不会换名字或试图绕过限制。

## 启动

只运行在有授权的独立测试环境；游戏活动和玩家数据由**已有服务器**维护。测试会让玩家跑动、跳跃，并在离初始点足够远、附近未观察到建造痕迹时，每人尝试破坏至多一个普通天然方块，所以现有测试世界可能留下真实改动。它不会攻击实体，不会回滚方块。不要在生产或他人的存档中运行。

在已安装 JDK 25 的 Windows PowerShell 中，从仓库目录开始：

```powershell
.\gradlew.bat --offline --no-daemon --max-workers=2 -PexistingSoakId=localhost-check runClient
```

等第一个客户端报告 `Own survival join verified`，从另一终端启动第二个；若第一个按策略被拒绝则停止，不启动第二个。每次使用新的测试 ID。

```powershell
& "$env:JAVA_HOME\bin\java.exe" -cp build\classes\java\test io.schism.planc.PairLauncher `
  build\test-client-path.txt build\pairs "$env:USERPROFILE\.gradle\caches\fabric-loom\assets" `
  build\pairs\pair-existing-localhost-check
```

## 证据和边界

- 每个客户端在自己的单调时钟上持续观测至少 300 秒；全程核对同一回环连接、另一个测试身份的在线玩家信息、Overworld、各自原玩家对象。不会读或输出其他账号的数据。
- 实际借助 Z / F6 选择、SDL 窗口状态、当前渲染摄像机和原版热栏/血量/背包菜单核对身份。
- W 和 S 各为一次 15 秒连续按住，非连点；每次只驱动当前可见实例。输出实际移动距离、连续采样的按键 tick、路过的区块编号数量、玩家所在已加载区块数量和客户端缓存的新增区块数据统计。客户端能看到区块数据到达，不足以断定这些区块是服务器刚生成还是从磁盘载入。
- 只通过原版方块破坏路径操作，不伪造方块数据；服务端下发的本人挖掘统计增量和该块消失同时成立，才标记为归属确认。无法安全触及普通方块、遇到保护或统计未回传时，写 `PARTIAL`，而不是宣称成功。
- 原始输出保存在 `build/pairs/pair-existing-*/`，其中 `result-A`、`result-B` 是去掉环境和其他玩家信息的状态摘要，`failure-A` / `failure-B` 是提前退出原因。不提交日志、账号数据或游戏目录。

**本轮状态：** 已完成现有服务器五分钟实测，详见 [VALIDATION_EXISTING_SERVER.md](VALIDATION_EXISTING_SERVER.md)。此前隔离集成世界两分钟测试仍见 [VALIDATION.md](VALIDATION.md)。


### 可选：C2 定向移动补测

这是约 110 秒的独立补测，不替代五分钟主测试。C1 只验证切换和原版 GUI，不移动也不挖掘；短航点仅用于 C2。沿用上述两个终端的步骤，换一个全新 ID，终端 1 对 `runClient` 另加 `-PexistingTargeted`，终端 2 执行启动命令前设置 `$env:SCHISM_EXISTING_TARGETED = '1'`。两端必须使用同一补测目录。若不再运行补测，请移除此环境变量。
