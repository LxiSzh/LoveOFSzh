# LoveOFSzh 代码审查报告

> 审查模式：只读（Read-Only），未修改任何文件
> 审查日期：2026-09-26
> 审查基线：`a032bcb`（HEAD，工作区有 5 个文件未提交）
> 代码规模：93 个 Java 文件 / 45,349 行 + 原生 C/C++ 约 70 万字节

---

## 0. 结论先行

| 项目 | 结论 |
|---|---|
| **屎山评级** | **8.6 / 10 —— 「重度屎山 / 结构性重构区」** |
| 最严重文件 | `item/SetHealthItem.java`（单方法 4645 行） |
| 最危险缺陷 | `Util.LambdaPacket` —— 网络包直接 `Class.forName(...).invoke()`，可被任意客户端远程代码执行 |
| 最大系统性债务 | 983 个空 `catch`（占全部 catch 的 69%）、零测试、跨层循环依赖 |
| 一句话判断 | **这不是"写乱了"，是"靠堆冗余对抗对抗"堆出来的产物。架构层面的包划分其实在认真做（近期 14 次重构提交可证），但函数级和方法级的复杂度已经失控到无法维护。** |

---

## 1. 项目整体结构与模块划分

### 1.1 物理结构

```
LoveOFSzh/
├── src/main/java/com/lx/loveofszh/   93 个 Java 文件 / 45,349 行 ← 主体
├── src/main/native/                  los_klass_guard.cpp (688 KB) + patched_unsafe.h (384 KB)
├── src/main/resources/               含 LOSDllInjector.exe、los_klass_guard_x64.dll
├── src/test/                         【空目录，零测试】
├── src/main/obf/                     混淆器独立 sourceSet（已停用，残留）
├── build.gradle                      488 行
└── 根目录遗留                         18 个 .sed/.awk/.pl/.txt 重构脚本残件（未入库）
```

### 1.2 模块划分（按 STRUCTURE.md 声明 + 实测）

| 包 | 文件数 | 行数 | 声明职责 | 实际状况 |
|---|---:|---:|---|---|
| `service/` | 4 | 7,478 | ModLauncher/FML SPI 接线 | ✅ 职责单一，但两个文件就占 7,211 行 |
| `util/` | 4 | 7,060 | 无状态工具 + 实体攻防 | ❌ `EntityUtil` 5,290 行实际是"所有业务逻辑的垃圾桶" |
| `client/` | 28 | 8,561 | 渲染与界面 | ⚠️ 含 3,500 行游戏内 Java 编辑器（非游戏功能） |
| `item/` | 9 | 6,317 | 物品 | ❌ `SetHealthItem` 单文件 5,049 行 |
| `core/` | 2 | 3,427 | 运行期控制 | ⚠️ 两个文件各约 2,800 / 619 行 |
| `entity/` | 14 | 3,804 | 实体 | ⚠️ `NinetyOneWither` 1,715 行 |
| `bytecode/` | 6 | 2,687 | 字节码引擎 | ✅ 最健康的包，最长方法 214 行 |
| `mixin/` | 1 | 2,098 | 157 个钩子的宿主类 | ⚠️ 单文件承载 157 个钩子 |
| `jni/` | 6 | 1,287 | Java↔Native 门面 | ✅ 薄而清晰 |
| `recode/` | 10 | 1,228 | MC 同名角色替身 | ✅ 职责清晰 |
| `init/` | 5 | 798 | 注册与命令 | ⚠️ `CommandInit` 671 行 |
| `com/lx/obf/` | 2 | 275 | 反篡改运行期 | ⚠️ 混淆器已移除，运行期校验器仍在 |

### 1.3 模块划分评价

**做得对的地方（值得肯定）：**

- 包级职责划分是**有意识设计的**，且有 `STRUCTURE.md` 明确约束每个包"管什么"、方法"该住哪个类"。绝大多数项目连这一层都没有。
- 近期 14 次提交是**纯重构**：`util/Util` 从 6,340 行 → 1,147 行，拆出 `EntityUtil`、`ClassTool`、`LOSThread`；删掉 11 个零引用类、517 行死码；摘掉自研混淆器。方向完全正确。
- `bytecode/` 与 `jni/` 两个包是真正在做抽象，边界清晰。

**做错的地方：**

- **搬迁不等于拆分。** `Util` → `EntityUtil` 的迁移提交里明确写着"方法体**一字未改**（整体搬迁，不做拆分）"。行数从一个文件转移到另一个文件，复杂度原封不动搬了家。5,290 行的 `EntityUtil` 就是 6,340 行 `Util` 的缩水版。
- **`util/` 包已经名存实亡**。"无状态工具 + 实体攻防"里塞了 Attack/Defense 两条主业务路径、共享状态表、网络同步、事件取消、GUI 控制、Mixin 处理器辅助。`Util` 里甚至有 `isEndOfPlzItem()` 这种纯业务判断。
- **单文件承载过多钩子**：`Mixins.java` 一个文件 157 个 `@LxMixinPlus`，且还有一个 2,545 行的 `Mixins.java.new` 副本留在源码树里。

---

## 2. 核心业务流程梳理

### 2.1 启动链路（防御优先于业务）

