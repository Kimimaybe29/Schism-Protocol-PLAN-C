此为实验性的溜溜梅许愿项目，不建议用于生产环境

# Schism Protocol - PLAN C · 独立 JVM

每位玩家在独立 Minecraft 进程里运行，保留自己的世界连接、模组状态和存档。选人时移交的是**可见窗口**和键鼠控制，不搬运玩家对象，不重新登录。后台仍继续运行原版物理和网络逻辑。

这是 **Windows 窗口模式**的 Fabric 原型。它会为每个进程创建窗口，但稳定后只显示一扇；不是视频串流、分屏、账号登录器或无头客户端。

## 安装和快捷键

1. 在启动器中为每位玩家创建**独立游戏目录**，不要共用 `saves`、`config`、地图或 Baritone 缓存。每份使用 Minecraft Java **26.3**、Java **25**、Fabric Loader **0.20.1**、Fabric API **0.166.2+26.3**，安装同一个 `build/libs/schism-protocol-plan-c-0.2.0+26.3.jar`，无需 Tandem。此 Mod 不读取、代理或管理登录凭据。
2. 从启动器默认图形后端开始；本次双人自然世界实测使用 OpenGL。若遇到显卡启动异常，单独切换该实例的图形后端重试，不需要修改系统设置。先启动 A，再启动 B；B 资源加载时可能短暂可见，加入控制组后会隐藏。点击当前窗口给它键鼠焦点。
3. **Z**：切换到下一个已启动的实例。**F6**：打开选择器；按 F6 或方向键选人，Enter 确认，Esc 取消。**F3+F6**：释放 F3 时确认当前选择。**Ctrl+F6**：查看已启动的实例，可用同一选择器切换；启动/退出实例仍通过外部启动器。
4. 使用多组时，给组内每个客户端相同的 JVM 参数，例如 `-Dschism.group=lab`；省略时为 `default`。组名只接受 1–32 个英文字母、数字、下划线和连字符。

只在自己的环境或明确允许多账号的服务器使用。初次加入前可短暂看到多个窗口；稳定后的切换先隐藏旧窗口，再显示新窗口。如果 Windows 没有转移鼠标焦点，点击新窗口一次。后台玩家仍可受伤、死亡或掉线；已经手动暂停的独立世界不会被强制恢复。仅在窗口模式切换。

## 实现说明

- `PlanC.java`：Fabric 客户端入口，通过 SDL3 只显示/隐藏本进程窗口，在切走时释放键鼠。
- `Board.java`：同一操作系统用户下，各进程通过 `.schism-c-<组名>.v2` 文件协调；记录槽位、登录显示名、游戏目录摘要和心跳，无监听端口、远程命令、凭据或世界数据。内核文件锁会在进程退出时自动释放。旧进程确认 SDL 隐藏后才移交显示权。旧进程卡住且仍持有窗口时不会擅自显示第二扇窗口；结束卡住的实例可恢复。使用本机磁盘，不要把控制板放到网络位置。
- `SwitchScreen.java` 和 `mixin/`：Tandem 风格快捷键和不暂停的选择器；隐藏时阻止失焦自动暂停、限制后台帧率，不影响已有更低的限制。
- `src/test`：单独的测试 Mod 和启动器；发布 JAR 不包含建世界、离线连接、自动操作或监听代码。

## 构建和复测

PowerShell，仓库根目录：

```powershell
.\gradlew.bat build
.\gradlew.bat verifyClients
```

首次需要官方 Gradle、Fabric 和游戏依赖；缓存后可追加 `--offline`。实机联调启动两个游戏进程，每份测试堆上限 1,792 MiB；不要在内存紧张时运行。在本机直接启动的早期尝试中，Vulkan 和 OpenGL 都出现过资源加载时的 `jvm.dll` 原生异常 `0xC0000005`。标准 Loom 启动宿主并在另一份隔离目录启动访客是本次通过的实测路径，未更改系统驱动或游戏主配置。

`build` 包含跨 JVM 的 IPC 验证：活性、同组、后台不能抢焦点、旧窗口隐藏确认、轮换和异常退出时的接管。

