# LoveOFSzh 结构与约定

Minecraft Forge 1.20.1（47.4.18）mod「永爱之刃 / silent_love_sword」。本文按 TaiChiSword 的写法记录
**每个包管什么、方法该住哪个类、以及改之前必须知道的硬约束**。

## 构建

```
./gradlew compileJava     # 最快门禁，基线约 13s
./gradlew jar             # 产物 build/libs/LOS-<mod_version>.jar，约 15s
gradle.properties 里 org.gradle.java.home 钉死 zulu-17：
```
本机 `JAVA_HOME` 是 Zulu 25（class file 69），Gradle 8.8 的 Groovy 静态分析读不了它——
**build.gradle 只要改动一次，连 `gradlew help` 都会炸**。换机器只改那一行。
另：`./gradlew clean` 之后**第一次**构建必定失败（mapped-MC 产物在 build/ 下被清掉），再跑一次即过。

## 包职责

| 包 | 管什么 |
|---|---|
| `service/` | 只放 ModLauncher / FML 的 SPI 接線：`TransformService`（ITransformationService + ILaunchPluginService）、`LOSEarlyWindowProvider`（ImmediateWindowProvider，最早启动的一批代码）、`LOSModLocator`、`ServiceGuard`；另有 `LOSEventBus`（会吞事件的 EventBus）和 `LOSModDisabler`（把别人 mod 的方法体改成空壳的 ClassFileTransformer）—— **这两个全仓零引用**，从 `util/Util` 的内部类独立出来只是按职责安置，删不删等你拍板 |
| `bytecode/` | 字节码引擎：`MixinNext`（自研注解式织入，替代 Sponge Mixin）、`ClassFixer`、`ClassStruct`、`Helper`（trusted Lookup / Unsafe / VarHandle 的共享入口）、`FastStack` |
| `jni/` | Java↔Native 门面：`NativeUnsafe`（native 自实现的 Unsafe/反射，绕过 Java 层拦截）、`JSNI`（自旋桥）、`LOSNativeBridge`、`LOSNative`（窗口保护 **加** 原生攻击 / GDI 守护开关：`setNativeAttackMode` / `setGdiGuard` / `NativeAttackMode` / `DisableWindowEnabled`）、`LOSAmhBridge`、`LosResDec` |
| `core/` | 运行期控制：`LOSCore`（Anti-Unsafe/Reflect/MethodHandle/Exec 注入、设置、帧接管、MixinPro 重注入）、`LOSThread`（threadSafe / threadKey **加守护线程环 guardThread**）、`LOSNetwork`（同步通道 + `SynchedBool` / `LambdaPacket`）、`LOSTimeStop`（时间冻结：dayTime / gameTime / LevelData / 实体插值） |
| `util/` | **没有 `Util.java` 了**（2026-09-26 拆完，3424 行归零）。`EntityUtil`（5371 行）= 实体域的一切：Attack / Defense 两条主路径、裸调用层与 `MN_*`/`PT_*` 名字表、实体表与索引、终止与生死簿、owner 登记、各种标记表；`ClassTool`（580 行）= klass 字读写、换体、隐藏类定义、`UNSAFE` 与字段偏移；`UseAnimExtension` = 物品动画扩展点。对照 TaiChiSword：它的 `util/` 也只有这三个文件 |
| `client/` | 渲染与界面，外加 `LOSClient`：客户端开关（BlockGUI / FakeBlood / ALLOWED_SCREENS / 强制死亡屏）和鼠标、FOV、开屏判定这些只在客户端成立的 helper |
| `recode/` | 重写/MC 里同名角色的替身：`LOSEntityGetter`（包表：改它露出什么）、`LOSEntityGetterAdapter`（换 klass 顶替 MC 的实体表实例）、`client/`、`server/` |
| `mixin/` | `Mixins.java` —— 157 个 `@LxMixinPlus` 钩子的宿主类，由 `MixinNext` 扫描织入 |
| `item/ entity/ init/` | 面向游戏的物品、实体、注册 |
| `com/lx/obf/` | 反篡改运行期支持（`LOSGuard`、`LOSIntegrity`），**不是**构建期工具 |

找方法该住哪儿：**改实体行为 → `EntityUtil`；改类 / 字段 / klass → `ClassTool`；线程与守护 →
`LOSThread`；时间停止 → `LOSTimeStop`；收发报文 → `LOSNetwork`；只在客户端成立的事 → `LOSClient`；
启动期与 SPI → `service/`。** 全仓现在只剩一条 `import static ...EntityUtil.*`（在 `Mixins` 里），
其余跨类调用一律写类名 —— 原先 `Util` / `EntityUtil` 各挂一条 `import static Util.*` 的胶水已断开。

## 四条硬约束

1. **换 klass 要求源类与目标类实例布局逐字节一致。** 多一个字段就是越界写：GC 会按目标类
   布局把邻居对象的字节当成引用去 mark，实测直接崩 JVM。所以能被 `ClassTool.replaceClass`
   换体的类必须**零新增实例字段** —— `LOSEntityGetterAdapter` 为此不存 `level`，
   "该露面的人"只能凭空点名。