```
JVM 启动
  ↓
LOSEarlyWindowProvider（ImmediateWindowProvider，最早启动）
  ├─ 抢先占住 Unsafe 缓存（Helper.publishUnsafe）
  ├─ pruneAuthoritativeServiceLookup / pruneAuthoritativeLaunchPlugins
  ├─ nukeEnemyServices / nukeInstrumentationTransformers / nukeEnemyThreads
  ├─ nukeGlobalServiceLoaderCache / nukeTransformingClassLoaderCache / nukeModLauncherTransformerCache
  └─ scanBlacklist → BLACKLIST_PREFIXES
  ↓
TransformService（ITransformationService + ILaunchPluginService）
  ├─ 注册自定义 LaunchPlugin
  ├─ initClassFixer / initHiddenClassSupport
  └─ 拦截并改写其他 mod 的 Service / Transformer 字节码
  ↓
Loveofszh 构造器（@Mod 入口）
  ├─ step() 逐步兜底：bootServiceLayer → LOSIntegrity.verify → LOSGuard.scan
  ├─ LOSCore.loadSettings / init
  ├─ Util.initNetworkSync
  ├─ LOSThread.startGuard()
  └─ startDeathEnforcer（1 秒轮询守护线程）
  ↓
游戏加载完成 → LOSCore.setAmhReady() → 开启 AntiMH 拦截
```

**流程评价：** 入口 `Loveofszh.step()` 的"失败只放弃那一步，绝不把游戏启动带崩"策略是**写得最好的一行设计**，是本项目少有的明确、可验证的错误处理约定。但整条链路依赖**启动顺序**这一隐式契约（`STRUCTURE.md` 硬约束第 1、2 条），一旦 ModLauncher 版本变动，最先崩的就是这条链。

### 2.2 运行时三条主路径

**路径 A：Anti-* 拦截（对抗第三方 mod）**
```
调用栈快照（FastStack，自定义栈行走）
  → 跳过 JDK 帧 → 白名单放行 → 黑名单（ENEMY_PREFIXES）拦截 → 抛 SecurityException
注入点：Field/Method/MemberName$Factory/Unsafe/ProcessBuilder
```

**路径 B：实体攻防（业务核心）**
```
左键 / 右键 / useOn / Forge 事件 / Player#attack   ← 五路冗余，故意的
  → EntityUtil.Attack(Entity)         2,347 行
      ├─ 方法名启发式：找含 kill/die/remove/discard/clear/reset/destroy/terminate/
      │                purge/delete/disable/stop/shutdown/invalidate/revoke/
      │                extinguish/drop/unregister/detach/dispose 的方法，全部反射调用一遍
      ├─ 字段清零：把所有引用类型字段里的数值字段写成 MIN_VALUE / NEGATIVE_INFINITY
      ├─ 接管实体表（EntityLookup / EntityTickList / LevelEntityGetterAdapter）
      └─ 写死 dead=true / health=0
  → EntityUtil.Defense(Entity)        556 行（反制）
```

**路径 C：死亡态强制（反"回血"）**
```
Util 静态初始化块起守护线程（50ms 轮询 DEATH_ANIM_TICKS）
  + Loveofszh.startDeathEnforcer（1000ms 轮询）
  + LOSThread.guardLoop（复活死掉的守护线程，对抗对方 Thread.stop()）
  + 三条路同时把死亡态钉回去
```

**流程评价：** 路径 B 的"方法名启发式反射调用"是全项目**最危险的业务设计**——它对目标实体的**任意**符合命名特征的方法发起调用（`m.invoke(entity, scanArgs)`），参数靠猜（`float` 传 `0.0F`、`DamageSource` 传 `generic()`、`2参` 传 `Float.MAX_VALUE`）。这等于在别人的对象上无差别开火。任何行为都是"尽力而为 + 静默失败"，无法预测、无法测试。

**路径 A/B/C 的共同特征：多路冗余。** `STRUCTURE.md` 明确写"两条路各写一遍是故意的……一份被改掉，另一份还在"。这是**对抗性设计**，不是工程冗余——它在正常运行路径上叠加了 3~5 倍的代码量和状态副作用。

---

## 3. 依赖关系分析

### 3.1 包间引用矩阵（完全限定名引用计数）

| 源包 → | 主要依赖目标 |
|---|---|
| `item` | `jni`(120), `util`(76), `recode`(14), `client`(3), `init`(3) |
| `util` | `jni`(180), `item`(12), `entity`(9), `init`(6), `bytecode`(4), `core`(4) |
| `core` | `jni`(18), `service`(15), `bytecode`(5), `util`(5), `entity`(5), `client`(3) |
| `service` | `jni`(13), `bytecode`(7), `core`(6), `entity`(4), `util`(2) |
| `mixin` | `entity`(19), `item`(15), `recode`(12), `client`(8), `bytecode`(4) |
| `recode` | `service`(9), `util`(5), `init`(3), `entity`(2), `item`(2) |

### 3.2 循环依赖（结构性缺陷）

```
bytecode ⇄ service ⇄ core ⇄ bytecode      ← 三环循环
util     ⇄ item                            ← util 反向依赖业务层
recode   ⇄ entity / recode ⇄ item
```

- `bytecode`（引擎层）依赖 `service`（SPI 接线层）和 `core`（运行期控制层）——**引擎反向依赖上层**。
- `util`（工具层）依赖 `item`（业务层）——工具层反向依赖业务。

**这说明分层只停留在目录名上，实际调用图是无环约束为零的网状图。** 任何一层的改动都可能波及全仓。

### 3.3 全局可变状态

- `public static` 非 final 字段：**86 处**，集中在 `LOSShaders`(23)、`JSNI`(9)、`EntityUtil`(9)、`Util`(9)、`LoveOFSzhSword`(8)、`LOSEarlyWindowProvider`(8)。
- 另有大量 `public static volatile`（`Util.BlockGUI`、`Util.FakeBlood`、`Util.NativeAttackMode`、`LOSCore.ENEMY_PREFIXES` 等）。

**这不是"全局配置"，是"全局共享可变内存"。** 配合 18 处 `new Thread()`、10 处 `while(true)`、17 处 `Thread.sleep`，构成一个无锁、无所有权、靠时序碰运气的并发模型。

---

## 4. 代码质量分析

### 4.1 命名规范 — **评分 6/10（中下）**