`verifyClients` 只使用 `build/pairs/pair-*/A`、`B` 两份临时开发实例。A 建立默认自然生成的 Overworld，种子 20261214；测试夹具只把集成服务器绑定到 IPv4 回环地址 `127.0.0.1` 的临时端口，B 用独立开发身份正常走 Minecraft 连接流程；不向局域网广播，不登录真实账号。两名玩家一起留在同一服务端至少 120 秒；测试交替通过 Z、F6/确认切换，核对客户端的 SDL 窗口、玩家对象、渲染摄像机、热栏物品、生命值与自己的物品栏菜单。测试会先把玩家放到合适的天然地面、设置测试用区分物品和生命值；之后通过原版输入状态实现移动、跳跃和持续攻击，服务端检查天然方块实际消失并有对应玩家的挖掘统计。不会用 `setBlock` 模拟挖掘。测试结果和世界数据不提交。

### 用标准 Loom 启动宿主的复现办法

如果一键测试在本机启动阶段退出，先从仓库目录运行前一条命令，然后在另一终端从同一目录运行后几条。用全新测试 ID；不要复用已经有世界的目录。

```powershell
# 终端 1（标准 Fabric Loom 客户端）
.\gradlew.bat --offline -PloomSoakId=verify-c runClient

# 终端 2（等宿主日志显示 Private TCP bound only to 127.0.0.1）
& "$env:JAVA_HOME\bin\java.exe" -cp build\classes\java\test io.schism.planc.PairLauncher `
    build\test-client-path.txt build\pairs "$env:USERPROFILE\.gradle\caches\fabric-loom\assets" `
    build\pairs\pair-loom-verify-c
```

[本轮实机验收数据](VALIDATION.md)

## 现有本机服务器联调

要连接已运行的服务器而不是新建集成世界，请使用[双 JVM 五分钟复测说明](EXISTING_SERVER_TEST.md)。该夹具只连接 127.0.0.1:25565。

## 当前边界

暂未针对公开服务器、真实账号、第三方整合包、Baritone、Xaero、独占全屏或其他显卡验证。后台限帧不释放已分配的堆或显存，也不等于静音。没有做切换延迟基准。Ctrl+F6 是进程列表，而非 Tandem 的账号管理器。

## 实机日志摘录（2026-12-14）

Minecraft 26.3 / Fabric，Windows，默认 Overworld，种子 `20261214`。以下为本地 `server-result` 与两份 `result.txt` 的验收字段，省略 UUID，数值保留必要精度。实测用标准 Fabric Loom 启动 A、独立 JVM 启动 B，仅通过 IPv4 回环连接。

```text
server: minecraft:overworld seed=20261214 noise generator elapsedMs=120230 switchAcks=12 serverSamples=488 serverTickDeltas=2435,2435
server: bothAttributedMinedBlocks=true (1,64,36) minecraft:grass_block; (18,65,38) minecraft:snow
A: elapsedMs=120297 switchHudChecks=7 identityUnchanged=true horizontalMovement=2.4955 jump=1.2000 inventoryOwner=true
B: elapsedMs=120268 switchHudChecks=7 identityUnchanged=true horizontalMovement=2.4656 jump=1.2522 inventoryOwner=true
```

12 次交接均先隐藏旧窗口、再显示新窗口。原自写启动方式曾在资源加载阶段报 `jvm.dll / 0xC0000005`；改用上述宿主启动方式后通过。详见 [VALIDATION.md](VALIDATION.md)。

## 现有本机服实测摘录

完整记录见 [VALIDATION_EXISTING_SERVER.md](VALIDATION_EXISTING_SERVER.md)。两名玩家连续同服 **300.012 / 300.003 秒**，在两套 JVM 间切换 **15 次**，镜头与原版 GUI 抽查 **23/24**。每人完成四段 W、四段 S，每段至少 **15 秒**；C1 到访 **11** 个区块并挖掉一块草方块（服务端下发的挖掘统计确认）。C2 到访 **4** 个区块，离加入点最远 **9.266 格**；补测未改善移动范围，本轮未挖掘。