2. **`srg` 映射表是按引用生成的，不要提交全量表。** 全量 `src/main/srg/srg-mappings.tsrg`
   （9.1 MB / 212,139 行）只是构建输入；`generateSrgMethodMap` 扫源码字符串字面量裁成
   1.29 MB 写到 `build/generated/srgmap/com/lx/loveofszh/bytecode/`，`MixinNext.loadTSRG()`
   读的就是这份。任务末尾有覆盖断言：源码写死的 SRG 名只要全量表里有，裁剪表必须有，少一个直接 fail。
   开发期 `runClient` 前 `stageSrgForDev` 会往 `run/` 放一份全量表，供游戏内 Java 编辑器双向改名。
3. **完整性签名由构建产出，不再有混淆器。** `META-INF/los_obf/signature.sig` 由
   `build.gradle` 的 `signJarInPlace`（挂在 `reobfJar` 之后）写入：每个 `com/lx/**.class`
   （≥64 B）算 SHA-256，按 `<path>|<hex>` 组表，再用
   `SHA-256(SEED ‖ name ‖ be32(block))` 密钥流加密。这个 SEED 与 `LOSIntegrity.SEED`、
   native `DEC_SEED` 三处必须逐字节一致，改任何一处要同时改其余两处。
   签名缺失时 `LOSIntegrity.verify()` 是"跳过"，不是失败。
4. **Java 侧改包名，必须同步 `src/main/native/los_klass_guard.cpp`。** 那 14k 行 C++ 里写死了
   149 个 `Java_com_lx_loveofszh_<包>_<类>_<方法>` 导出符号和一批 `FindClass`/描述符字符串；
   包名一错，按名解析与 `g_rebindEntries` 的 `RegisterNatives` **两条路同时静默失效**
   —— 编译、打包、`verifyDllInJar` 全都绿，但 native 层是死的。上一轮包结构对齐就漏了这一步
   （`service/NativeUnsafe`→`jni/`、`ReClasses/Client`→`recode/client`、`renderer/`→`client/render/`
   等 58 处，含 `DefineClass("…nativebridge.LOSAmhBridge")` 与字节码 `this_class` 不一致）。
   现在由 `./gradlew verifyJniBindings` 兜住（`processResources` 已依赖它，即每次打包都跑）。

## 约定

- **两条路各写一遍是故意的**：实体表有"包表"和"换 klass"两条路，攻防也走多路冗余
  （左键、右键、`useOn`、Forge 事件、`Player#attack` 上的钩子全调同一入口）。一份被改掉，另一份还在。
- Unsafe 一律走 `Helper.getUnsafeInstance()`：**native 自实现优先**，其次 trusted VarHandle，
  最后才是反射。谁最早拿到谁占住缓存（IWP 比任何 mod 的 service 都早，可用 `Helper.publishUnsafe`）。
  不要在别处再写 `getDeclaredField("theUnsafe")`。
- 启动/防御模块的失败策略：失败只放弃那一步，绝不把游戏启动带崩（见 `Loveofszh.step(...)`）。
- 新增能力优先并入现有类，别为了"看起来分层"新建类；新类只在该类管的事别人都不管时才建。
- **配置只在 `service/LOSConfig` 读一次**（IWP 字段初始化时解析 `los.ini`，此后全仓读快照，
  不再各自打开文件）。加键改键一律改 `LOSConfig.CONFIG_META`。被 native 消费的键
  （`anti-exec`、`disable-gdi`、`disable-window`、`bind-swap-buffers`、`verbose-log`、
  6 个 `native-*` / `hook-*`）**不能改名或合并**——DLL 里是按字面 `strcmp` 读的，改了
  Java 侧看不出来、native 侧直接静默失效。完整清单见 `LOS_INI.md`。

## Sponge Mixin 已完全弃用

157 个钩子全走自研 `MixinNext`（`@LxMixinPlus`），**不再注册任何 Sponge Mixin**：
`src/main/resources/loveofszh.mixins.json` 已删（原本 `mixins`/`client` 两个数组都是空的、
引用的 `loveofszh.refmap.json` 从不存在、manifest 也从未写过 `MixinConfigs`）。
`build.gradle` **从来没有** Sponge Mixin 依赖——运行期能用到 `org.spongepowered.asm.*`
是因为 Forge 1.20.1 自带，不是我们引入的。

**⚠️ 源码里剩下的 37 处 `org.spongepowered` 字串不是残留，删了会出事**，分两类：

1. **`nuke*` / `prune*` 系列的白名单**（`LOSEarlyWindowProvider` 34 处、`LOSAmhBridge` 2 处）:
   `className.startsWith("org.spongepowered.")` 是**豁免条件**——让 Mixin 的
   ClassFileTransformer / transformation service / launch plugin 躲过清洗。
   删掉 = 连 Forge 自己和其他所有 mod 的 Mixin 一起炸。