| 问题 | 实例 | 影响 |
|---|---|---|
| 方法名大写开头 | `EntityUtil.Attack()`、`EntityUtil.Defense()` | 违反 Java 惯例，与构造器混淆 |
| 无意义类名 | `ff3.java`、`font.java`（均在生产代码路径） | 不可读 |
| 数字后缀类 | `DeathItem` / `DeathItem1` / `DeathItem2` | 无法区分职责 |
| 同物异名 | `NinetyOneWither` vs `NineOneWitherSkull` vs `NineoneWitherLayer`（Ninety/Nine 混用） | 搜索困难 |
| 测试类进产品 | `TestAttackItem.java`（376 行，已注册为正式物品） | 误导 |
| 命令名粗俗 | `/LOS FuckRender`、`/LOS AntiUnarm` | 对外可见 |
| 字段命名混用 | `TrueMaxHealth`（大写开头）、`CLINET_OWNERS`（拼写错误，与 `CLIENT_OWNERS` 并存） | 疑似历史遗留双写 |
| 西里尔字母 | `build.gradle` 曾出现 `LОS`（U+041E），`SetHealthItem` 有 `DIEXV_HOMO` 同形字映射表（A→Α 希腊字母、a→а 西里尔字母） | 视觉不可分辨，调试陷阱 |

> `DIEXV_HOMO` 那张同形字映射表尤其值得注意：它是**故意**用来生成肉眼不可分辨的类名/字符串。这在代码可读性上是灾难级设计。

### 4.2 重复代码 — **评分 8/10（严重）**

- **6 行完全相同代码块（忽略空白后）：1,583 组**，Top 热点集中在 `SetHealthItem.java` L1218–1226、L3683–3700 和 `LOSEarlyWindowProvider.java` L473–477。
- **已知未处理的重复**（`STRUCTURE.md` 自己承认）：
  - `TestAttackItem.replaceOne()` 的 **66 个 `isAssignableFrom` 分支**（213 行），未表驱动。已确认顺序有意义，改用保序结构可省约 121 行。
  - `SetHealthItem` 另有 2 处"判据只认 float 返回值"的 setter 探测，故意不合并。
- **结构性重复**：`Attack` / `Defense` 两条路径大量共享"接管实体表 → 遍历 → 写死"的骨架，却各自写一遍（`STRUCTURE.md` 说"故意的"）。

### 4.3 过长函数 — **评分 10/10（灾难级）**

**全仓最长 15 个方法：**

| 行数 | 文件 | 方法 |
|---:|---|---|
| **4,645** | `item/SetHealthItem.java` | `killHealth()` @L169 |
| **2,347** | `util/EntityUtil.java` | `Attack()` @L92 |
| 556 | `util/EntityUtil.java` | `Defense()` @L2441 |
| 397 | `util/EntityUtil.java` | `collectNearbyTargets()` @L3022 |
| 244 | `service/LOSEarlyWindowProvider.java` | `pruneMixinConfig()` @L2052 |
| 214 | `bytecode/Helper.java` | `coexistenceCoreAndMod()` @L285 |
| 213 | `item/TestAttackItem.java` | `replaceOne()` @L75 |
| 175 | `core/LOSCore.java` | `swapBuffers()` @L1477 |
| 169 | `core/LOSCore.java` | `applyToLoadedClasses()` @L2574 |
| 165 | `service/LOSEarlyWindowProvider.java` | `nukeLaunchPlugins()` @L1562 |
| 165 | `core/LOSCore.java` | `init()` @L958 |
| 135 | `service/LOSEarlyWindowProvider.java` | `installProcessExitGuard()` @L3332 |
| 129 | `service/LOSEarlyWindowProvider.java` | `detectTampering()` @L1874 |
| 123 | `core/LOSCore.java` | `reapplyMixinProSelective()` @L2336 |
| 121 | `core/LOSThread.java` | `threadSafe()` @L113 |

**`killHealth()` 是最典型的"手工内联"产物**：内部有 **39 个 `// ===== xxx 内联 =====` 标记**（`findHealthManagerViaASM_`、`scanIsAliveForManager_`、`serV6Encrypt_`、`deathPermitMaterial_`……）。有人把 ~39 个独立方法逐个手工内联进一个函数体，用注释标记边界。**这是编译器该干的活，被人肉做了，且做完了就再也无法撤销。**

**缩进深度（圈复杂度代理指标）：**

| 文件 | 最深缩进 | 缩进 ≥28 空格（≥14 层）的行数 |
|---|---:|---:|
| `item/SetHealthItem.java` | **104 空格（26 层）** @L1524 | **3,220** |
| `util/EntityUtil.java` | 72 空格（18 层）@L2607 | 1,507 |
| `service/LOSEarlyWindowProvider.java` | 67 空格 @L2739 | 458 |
| `service/TransformService.java` | 48 空格 @L1732 | 146 |
| `core/LOSCore.java` | 57 空格 @L905 | 80 |

`SetHealthItem.java` 里 **64% 的行缩进超过 14 层**。人类工作记忆无法同时保持 26 层上下文——这段代码**不可维护，只能靠运气修改**。

**抽样（L1518–1537，缩进 104 空格处）：**
```java
long argsOff = UNSAFE.objectFieldOffset(argsField);
Object argsObj = UNSAFE.getObject(form, argsOff);
if (argsObj instanceof Object[] arr2) {
    for (Object o : arr2) {
        if (o != null) {
            if (isProbableDomainObject(o)) { recE = o; break; }
        }
    }
} catch (NoSuchFieldException ignored2) {
} catch (Throwable ignored2) {
    recE = null; break;
}
```
五层嵌套 + 两个连续空 catch + 跨层 `break`，且无法从这段代码判断它在整条流程的第几步。

### 4.4 模块耦合度 — **评分 9/10（极严重）**

