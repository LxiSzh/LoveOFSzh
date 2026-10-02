# los.ini 配置

文件位置：**游戏根目录 `los.ini`**。缺失时由 `LOSConfig` 按默认值创建，缺项自动追加（保留用户已改值）。

## 唯一读取点：`LOSConfig`

**所有配置只在 `com.lx.loveofszh.service.LOSConfig` 里解析一次**，时机是
`LOSEarlyWindowProvider`（ImmediateWindowProvider）的字段初始化——比任何 mod 的
transformation service 都早。之后全仓读的是那一份不可变快照：

```
LOSEarlyWindowProvider.cleanServiceEnabled  ← LOSConfig.bootAndGet("clean-service")   ← 这里解析文件
LOSEarlyWindowProvider.attackJvmtiEnabled   ← LOSConfig.bootAndGet("attack-jvmti")
        ↓ 同一份快照
LOSCore / LOSThread / Mixins / MixinNext / TransformService.getConfig()
        ↓ 另外一读（改不了，见下）
native los_klass_guard_x64.dll（DLL 就在 IWP 的 earlyLoadKlassGuardDll() 里 System.load，同一时刻）
```

> native 仍自己解析同一份文件——因为 DLL 里是硬编码的键名，未改 C++ 前无法消除。
> 但由于 DLL 加载就发生在 IWP 里，两边**是同一时刻读同一个文件**，不存在时序差。

### 取值优先级（对全部键生效）

1. 系统属性 `-Dlos.<key>`（以前只有 `clean-service` / `attack-jvmti` 两个支持，现在全部支持；启动时快照，运行中 `setProperty` 不参与）
2. `los.ini` 中的值（key 大小写不敏感）
3. `LOSConfig` 里的默认值

`isEnabled` 认 `true` 与 `mixin`（三态键的中间档）。

---

## 配置项（20 个写进 ini + 3 个细项覆盖键）

### 自修复

| 键 | 默认 | 说明 |
|---|---|---|
| `restore-self` | `true` | 修复 LOS 自身的类（被篡改时用 JAR 原字节重定义） |
| `restore-all` | `false` | 修复被篡改的 MC 类。**三态**：`false` / `mixin`（推荐）/ `true`（兼容模式） |
| `reapply-mixinpro` | `true` | 重新注入 LOS 补丁（MixinPro） |
| `retransform-mods` | `false` | 空壳化敌方 mod |

### 服务层防护

| 键 | 默认 | 说明 |
|---|---|---|
| `clean-service` | `true` | 清除敌方 Service/Transformer。也接受 `mixin` |
| `attack-jvmti` | `true` | 拦截敌方 RedefineClasses + 瘫痪 InstrumentationImpl |

### 反敌方注入

| 键 | 默认 | 说明 |
|---|---|---|
| `anti-inject` | `true` | **总闸**：反反射 / 反 Unsafe / 反 MethodHandle。关掉则三项全关 |
| `anti-exec` | `true` | 反拉新 JVM（ProcessBuilder/Runtime.exec）。⚠️ **native 直接读这一行**，不受 `anti-inject` 约束，不要改名 |
| `asm-guard` | `true` | 拒绝敌方调用 ASM 转换基础设施 |

**细项覆盖键**（默认不写进 ini，需要时手写）：

| 键 | 默认 | 说明 |
|---|---|---|
| `anti-reflect` | `true` | 只关反反射 |
| `anti-unsafe` | `true` | 只关反 Unsafe |
| `anti-methodhandle` | `true` | 只关反 MethodHandle |

`anti-inject=false` 时三项全关；`anti-inject=true` 时再看细项。

> `anti-exec` 为什么不合进总闸：native 的 `load_los_config()` 是按字面
> `strcmp("anti-exec")` 读文件的，改成跟着 `anti-inject` 走会出现"Java 关了、
> native 还开着"的不一致。等 DLL 支持整份配置下发（方案 B）再统一。

### 渲染 / 窗口

| 键 | 默认 | 说明 |
|---|---|---|
| `bind-swap-buffers` | `true` | 接管游戏画面渲染（关闭后死亡画面失效） |
| `disable-gdi` | `true` | 禁止 GDI 渲染 |
| `disable-window` | `true` | 阻止外部操纵游戏窗口 |
| `render-guard` | `true` | 渲染防御（DeathScreen / 自定义渲染器 / OutofScreen） |

### 原生守护（只有 native 读）

| 键 | 默认 | 说明 |
|---|---|---|
| `native-guard` | `true` | 原生自愈守护总开关：hook 自愈 / `.text` 自校验 / poller |
| `native-antidebug` | `true` | 原生反调试检测总开关 |
| `native-antidebug-hide-threads` | `false` | 守护线程对调试器隐身 |
| `native-guard-interval-ms` | `1000` | 守护校验周期（毫秒）。native 侧强制下限 **250** |
| `hook-hwbp` | `false` | 关键入口硬件写断点（实验性，DR0–DR3） |
| `hook-page-watch` | `false` | 关键入口 `PAGE_GUARD` 页监视（实验性） |

native 搜索路径：`LOS_CONFIG_FILE` 环境变量 > cwd > cwd/.. > config/ > ../config/ > mods/ > ../mods/ > exe 同目录。
找不到时打印 `[LOS] los.ini not found, using defaults`。

### 诊断

| 键 | 默认 | 说明 |
|---|---|---|
| `verbose-log` | `false` | 打印配置文件路径与全部键的生效值 |

---

## 已修复：`asm-guard` 与 `retransform-mods` 曾恒不生效

旧实现里 `TransformService.getConfig(key)` 走 native，而
`nativeGetConfig`（`los_klass_guard.cpp:10922`）只有三段 `strcmp`，认
`disable-gdi` / `disable-window` / `bind-swap-buffers`，**其余一律返回 `false`**。

因此：

- `asm-guard` —— 唯一读取点走 native → 恒 `false`，写了也从没启用过
- `retransform-mods` —— `MixinNext` 与 `TransformService.processClassWithFlags`
  两处走 native → `!false` 恒真 → **EOP 目标类永远被跳过**，"空壳化敌方 mod"从未生效

现在 `getConfig` 改读 `LOSConfig` 快照，两处恢复正常。

---

## 约定

- 加新键请同时加进 `LOSConfig.CONFIG_META`（否则不会自动生成到 ini，`verbose-log` 也打印不到）
- 若该键要被 native 消费，还得在 `los_klass_guard.cpp` 的 `load_los_config()` 里加一行并**重编 DLL**
- **被 native 消费的键不能改名/合并**，否则 native 侧静默失效（这正是 `anti-exec` 保持独立的原因）
- 只想临时改一个键做排障：用 `-Dlos.<key>=false`，不用改文件