2. **`TransformService` 的 `ClassInfo.forName()` 预注册**（L194-200）:
   `LxEntity` / `NinetyOneWither` 实体注册后会被 `setClassName` 伪装成
   `net.minecraft.world.entity.animal.Cat`，改名后 Sponge 预处理器按原名 `forName`
   会 ClassNotFound（2026-08-19 22:55 生产实测崩溃）。这里是提前把 `ClassInfo`
   塞进 Mixin 全局缓存。删掉 = 那个崩溃复现。

## 现在的欠账

- **`LOSAsmGuard` 已删除，ASM 守卫改由 `LOSCore.enableAsmGuardJava()` 实现**（2026-09-26）。
  旧实现往 `ClassReader.accept` 头部插 `INVOKESTATIC LOSAsmGuard.guard()V`，但 ASM 9.9 在
  SERVICE 层、它的类加载器解析不了 MOD 层的 LOSAsmGuard，**每次 `accept` 都抛
  NoClassDefFoundError 被调用方吞掉：守卫零保护，日志刷 `[LOS] class load error`**。
  新实现与 Anti-Reflect/Unsafe/Exec 同一套机制（`insertEnemyCheckIfAbsent` 只引 java.base，
  守卫 Function 走 `FastStack.newGuard`），目标 `ClassReader.accept` / `ClassWriter.toByteArray` /
  `ClassNode.accept`，silent 模式（拦截返回默认值不抛异常）。**尚未实机验证。**

- **游戏内实测全欠**：拆 `Util` 这一轮（守护线程环、裸调用层、实体生死簿、时间冻结、同步通道、
  客户端开关、原生开关、隐藏类/偏移，共 8 个提交）只有编译与产物指纹作证据：`jar` 签名 168 个类、
  逐字节 DLL 校验、srg 覆盖断言、`javap` 逐类比对搬前搬后成员数。**没有跑过一次游戏**。
  最需要实测的是：出手四条路、Defense、实体表三条规矩（两条路各一遍）、`say @e`、
  `ClassTool` 的 `USE_COMPRESSED_KLASS` 日志、`Unsafe obtained via NativeUnsafe`、
  守护线程被 `Thread.stop()` 之后还能不能自愈（`LOSThread` ↔ `ServiceGuard` ↔ `guardThread` 三方互看）。
- **`LOSEventBus` / `LOSModDisabler` 全仓零引用**：一个没人 `new`，一个没人 `addTransformer`。
  它们从 `util/Util` 的内部类独立成 `service/` 下的两个文件，但**没有删** —— 这属于对抗能力，
  删不删你定。
- **`LoveOFSzhSword.java` 会被你的 IDE 回写成旧版**：本轮至少两次（11:32、11:42）我改完的引用
  被编辑器保存的旧缓冲覆盖，表现为 `import com.lx.loveofszh.util.Util;` 和
  `Util.NativeAttackMode` 复活、构建变红。改完这个文件请在 IDE 里做一次
  Reload from Disk / Synchronize，别直接保存缓冲。
- `SetHealthItem` 的 17 处"探测静态 float/boolean 单参 LivingEntity setter"已收成
  `hasLivingEntitySetter(Class)`（5245 → 5048 行；净减 197 = 折叠省 225 行减去 helper 自身 28 行）。
  **另有 2 处故意没并**：那里的判据只认 `float` 返回值，比这条窄，并进去会让返回 boolean 的
  setter 也被判命中。
- `TestAttackItem.replaceOne` 的 66 个 `isAssignableFrom` 分支**未表驱动**，且已确认
  **顺序是有意义的**：原写法是 `if` + 65 个 `else if`，第一个命中即定案（`EnderDragon` 与
  `EnderDragonPart` 的先后、末尾 `LivingEntity → ArmorStand` 的兜底都依赖顺序）。
  若要改，必须用保序结构（按声明顺序遍历的数组/LinkedHashMap）+ 一个"直接放过"的哨兵值
  （`EnderDragonPart` 那支是 `return`），并保持链尾 `ClassTool.replaceClass` →
  `replaceEntityType` → `refreshEntityData` → `clearAI` 的顺序。收益约 121 行观感，
  我评估后没在本轮做。
- `Game` 内 Java 编辑器（`client/gui/`，3,500 行 + 打进 jar 的 Vineflower/ECJ）仍是可达入口，
  未加发布期开关。
- `mixin/Mixins.java.new`（2545 行的另一版本）留在树里不入库、不删除，等定夺。
- 13 个 SRG 名（`f_36406_ f_8414_ f_8846_ m_31140_ f_64077_ f_19731_ m_156837_ f_37695_ f_9546_ f_8244_` 等）
  连全量表都不存在，是陈旧或从他 mod 抄来的死名，构建每次都会打印。
- TaiChiSword 侧同源隐患未修：它不是 git 仓库；它的 `build.gradle` 直接引用
  `java.util.zip.ZipFile` / `java.security.MessageDigest`，在本机 JAVA_HOME=Zulu 25 下同样会让
  Gradle 8.8 无法配置；`MIXINKIT.md` 承诺的 `mixins.taichisword.json` 并不存在。