- **分层失效**：`bytecode ⇄ service ⇄ core`、`util ⇄ item` 双向依赖（见 §3.2）。
- **工具类反向依赖业务**：`util/Util` 引用 `item/LoveOFSzhSword`、`entity/LxEntity`、`entity/NinetyOneWither`、`init/LOSEntities`。
- **静态状态跨域共享**：`SetHealthItem`、`Mixins`、`LOSCore` 直接读写 `Util` 的 `OWNER_SIGNS` / `DEATH_*` / `GETTERS` 表（`EntityUtil` 类注释自己承认）。
- **`item → jni` 引用 120 次**：物品类直接穿透到 JNI 层，中间没有抽象。

### 4.5 注释与文档完整性 — **评分 5/10（中等偏下）**

| 指标 | 数值 |
|---|---|
| 总行数 | 45,349 |
| 注释行 | 3,946（**8.7%**） |
| public/protected 成员数 | 1,615 |
| 紧邻上方有 Javadoc 的 | 218（**13.5%**） |

**正面：** 关键约束处注释质量极高，是本项目最有价值的部分——
- `STRUCTURE.md` 的三条硬约束写清了"为什么"（换 klass 会崩 JVM、srg 表不能全量提交、三处 SEED 必须一致）。
- `LOSCore.enableAntiMethodHandleJava()` 的 Javadoc 记录了两次失败方案（JVMTI AddCapabilities ret=98、JNI DefineClass 失败）与最终方案的取舍理由。
- `Loveofszh.setAmhReady()` 记录了"探针同步跑会导致加载阶段卡死"的复现时间（13:26 局）。

**负面：**
- 13.5% 的 Javadoc 覆盖率意味着 86.5% 的公开成员没有任何契约说明。
- `Util.java` 类上挂着 `@SuppressWarnings("all")` —— 1,147 行代码一刀切关闭所有编译器告警。
- 大量注释是**内联标记**（`// ===== xxx 内联 =====`）和**过程日志**（`// 改了什么`），而非"为什么这么做"。
- 注释与代码已不同步：`STRUCTURE.md` 说 `Util` 持有 `MN_*`/`PT_*` 名字表，实际 `Util.java` 中已无此符号（grep 结果 0 处）。

### 4.6 错误处理 — **评分 10/10（灾难级，本项目最严重的系统性问题）**

| 指标 | 数值 |
|---|---:|
| catch 块总数 | 1,417 |
| **完全空的 catch 块** | **983（69.4%）** |
| `catch (Throwable)` | 964 |
| `printStackTrace()` | 55 |
| `System.out.println` 用于日志 | 305 |

**空 catch 分布：**

| 文件 | 空 catch 数 | 该文件行数 |
|---|---:|---:|
| `util/EntityUtil.java` | **383** | 5,291 |
| `item/SetHealthItem.java` | **254** | 5,050 |
| `service/LOSEarlyWindowProvider.java` | 77 | 4,080 |
| `service/TransformService.java` | 49 | 3,133 |
| `core/LOSCore.java` | 26 | 2,809 |

后果：
1. **任何错误都不会暴露。** 983 个静默失败点意味着"没崩"不等于"对了"。`STRUCTURE.md` 自己承认"游戏内实测全欠，只有编译与产物指纹作证据"——这与 69% 的空 catch 直接相关：**失败被吞掉了，所以没人知道哪里没生效。**
2. **无法诊断。** 线上出问题时，日志里什么都没有。
3. **`catch (Throwable)` 964 处**会同时吞掉 `OutOfMemoryError`、`StackOverflowError`、`ThreadDeath`。配合 `LOSThread` 的"复活死掉的线程"逻辑，等于让崩溃的线程静默重启并继续操作已损坏的状态。

**唯一的正面例子**：`Loveofszh.step()` 的失败策略明确、有日志、有边界。但它只覆盖启动链路 3 步，其余 1,414 个 catch 块不受此约定约束。

### 4.7 测试覆盖 — **评分 10/10（零）**

- `src/test/` 目录存在但**完全为空**（0 个文件）。
- `build.gradle` 中 **没有任何 test/JUnit 相关配置**。
- 全仓唯一含 "Test" 的源文件是 `TestAttackItem.java`——一个**生产物品类**，不是测试。
- 质量保障手段：`./gradlew compileJava`（13s）+ jar 签名类数 166 + DLL 逐字节校验 + srg 覆盖断言。

**"能编译"不等于"能工作"。** 对于一个 45K 行、行为高度依赖运行时时序和第三方 mod 布局的项目，零测试意味着**每一次重构都是在盲改**。近期 14 次重构提交全部只有编译门禁作证据——这是当前最大的工程风险。

### 4.8 硬编码与魔法值 — **评分 7/10**

- 硬编码 SRG 名（`"f_19789_"` 之类）：**167 处**，其中 **13 个是死名**（`f_36406_`、`f_8414_`、`m_31140_` 等），连全量映射表都不存在，构建每次都会打印告警。
- 硬编码十六进制常量：`100` 处以上。
- `accesstransformer.cfg`：**16,543 行** —— 基本把整个 Minecraft 的访问权限全开了。
- 物理常量硬编码：`BigDecimal("9.178E+9178")` 直接写在 `NinetyOneWither` 里，且 `TrueMaxHealth` 与 `INITIAL_HEALTH` 两处重复。

### 4.9 工作区与仓库卫生 — **评分 8/10（差）**

