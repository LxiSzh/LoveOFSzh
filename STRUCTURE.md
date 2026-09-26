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
| `service/` | 只放 ModLauncher / FML 的 SPI 接線：`TransformService`（ITransformationService + ILaunchPluginService）、`LOSEarlyWindowProvider`（ImmediateWindowProvider，最早启动的一批代码）、`LOSModLocator`、`ServiceGuard` |
| `bytecode/` | 字节码引擎：`MixinNext`（自研注解式织入，替代 Sponge Mixin）、`ClassFixer`、`ClassStruct`、`LOSAsmGuard`、`Helper`（trusted Lookup / Unsafe / VarHandle 的共享入口）、`FastStack` |
| `jni/` | Java↔Native 门面：`NativeUnsafe`（native 自实现的 Unsafe/反射，绕过 Java 层拦截）、`JSNI`（自旋桥）、`LOSNativeBridge`、`LOSNative`、`LOSAmhBridge`、`LosResDec` |
| `core/` | 运行期控制：`LOSCore`（Anti-Unsafe/Reflect/MethodHandle/Exec 注入、设置、帧接管）、`LOSThread` |
| `util/` | 无状态工具 + 实体攻防：`EntityUtil`（**Attack / Defense 两条主路径**）、`Util`（名字表 `MN_*`/`PT_*`、对象头偏移、OWNER_SIGNS / DEATH_* / GETTERS 等共享状态与反射辅助）、`ClassTool`（**klass 字读写与换体**）、`LOSNative` 装载、`UseAnimExtension` |
| `recode/` | 重写/MC 里同名角色的替身：`LOSEntityGetter`（包表：改它露出什么）、`LOSEntityGetterAdapter`（换 klass 顶替 MC 的实体表实例）、`client/`、`server/` |
| `mixin/` | `Mixins.java` —— 157 个 `@LxMixinPlus` 钩子的宿主类，由 `MixinNext` 扫描织入 |
| `item/ entity/ init/ client/` | 面向游戏的物品、实体、注册、渲染与界面 |
| `com/lx/obf/` | 反篡改运行期支持（`LOSGuard`、`LOSIntegrity`），**不是**构建期工具 |

## 三条硬约束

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

## 约定

- **两条路各写一遍是故意的**：实体表有"包表"和"换 klass"两条路，攻防也走多路冗余
  （左键、右键、`useOn`、Forge 事件、`Player#attack` 上的钩子全调同一入口）。一份被改掉，另一份还在。
- Unsafe 一律走 `Helper.getUnsafeInstance()`：**native 自实现优先**，其次 trusted VarHandle，
  最后才是反射。谁最早拿到谁占住缓存（IWP 比任何 mod 的 service 都早，可用 `Helper.publishUnsafe`）。
  不要在别处再写 `getDeclaredField("theUnsafe")`。
- 启动/防御模块的失败策略：失败只放弃那一步，绝不把游戏启动带崩（见 `Loveofszh.step(...)`）。
- 新增能力优先并入现有类，别为了"看起来分层"新建类；新类只在该类管的事别人都不管时才建。

## 现在的欠账

- **游戏内实测全欠**：本轮所有改动只有编译与产物指纹（`jar` 签名类数 166、逐字节 DLL 校验、
  srg 覆盖断言）作证据。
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
