# 修复 LOSMixinNext 注册问题

## 摘要

TransformService 实现了 `ILaunchPluginService` 接口（包含 `handlesClass()` 和 `processClassWithFlags()`），但从未被 ModLauncher 的 LaunchPluginHandler 发现。日志中 `[LOS] MixinNext initialized` 从未出现，`processClassWithFlags` 从未被调用。

**根本原因**：`ServiceLoader.load(ILaunchPluginService.class)` 使用的 ClassLoader 不包含 LoveOFSzh 的 mod JAR。TransformService 作为 `ITransformationService` 被发现了（`initialize()` 被调用），但作为 `ILaunchPluginService` 从未被 LaunchPluginHandler 发现。

**修复方案**：在 `TransformService.initialize()` 中，通过反射（VarHandle）将 `this` 注册到 `Launcher.INSTANCE.launchPlugins.plugins` Map 中。

---

## 当前状态分析

### TransformService 的现状

文件：[TransformService.java](file:///d:/LX/Ms/Workspace/LoveOFSzh/src/main/java/com/lx/loveofszh/service/TransformService.java)

- L34: `implements ITransformationService, ILaunchPluginService` — 同时实现两个接口
- L273-283: `getMixin()` 惰性初始化 LOSMixinNext，打印 `[LOS] MixinNext initialized` — **日志中从未出现**
- L294-305: `initialize()` 只调用 `ServiceGuard.ensureServiceDiscovery()` — **没有注册到 LaunchPluginHandler**
- L328-332: `handlesClass()` 返回 `BEFORE` 阶段 — **从未被调用**
- L334-346: `processClassWithFlags()` 调用 `mixin.accept(classNode)` — **从未被调用**

### LaunchPluginHandler 的字段结构（ModLauncher 10.0.9 源码确认）

```
Launcher.INSTANCE          // 静态字段，Launcher 单例
  └─ launchPlugins         // private final LaunchPluginHandler
       └─ plugins          // private final Map<String, ILaunchPluginService>
                           // key = ILaunchPluginService.name() 返回值
                           // Map 是 HashMap（可变），由 Collectors.toMap 创建
```

TransformService.name() 返回 `"0_loveofszh"`，所以注册时 key = `"0_loveofszh"`。

### 已有参考实现

项目中 ArcaneVortex 已有完整的 LaunchPluginHandler 注册实现：
- [ModTransformationService.java:49-93](file:///d:/LX/Ms/Workspace/LoveOFSzh/src/main/java/com/erchien/arcanevortex/Core/ModTransformationService.java#L49-L93) — `registerLaunchPluginSafely()` 方法
- [PluginRegistry.java:85-96](file:///d:/LX/Ms/Workspace/LoveOFSzh/src/main/java/com/erchien/arcanevortex/Core/PluginRegistry.java#L85-L96) — 使用 Unsafe 替换 plugins Map
- [PluginRegistry.java:146-155](file:///d:/LX/Ms/Workspace/LoveOFSzh/src/main/java/com/erchien/arcanevortex/Core/PluginRegistry.java#L146-L155) — `registerAllPluginsTo()` 向 Map 中 put

### Helper.java 的反射工具（已有基础设施）

文件：[Helper.java](file:///d:/LX/Ms/Workspace/LoveOFSzh/src/main/java/com/lx/loveofszh/service/Helper.java)

- L180-195: `getStaticVarHandle(clazz, fieldName, fieldType)` — 获取私有静态字段的 VarHandle
- L200-215: `getVarHandle(clazz, fieldName, fieldType)` — 获取私有实例字段的 VarHandle
- 使用 IMPL_LOOKUP（特权 Lookup），可绕过 native agent 的反射阻断
- L313-319: 已有访问 `Launcher.INSTANCE` 和 `Launcher.moduleLayerHandler` 的代码

### 时序确认

从日志确认：
- L4: `[LOS] LOSEarlyWindowProvider.initialize() fired!` — 最早执行
- L19: `[LOS] TransformService initializing...` — `initialize()` 被调用

ModLauncher 初始化顺序：
1. `Launcher` 构造函数 → 设置 `INSTANCE`，创建 `LaunchPluginHandler`
2. `TransformationServicesHandler` 初始化 → 发现 TransformService
3. `ITransformationService.onLoad()` 调用
4. `ITransformationService.initialize()` 调用

所以在 `initialize()` 和 `onLoad()` 中，`Launcher.INSTANCE` 和 `LaunchPluginHandler` 都已初始化。

---

## EOP 覆盖问题分析（重要）

修复 LOSMixinNext 注册后，LOSMixinNext 的 hooks 会被应用到通过 TransformingClassLoader 加载的类。**但 EOP 的 JVMTI ClassLoadHook 会在 LOSMixinNext 之后执行，可能覆盖 LOSMixinNext 的修改。**

### EOP 的 loadClass() 重组逻辑

文件：[EOPCore.java:732-793](file:///d:/LX/Ms/Workspace/LoveOFSzh/src/main/java/plz/lizi/endofplz/core/EOPCore.java#L732-L793)

1. **L745-748**: 如果类在 EOP 的 SOURCE 缓存中（EOP 自己的类），直接返回原始字节 — **跳过所有 transformer**
2. **L758-766**: `restore-class=mixin` 模式从**原始字节**重新计算：
   - `core` = APPLY_CORES（6 个标准 Forge 服务）应用到原始字节
   - `now` = MIXIN_CORE（SpongePowered Mixin）应用到 core
   - `modifyCache` = core 和 now 之间差异的方法
3. **L768-778**: 对 modifyCache 中的方法，**替换方法体**为重新计算的版本（APPLY_CORES + MIXIN_CORE 的结果）
4. **L780-781**: 应用 `EVENT_MIXIN.accept(cn)` + `CORE_MIXIN.accept(cn)` — EOP 自己的 hooks

### LOSMixinNext hooks 的存活条件

| 条件 | LOSMixinNext hooks 是否保留 |
|------|--------------------------|
| 方法被 SpongePowered Mixin 修改（在 modifyCache 中） | **丢失** — 被替换为 APPLY_CORES+MIXIN_CORE 版本 |
| 方法被 EOP 的 CORE_MIXIN/EVENT_MIXIN hook | **丢失** — 被 EOP 的 OVERRIDE/INSERT 覆盖 |
| 方法既不被 SpongePowered Mixin 修改，也不被 EOP hook | **保留** ✅ |

### EOP 已 hook 的方法（LOSMixinNext 的同名 hook 会被覆盖）

- `LivingEntity.getHealth()` — EOP 用 OVERRIDE，返回 20.0F
- `LivingEntity.getMaxHealth()` — EOP 用 OVERRIDE，返回 20.0F
- `LivingEntity.isAlive()` — EOP 用 INSERT，cancel 返回 true
- `LivingEntity.isDeadOrDying()` — EOP 用 INSERT，cancel 返回 false
- `LivingEntity.die()` — EOP 用 INSERT，cancel
- `Entity.hurt()` — EOP 用 INSERT，cancel 返回 false
- `Entity.isRemoved()` — EOP 用 INSERT，cancel 返回 false
- `Entity.getRemovalReason()` — EOP 用 INSERT，cancel 返回 null
- `SynchedEntityData.get()` — EOP 用 INSERT，cancel 返回 20.0F
- 以及大量实体存储、渲染相关方法

### 结论

**仅修复 LOSMixinNext 注册不足以杀死 EOP 玩家。** LOSMixinNext 对 EOP 已 hook 方法的修改会被 EOP 的 ClassLoadHook 覆盖。

要真正杀死 EOP 玩家，需要：
1. 修复 LOSMixinNext 注册（本次任务）
2. 找到 EOP **没有 hook** 的方法，用 LOSMixinNext 添加新 hook
3. 或使用其他非 Mixin 方式（后续任务）

---

## 提议的修改

### 修改 1：TransformService.java — 添加 LaunchPluginHandler 注册

**文件**：[TransformService.java](file:///d:/LX/Ms/Workspace/LoveOFSzh/src/main/java/com/lx/loveofszh/service/TransformService.java)

**新增**：`registerIntoLaunchPluginHandler()` 方法（在 ILaunchPluginService 区域之前插入）

```java
// ==================== LaunchPluginHandler 注册 ====================

private static volatile boolean pluginRegistered = false;

/**
 * 将本 TransformService 实例注册到 ModLauncher 的 LaunchPluginHandler.plugins Map 中。
 *
 * 根本原因：ServiceLoader.load(ILaunchPluginService.class) 使用的 ClassLoader
 * 不包含 LoveOFSzh 的 mod JAR，导致 TransformService 作为 ILaunchPluginService
 * 从未被 LaunchPluginHandler 发现。
 *
 * 此方法在 initialize()/onLoad() 中调用，通过 VarHandle 反射将 this 注册到
 * Launcher.INSTANCE.launchPlugins.plugins Map（key = name() = "0_loveofszh"）。
 *
 * 参考实现：com.erchien.arcanevortex.Core.ModTransformationService.registerLaunchPluginSafely()
 */
private static synchronized boolean registerIntoLaunchPluginHandler(TransformService self) {
    if (pluginRegistered) {
        return true;
    }
    try {
        // 1. 获取 Launcher.INSTANCE
        java.lang.invoke.VarHandle launcherVH = Helper.getStaticVarHandle(
                cpw.mods.modlauncher.Launcher.class, "INSTANCE",
                cpw.mods.modlauncher.Launcher.class);
        if (launcherVH == null) {
            System.out.println("[LOS] LaunchPlugin registration: cannot access Launcher.INSTANCE");
            return false;
        }
        cpw.mods.modlauncher.Launcher launcher =
                (cpw.mods.modlauncher.Launcher) launcherVH.get();
        if (launcher == null) {
            System.out.println("[LOS] LaunchPlugin registration: Launcher.INSTANCE is null");
            return false;
        }

        // 2. 获取 Launcher.launchPlugins (LaunchPluginHandler)
        java.lang.invoke.VarHandle launchPluginsVH = Helper.getVarHandle(
                cpw.mods.modlauncher.Launcher.class, "launchPlugins",
                cpw.mods.modlauncher.LaunchPluginHandler.class);
        if (launchPluginsVH == null) {
            System.out.println("[LOS] LaunchPlugin registration: cannot access launchPlugins field");
            return false;
        }
        cpw.mods.modlauncher.LaunchPluginHandler handler =
                (cpw.mods.modlauncher.LaunchPluginHandler) launchPluginsVH.get(launcher);
        if (handler == null) {
            System.out.println("[LOS] LaunchPlugin registration: LaunchPluginHandler is null");
            return false;
        }

        // 3. 获取 LaunchPluginHandler.plugins (Map<String, ILaunchPluginService>)
        java.lang.invoke.VarHandle pluginsVH = Helper.getVarHandle(
                cpw.mods.modlauncher.LaunchPluginHandler.class, "plugins",
                java.util.Map.class);
        if (pluginsVH == null) {
            System.out.println("[LOS] LaunchPlugin registration: cannot access plugins field");
            return false;
        }
        @SuppressWarnings("unchecked")
        java.util.Map<String, cpw.mods.modlauncher.serviceapi.ILaunchPluginService> plugins =
                (java.util.Map<String, cpw.mods.modlauncher.serviceapi.ILaunchPluginService>)
                        pluginsVH.get(handler);
        if (plugins == null) {
            System.out.println("[LOS] LaunchPlugin registration: plugins Map is null");
            return false;
        }

        // 4. 注册自己
        String key = self.name();
        cpw.mods.modlauncher.serviceapi.ILaunchPluginService existing = plugins.get(key);
        if (existing == self) {
            pluginRegistered = true;
            System.out.println("[LOS] LaunchPlugin registration: already registered as '" + key + "'");
            return true;
        }
        if (existing != null) {
            System.out.println("[LOS] LaunchPlugin registration: replacing existing '" + key + "': "
                    + existing.getClass().getName());
        }
        plugins.put(key, self);
        pluginRegistered = true;

        // 5. 打印当前已注册的插件列表（用于验证）
        System.out.println("[LOS] LaunchPlugin registration: SUCCESS, registered as '" + key + "'");
        System.out.println("[LOS] LaunchPlugin registration: current plugins = " + plugins.keySet());

        return true;
    } catch (Throwable t) {
        System.out.println("[LOS] LaunchPlugin registration FAILED: " + t.getMessage());
        t.printStackTrace(System.out);
        return false;
    }
}
```

**修改**：`initialize()` 方法 — 在末尾添加注册调用

```java
@Override
public void initialize(IEnvironment environment) {
    System.out.println("[LOS] TransformService initializing...");

    // 安全守卫 + 核心初始化已由以下两个更早的 Service 完成：
    //   1. LOSEarlyWindowProvider (ImmediateWindowProvider)
    //   2. LOSModLocator (IModLocator)
    // 此处只做兜底验证。
    try {
        ServiceGuard.ensureServiceDiscovery();
    } catch (Throwable ignored) {
    }

    // 注册到 LaunchPluginHandler，使 ILaunchPluginService 接口生效
    registerIntoLaunchPluginHandler(this);
}
```

**修改**：`onLoad()` 方法 — 在末尾添加注册调用

```java
@Override
public void onLoad(IEnvironment env, Set<String> otherServices) throws IncompatibleEnvironmentException {
    // 兜底：确保服务发现和 Transformer 清理
    try {
        ServiceGuard.ensureServiceDiscovery();
    } catch (Throwable ignored) {
    }
    try {
        cleanupRegisteredTransformers();
    } catch (Throwable ignored) {
    }

    // 注册到 LaunchPluginHandler（onLoad 比 initialize 更早调用）
    registerIntoLaunchPluginHandler(this);
}
```

**新增**：在 `processClassWithFlags()` 中添加首次调用日志

```java
private static volatile boolean firstProcessCall = false;

@Override
public int processClassWithFlags(ILaunchPluginService.Phase phase, ClassNode classNode, Type classType, String reason) {
    if (!firstProcessCall) {
        firstProcessCall = true;
        System.out.println("[LOS] processClassWithFlags FIRST CALL: " + classType.getClassName());
    }
    try {
        LOSMixinNext mixin = getMixin();
        if (mixin != null) {
            mixin.accept(classNode);
            return ILaunchPluginService.ComputeFlags.SIMPLE_REWRITE;
        }
    } catch (Throwable t) {
        System.out.println("[LOS] processClassWithFlags error on " + classType.getClassName() + ": " + t.getMessage());
    }
    return ILaunchPluginService.ComputeFlags.NO_REWRITE;
}
```

**新增**：import 语句

```java
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.LaunchPluginHandler;
import java.lang.invoke.VarHandle;
import java.util.Map;
```

---

## 验证步骤

### 1. 编译验证
- 执行 `gradlew build` 确认编译通过
- 确认无语法错误、无 import 缺失

### 2. 运行时验证（通过日志确认）

修复后，日志中应该出现以下内容：

```
[LOS] TransformService initializing...
[LOS] LaunchPlugin registration: SUCCESS, registered as '0_loveofszh'
[LOS] LaunchPlugin registration: current plugins = [mixin, eventbus, slf4jfixer, ..., 0_loveofszh]
[LOS] MixinNext initialized
[LOS] processClassWithFlags FIRST CALL: <某个类名>
```

关键验证点：
- ✅ `[LOS] LaunchPlugin registration: SUCCESS` — 注册成功
- ✅ `current plugins` 列表包含 `0_loveofszh` — 确认在 Map 中
- ✅ `[LOS] MixinNext initialized` — LOSMixinNext 被初始化（processClassWithFlags 被调用时触发）
- ✅ `processClassWithFlags FIRST CALL` — processClassWithFlags 被调用

### 3. 功能验证

- 确认 LOSMixinNext 的 @MixinPro hooks 被应用到目标类
- 可以在 Util.java 的某个 hook 中添加 `System.out.println` 确认被调用
- 注意：被 EOP hook 的方法会被 EOP 覆盖（见上方分析），所以应该验证 EOP **没有** hook 的方法

### 4. 回归验证

- 确认 Minecraft 正常启动，无崩溃
- 确认其他 mod 正常工作（plugins Map 中其他插件不受影响）
- 确认 LoveOFSzh 的其他功能不受影响

---

## 假设与决策

### 假设
1. ModLauncher 10.0.9 的 `LaunchPluginHandler.plugins` 字段是 `Map<String, ILaunchPluginService>` 类型，由 `Collectors.toMap()` 创建（HashMap，可变）
2. `Launcher.INSTANCE` 和 `LaunchPluginHandler` 在 `TransformService.initialize()` 调用时已初始化
3. Helper 的 VarHandle 工具可以访问 `private final` 字段（通过 IMPL_LOOKUP）

### 决策
1. **使用 VarHandle 而非 Unsafe**：遵循项目约定（Helper.java 使用 VarHandle 绕过 native agent 反射阻断）
2. **注册到现有 Map 而非替换 Map**：使用 `plugins.put(key, this)` 而非替换整个 Map。原因：
   - 更简单，不需要自定义 Map 实现
   - 不会干扰其他插件的注册
   - 如果 Map 被其他 mod 替换为不可变 Map，put 会抛出 UnsupportedOperationException，会被 catch 捕获
3. **在 initialize() 和 onLoad() 都调用注册**：onLoad() 更早调用，initialize() 作为兜底。使用 `pluginRegistered` 标志避免重复注册
4. **不添加守护线程**：当前方案不包含 CoreProtector 类似的守护线程。如果其他 mod 替换 plugins Map 导致注册丢失，后续可以添加
5. **不替换 plugins Map**：与 ArcaneVortex 不同，我们只 put 不 replace。原因：LoveOFSzh 的目标是让自己的 hooks 生效，不需要拦截其他插件

---

## 后续任务（本次不实现）

修复 LOSMixinNext 注册后，需要解决 EOP ClassLoadHook 覆盖问题才能真正杀死 EOP 玩家。可能的方向：

1. **找到 EOP 没有 hook 的方法**，用 LOSMixinNext 添加新 hook
   - 候选：`SynchedEntityData.set()`（EOP 只 hook 了 get，没有 hook set）
   - 候选：`LivingEntity.onDeathUpdate()`（EOP 没有 hook，但 safeEntity 会重置 deathTime）
   - 候选：`ServerGamePacketListenerImpl` 相关方法（EOP 没有 hook 网络包处理）

2. **改造 DeathItem1**：右键使用时，通过 LOSMixinNext hook 触发的逻辑来杀死使用者自己

3. **考虑混合策略**：LOSMixinNext hooks + 其他非反射手段