| 问题 | 实例 |
|---|---|
| 根目录 18 个脚本残件 | `c2b.empty.txt`、`c5.rewrite.pl`、`mv.awk`、`guard.awk`、`prefix_util.sed`……（重构中间产物，未入库也未清理） |
| 119 MB 二进制躺在根目录 | `silent_love_sword-2.1FIX-cracked.jar`（已 gitignore，但仍在工作区） |
| 425 KB 无扩展名文件 | `UtilOrig` |
| 源码树内存放可执行文件 | `src/main/resources/LOSDllInjector.exe`（188 KB）、`los_klass_guard_x64.dll` |
| 源码树内存放日志 | `src/main/resources/injector.log`（会泄露本机绝对路径与目标 PID，build.gradle 已 exclude，但源文件仍在） |
| 源码树内重复副本 | `src/main/java/.../mixin/Mixins.java.new`（2,545 行另一版本） |
| 遗留目录 ~600 MB | `.sera_work`(152M)、`build`(394M)、`ecjsrc`(13M)、`crk-tools`(16M)、`run`(26M) |
| 巨型源文件 | `los_klass_guard.cpp` 688 KB / 605 个函数；`patched_unsafe.h` 384 KB |
| 六个 AI 工具配置目录 | `.trae`、`.zcode`、`.amh-test`、`.dbg`、`.idea`、`.vscode` 同时在场 |

---

## 5. 问题最严重的文件（TOP 5）

### 🥇 第 1 名：`src/main/java/com/lx/loveofszh/item/SetHealthItem.java`（5,049 行）

**单文件占全仓 11.1%。**

| 指标 | 数值 |
|---|---|
| `killHealth()` 方法长度 | **4,645 行**（占文件 92%） |
| 最深层嵌套 | **104 空格 / 26 层** |
| 缩进 ≥14 层的行数 | **3,220（64%）** |
| 空 catch | **254** |
| 手工内联的"伪方法" | **39 个** |

**为什么最严重：**
1. **它是一个方法，不是一个类。** 4,645 行的方法没有可测试边界、没有可复用单元、没有可理解结构。修改任何一处都要理解全部 4,645 行。
2. **手工内联已不可逆。** 39 个 `// ===== xxx 内联 =====` 标记说明这些原本是独立方法，被人为展平。恢复它们需要重新推断每个块的输入/输出/副作用——而这个推断在 254 个空 catch 的掩护下几乎不可能做对。
3. **它做的事本质上不可靠。** 通过名字启发式（`"health"` / `"f_19789_"` / `"field_6034"` 三个名字轮换尝试）找字段偏移、通过 `isProbableDomainObject()` 猜测哪个对象是"目标域对象"、通过 `DIEXV_HOMO` 同形字表混淆字符串。全部是概率性操作 + 静默失败。
4. **它在 GC 危险区裸奔。** `UNSAFE.getObject(form, argsOff)` 直接读任意对象任意偏移；`STRUCTURE.md` 硬约束 1 明确写着"多一个字段就是越界写，GC 会把邻居对象的字节当成引用去 mark，实测直接崩 JVM"。这段代码就在那条线上走。
5. **`static {}` 块 96 行**里塞了 6 个偏移量的三重回退 + 21 条同形字映射，全部静默降级。

### 🥈 第 2 名：`src/main/java/com/lx/loveofszh/util/EntityUtil.java`（5,290 行）

| 指标 | 数值 |
|---|---|
| `Attack()` | **2,347 行** |
| `Defense()` | 556 行 |
| `collectNearbyTargets()` | 397 行 |
| 空 catch | **383（全仓最多）** |
| 最深缩进 | 72 空格 / 18 层 |

**为什么严重：**
- `Attack()` 的**方法名启发式反射调用**是全项目最危险的行为：遍历实体所有方法，名字含 20 个关键词之一（kill/die/remove/discard/clear/reset/destroy/terminate/purge/delete/disable/stop/shutdown/invalidate/revoke/extinguish/drop/unregister/detach/dispose）就**构造猜测参数并调用**。这对任何实体类都是不可预测的破坏性操作。
- 383 个空 catch 让这 2,347 行的每一步都可能静默失败，且无人知晓。
- 它是"整体搬迁不做拆分"的直接产物——从 `Util` 搬出来时明确声明"方法体一字未改"。行数减了，复杂度没减。
- 类名叫 `EntityUtil`（工具），实际是整个 mod 的攻击主路径。

### 🥉 第 3 名：`src/main/java/com/lx/loveofszh/service/LOSEarlyWindowProvider.java`（4,079 行）

| 指标 | 数值 |
|---|---|
| 方法数 | 101 |
| 空 catch | 77 |
| 最长方法 | `pruneMixinConfig()` 244 行 |
| 特殊之处 | **运行在 JVM 最早启动阶段，此时任何异常都会导致游戏完全无法启动** |

**为什么严重：**
- **它是最不能出错的地方，却用了最宽松的错误处理。** 17 个 `nuke*` 方法（`nukeEnemyServices`、`nukeInstrumentationImpl`、`nukeEnemyThreads`、`nukeLaunchPlugins`……）直接改写 ModLauncher / Launcher 的内部私有字段与 ServiceLoader 缓存。一旦目标版本内部结构变化，行为完全不可预测。
- 101 个方法挤在一个类里，且它是 `ImmediateWindowProvider`——无法用常规手段调试（启动太早，日志系统可能都未就绪，故只能 `System.out.println`）。
- `installProcessExitGuard()`（135 行）注册 JVM 关闭钩子。

### 第 4 名：`src/main/java/com/lx/loveofszh/service/TransformService.java`（3,132 行）

- 146 个方法，49 个空 catch，最长方法 `parseClassBytecodeList()` 118 行。
- 承担 `ITransformationService` + `ILaunchPluginService` + ASM 改写 + HiddenClass 支持 + Instrumentation 探测 + 死锁监控（`findDeadlockedThreads` 写了两遍）**六项职责**。
- 与 `core`、`bytecode` 构成循环依赖，是循环图的中心节点。

### 第 5 名：`src/main/java/com/lx/loveofszh/core/LOSCore.java`（2,808 行）

- 83 个方法，最长 `swapBuffers()` 175 行、`init()` 165 行。
- 承担：Anti-Reflect / Anti-Unsafe / Anti-MethodHandle / Anti-Exec / ASM Guard / 渲染接管 / 窗口保护 / 设置管理 / 自修复 **九项职责**。
- 19 个配置开关全部用 `static {}` 注册到 `CONFIG_META`，配置与执行逻辑混在同一类。
- 存在占位死字段：`EOP_APPLY_CORES`（空数组，注释"占位"）、`SpongePoweredMixin = null`（注释"占位"）。

---

## 6. 屎山程度量化评级

# 🏔️ **8.6 / 10 —— 重度屎山（Structural Refactor Zone）**

### 6.1 评分卡

| 维度 | 权重 | 得分 | 加权 | 依据 |
|---|:--:|:--:|:--:|---|
| 函数/方法长度 | 20% | **10** | 2.00 | 单方法 4,645 行；26 层嵌套；64% 行数缩进 ≥14 层 |
| 错误处理 | 15% | **10** | 1.50 | 983/1417 空 catch（69%）；964 处 catch Throwable |
| 测试覆盖 | 15% | **10** | 1.50 | `src/test` 为空；build.gradle 无 test 配置 |
| 模块耦合度 | 15% | **9** | 1.35 | 三环循环依赖；86 处全局可变静态状态；工具层反向依赖业务层 |
| 重复代码 | 10% | **8** | 0.80 | 1,583 组重复 6 行块；66 分支 if-else 链未表驱动 |
| 命名规范 | 8% | **6** | 0.48 | `ff3.java`；`DeathItem1/2`；`Attack()`；同形字表 |
| 注释与文档 | 7% | **5** | 0.35 | Javadoc 13.5%；但关键约束注释质量极高（拉回分数） |
| 包/模块划分 | 10% | **6** | 0.60 | 有 STRUCTURE.md 且近期 14 次重构方向正确，但"只搬不拆" |
| **加权合计** | 100% | | **8.58** | |

### 6.2 评级定位

```
1-2  │ 干净      可放心交付
3-4  │ 轻度      有坏味道，可控
5-6  │ 中度      需要专项清理
7-8  │ 重度      重构成本高，改动风险大
8.6  │ ◀── 本项目
9-10 │ 不可救药  建议重写
```

### 6.3 为什么是 8.6 而不是 9.5

**拉高的因素（+）：**
- 4,645 行单方法、26 层嵌套、69% 空 catch、零测试、三环循环依赖 —— 任意一条单独出现都足以评为 7 分以上。
- 39 处手工内联意味着**局部已不可逆**。

**拉低的因素（−）：** 这些是真实的加分项，不能无视：
1. **有 `STRUCTURE.md`**，且三条硬Constraint写得准确、可执行、解释了"为什么"。绝大多数屎山项目没有这个。
2. **近 14 次提交是纯重构且方向正确**：`Util` 6,340 → 1,147 行、删 11 个零引用类、删 517 行死码、摘掉混淆器改由构建产出签名。说明作者**知道问题在哪，且在动手**。
3. **`bytecode/` 与 `jni/` 两个包是真的干净**（最长方法 214 行）。证明作者有能力写好代码，其余部分是**被业务复杂度拖垮**，不是能力问题。
4. **关键约束处注释质量极高**（记录失败方案与取舍理由）。
5. `Loveofszh.step()` 的失败策略是全项目唯一的明确错误处理约定，写得对。

**结论：这是一座"有人正在认真挖"的屎山，而不是一座"无人过问"的屎山。** 区别在于：前者有救，后者没有。但当前的**方法级复杂度已经超出人力可维护阈值**——再多的包级搬迁也救不了 4,645 行的方法。

---

## 7. 主要技术债务清单

按**债务利息**（不做会持续付出多少代价）排序：

| # | 债务 | 位置 | 利息 |
|:--:|---|---|---|
| TD-1 | **零测试 + 69% 静默失败** —— 重构无安全网，且失败不可见 | 全仓 | 每次改动都可能引入不可见回归 |
| TD-2 | `killHealth()` 4,645 行手工内联 | `item/SetHealthItem.java` | 该文件任何需求变更都无法安全实施 |
| TD-3 | `Attack()` 2,347 行 + 方法名启发式反射调用 | `util/EntityUtil.java` | 行为不可预测，无法测试，可能误伤任意实体 |
| TD-4 | **三环循环依赖** `bytecode⇄service⇄core` | 3 个包 | 任一包改动波及全仓，无法独立演进 |
| TD-5 | `Util` 反向依赖 `item`/`entity`，类上 `@SuppressWarnings("all")` | `util/Util.java` | 工具层不可用，告警全关 |
| TD-6 | 86 处全局可变静态状态 + 18 线程 + 10 个 `while(true)` | 全仓 | 竞态与时序 bug 高发，无法复现 |
| TD-7 | 167 处硬编码 SRG 名，其中 13 个死名 | `EntityUtil` 等 | MC 版本/映射一变即失效，构建每次告警 |
| TD-8 | `TestAttackItem.replaceOne()` 66 分支 if-else 链 | `item/TestAttackItem.java` | 顺序敏感，改动极易出错 |
| TD-9 | 17 个 `nuke*` 方法改写 ModLauncher 私有内部结构 | `service/LOSEarlyWindowProvider.java` | 绑定 ModLauncher 内部实现，版本升级即崩 |
| TD-10 | 游戏内 Java 编辑器（3,500 行 + Vineflower + ECJ 打进 jar）无发布期开关 | `client/gui/` | 产物体积 + 攻击面 + 非游戏功能 |
| TD-11 | 根目录 18 个重构脚本残件 + `Mixins.java.new` 副本 | 根目录、mixin/ | 新接手者无法判断哪个是当前版本 |
| TD-12 | `los_klass_guard.cpp` 688 KB / 605 函数单文件 | `src/main/native/` | 无法 code review，无法增量编译 |
| TD-13 | 构建环境脆弱：`gradle.properties` 钉死 zulu-17；`clean` 后首次构建必失败 | `build.gradle` | 换机器即炸，新人上手成本高 |
| TD-14 | 三处 SEED 手工同步（build.gradle / `LOSIntegrity.SEED` / native `DEC_SEED`） | 3 处 | 改一处漏两处即完整性校验失效 |
| TD-15 | 13 个零引用类识别后仍有占位死字段（`EOP_APPLY_CORES`、`SpongePoweredMixin`） | `core/LOSCore.java` | 误导读者 |

---

## 8. 潜在风险

### 🔴 P0 — 严重安全缺陷（建议立即处理）

**R-1：`Util.LambdaPacket` —— 任意客户端远程代码执行**

```java
// Util.java L857-869
public static void handle(LambdaPacket msg, Supplier<Context> ctxSupplier) {
    ctx.enqueueWork(() -> {
        try {
            String[] path = msg.call.split("::");
            Method m = Class.forName(path[0]).getDeclaredMethod(path[1]);
            m.setAccessible(true);          // ← 无白名单、无签名校验、无权限检查
            CACHED_CALL.put(msg.call, m);
            m.invoke(null);
        } catch (Throwable e) { e.printStackTrace(); }
    });
}
```
该 packet 在 `Util` 静态块中注册到 `CHANNEL`，双向可用。**任何能连上服务端的客户端可发送任意 `"类名::静态方法名"` 字符串，服务端会加载并调用它。** 这是教科书级的 RCE，且失败时只 `printStackTrace()`，日志里一行都留不下。

**R-2：`src/main/native/BypassUACWithTrustedInstaller.cpp`（21 KB）**
使用 TrustedInstaller 服务令牌绕过 UAC（`OpenServiceW(hSCManager, L"TrustedInstaller", 20)`），代码注释直接引用 `github.com/0xlane/BypassUAC`。**该文件让整个项目在安全软件与企业环境中被判定为恶意。** 即使未被编译进产物，源码存在即构成风险。

**R-3：`src/main/resources/LOSDllInjector.exe` + `inject_stub_bytes.h`**
DLL 注入器以二进制形式存放在源码资源目录。`build.gradle` 已 `exclude`（注释写"injector.log 会泄露本机绝对路径和目标 PID，等于给破解者递线索"）——**说明作者知道这是遗留件，但源文件未删。**

**R-4：native 层 RWX 内存与硬件断点**
`los_klass_guard.cpp` 使用 `VirtualAlloc(..., PAGE_EXECUTE_READWRITE)`（L6198、L6626）与 DR7 硬件调试寄存器（`t_hookHwBpSavedDr7`）。这是 EDR/反作弊的典型特征，会被安全软件主动拦截，且在现代 Windows 上极易触发 CFG/ACG 冲突导致崩溃。

### 🟠 P1 — 合规与法律风险

**R-5：项目性质为第三方商业 mod 的破解/对抗产物**
- 根目录产物名：`silent_love_sword-2.1FIX-cracked.jar`（119 MB）
- 代码中多处针对原作者 DRM 的具名对抗：`plz.lizi.endofplz.util.EOPUtil`（7 个 Mixin 钩子 + 多处硬编码类名）、`kakiku.pig2mod`、`supersteve` 的 `endofplz_lite` / `endoftwdr`
- `LOSCore` 配置项 `retransform-mods` 描述直白："空壳化敌方 mod"
- 反编译与源码目录：`.sera_work/source_final/seraphina/silent_love_sword/`（152 MB）、`eop_extract/`、`ecjsrc/`、`crk-tools/`

涉及著作权与 DRM 规避风险。**这不属于代码质量问题，但它的量级大于所有代码问题之和**——它决定了这个项目能不能公开、能不能分发、能不能上任何平台。

### 🟡 P2 — 稳定性风险

- **R-6**：`STRUCTURE.md` 硬约束 1 —— `ClassTool.replaceClass` 换体要求源类与目标类实例布局逐字节一致，"多一个字段就是越界写，GC 会按目标类布局把邻居对象的字节当成引用去 mark，实测直接崩 JVM"。这条约束**没有编译期检查、没有运行期断言、没有测试**，全靠人肉记住。
- **R-7**：`LOSThread` 会"复活死掉的线程"（`threadSafe()` 121 行 + 多处 `restarted dead thread`）。配合 964 处 `catch (Throwable)`，崩溃的线程会在状态已损坏的情况下重启并继续写入。
- **R-8**：`Attack()` 的启发式反射调用对**任意**实体生效，包括玩家自身与第三方 mod 实体。一旦误判，后果是数据损坏而非功能失效。
- **R-9**：整个防御体系依赖启动顺序与时序（`while(true)` + `sleep(50/1000/5000)`）。多核调度、慢盘、杀毒软件扫描都可能改变时序，导致防御静默失效——而 69% 的空 catch 让失效不可见。

---

## 9. 重构优先级建议

### 原则

> **不要先拆 `killHealth()`。** 在零测试 + 69% 空 catch 的状态下拆一个 4,645 行的方法，等于蒙眼拆弹。先建网，再拆弹。

### P0 — 止血（1~2 周，不改架构）

| # | 动作 | 目标 |
|:--:|---|---|
| 1 | **修 R-1**：给 `LambdaPacket.handle()` 加白名单（只允许本项目预注册的静态方法名），或直接删除该 packet 及 `runOnServer`/`runOnClient` | 消除 RCE |
| 2 | **删 R-2/R-3**：移除 `BypassUACWithTrustedInstaller.cpp`、`LOSDllInjector.exe`、`inject_stub_bytes.h`、`stub_dump.exe` | 消除被判定为恶意的风险 |
| 3 | **给 983 个空 catch 加日志**：写一个脚本，把 `catch (X ignored) {}` 批量替换为 `catch (X t) { Log.debug("[LOS] swallow", t); }`（debug 级别，默认不输出） | 让失败可见，这是**所有后续重构的前提** |
| 4 | **建编译 + 冒烟门禁**：`compileJava` 之外，加一个启动自检脚本（dump 守卫落地情况、mixin 命中数、native 可用性），与基线比对 | 让重构有可验证的反馈 |

### P1 — 建网（2~4 周，最小测试覆盖）

| # | 动作 | 目标 |
|:--:|---|---|
| 5 | 为 `ClassTool.replaceClass` 加**运行期布局断言**（对比源类/目标类实例字段布局，不一致直接拒绝换体并告警） | 把硬约束 1 从"人肉记住"变成"机器检查" |
| 6 | 给 `bytecode/` 与 `jni/`（当前最干净的两个包）补单元测试——这两个包可测性最好，先拿到测试基础设施 | 建立测试文化与 CI |
| 7 | 给 `TestAttackItem.replaceOne()` 做保序表驱动（`LinkedHashMap` + 哨兵值），并用**新旧实现双跑对比**验证顺序未变 | 收益小但风险低，用来练手 |
| 8 | 引入静态分析（SpotBugs / ErrorProne）并只开 3 条规则：空 catch、`catch (Throwable)`、`System.out.println` | 让债务可量化、可追踪 |

### P2 — 解耦（4~8 周，动结构）

| # | 动作 | 目标 |
|:--:|---|---|
| 9 | **打破 `bytecode⇄service⇄core` 循环**：把 `service`/`core` 对 `bytecode` 的依赖收敛到一个接口（如 `BytecodeEngine`），`bytecode` 反向依赖改为事件回调 | 让引擎层可独立演进与测试 |
| 10 | **切断 `util→item` 反向依赖**：把 `Util.isEndOfPlzItem()` 等纯业务判断搬回 `item`/`recode` | 让工具层真正无业务 |
| 11 | 把 86 处 `public static` 可变状态收进一个 `LOSState` 容器（带锁或 `VarHandle`），暴露只读快照 | 消除全局可变内存，让并发可控 |
| 12 | 把 `LOSEarlyWindowProvider`（101 方法）按职责拆成 `ServicePruner` / `TamperDetector` / `ExitGuard` 三个类 | 让最早启动的代码可读 |

### P3 — 拆弹（8 周以后，有网有断言之后再做）

| # | 动作 | 目标 | 前置条件 |
|:--:|---|---|---|
| 13 | **拆 `killHealth()`**：按 39 个 `// ===== xxx 内联 =====` 标记逆向恢复为独立方法。**逐个恢复，每恢复一个跑一次冒烟对比**。优先恢复叶子块（`isProbableDomainObject`、`isWritableRange` 已是独立方法，可先提取中间层） | 5,049 → 目标 <800 行 | P0-3、P0-4、P1-5 完成 |
| 14 | **拆 `Attack()`**：先把"方法名启发式反射调用"抽成 `NameHeuristicKiller`，加**允许列表**（只允许 `die`/`kill`/`discard`/`remove` 四个词，而不是 20 个）并加调用计数上限 | 2,347 → 目标 <400 行；降低误伤 | 同上 |
| 15 | 把 `Mixins.java` 的 157 个钩子按目标类分组拆成多个宿主类（`MixinEntity` / `MixinLevel` / `MixinClient` / `MixinEop`） | 单文件 <500 行 | MixinNext 已支持 `addHost` |
| 16 | **处理 `Mixins.java.new`**：要么删，要么明确标记为备选版本移出源码树 | 消除歧义 | 立即 |
| 17 | 拆 `los_klass_guard.cpp`（688 KB / 605 函数） | 可 review、可增量编译 | 低优先级，但它不被 Java 侧测试覆盖，风险自担 |

### 明确的**不建议**事项

- ❌ 不要为了"看起来分层"新建类（`STRUCTURE.md` 已有此约定，遵守它）。
- ❌ 不要在 P0 完成前动 `killHealth()` / `Attack()`。
- ❌ 不要用 AI 批量重写大文件——在零测试状态下，任何批量改写都是不可验证的。
- ❌ 不要删掉"多路冗余"。它是**故意的对抗性设计**，删掉会直接降低功能存活率。`STRUCTURE.md` 里写了原因。

---

## 10. 附：关键度量速查

| 指标 | 数值 |
|---|---:|
| Java 文件 / 行数 | 93 / 45,349 |
| 最大文件 | `util/EntityUtil.java` 5,290 行 |
| 最大方法 | `SetHealthItem.killHealth()` **4,645 行** |
| 最深嵌套 | 104 空格 / **26 层** |
| 缩进 ≥14 层的行 | 5,431（占 12%） |
| catch 块 / 空 catch | 1,417 / **983（69.4%）** |
| `catch (Throwable)` | 964 |
| `System.out.println` | 305 |
| 重复 6 行块组数 | 1,583 |
| Javadoc 覆盖率 | 13.5% |
| 注释密度 | 8.7% |
| `public static` 非 final 字段 | 86 |
| 硬编码 SRG 名 / 死名 | 167 / 13 |
| `new Thread()` / `while(true)` | 18 / 10 |
| 测试文件 | **0** |
| Mixin 钩子 | 157 |
| accesstransformer 行数 | 16,543 |
| native 单文件最大 | `los_klass_guard.cpp` 688 KB / 605 函数 |
| Git 提交 / 作者 | 46 / 1（落雪） |
| 近 30 天提交 | 32 |
| 工作区遗留体积 | ~600 MB（build 394M + .sera_work 152M + 其他） |

---

*本报告基于只读静态分析，未执行构建或运行。所有行号对应 HEAD `a032bcb` 的工作区状态。*
