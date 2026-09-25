/**
 * LOS Klass Guard — 独立 JVM TI Agent DLL
 *
 * 双重防护路径：
 *   1. -agentpath 加载 → ClassFileLoadHook 在 Unsafe 初始加载时注入预编译守卫字节码
 *   2. System.load() 加载 → RegisterNatives 运行时替换 Unsafe.putInt/putIntVolatile 实现
 *
 * 两者通过 g_bytecodePatched 标志互斥，避免双重 hook。
 *
 * 编译 (MSVC x64):
 *   cl /LD /O2 /Fe:los_klass_guard_x64.dll los_klass_guard.cpp
 *      /I"%JAVA_HOME%\include" /I"%JAVA_HOME%\include\win32" jvm.lib user32.lib
 */

#include <windows.h>
#include <intrin.h>
#include <Psapi.h>
#include <tlhelp32.h>
#include <jni.h>
#include <jvmti.h>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <cwchar>
#include <string>
#include <map>
#include <vector>
#include <set>
#include <fstream>
#include <sstream>
#include <psapi.h>
#pragma comment(lib, "psapi.lib")
#include <bcrypt.h>
#pragma comment(lib, "bcrypt.lib")

// 构建时由 GenPatchedUnsafe.java 生成的补丁字节码（用于 -agentpath 路径）
#include "patched_unsafe.h"

// MinHook — 用于 OpenGL glClear 的 trampoline hook
#include "minhook/include/MinHook.h"
#pragma comment(lib, "minhook/lib/libMinHook.x64.lib")
// GDI 绘制（DrawDeathScreenGDI）需要 gdi32.lib
#pragma comment(lib, "gdi32.lib")

// ==================== LOS 配置（los.ini）====================

static bool g_cfgDisableGdi = true;
static bool g_cfgDisableWindow = true;
static bool g_cfgBindSwapBuffers = true;
static volatile bool g_antiExecEnabled = true;  // anti-exec：拦截敌方 ProcessBuilder 带 -javaagent 重启
static bool g_cfgVerboseLog = false;
#define LOS_VERBOSE(...) do { if (g_cfgVerboseLog) fprintf(stderr, __VA_ARGS__); } while (0)
static bool g_cfgLoaded = false;
// GuardCore 自愈守护配置（los.ini 可关）
static bool g_cfgNativeGuard = true;          // native-guard：hook 自愈 / .text 自校验 / poller 守护总开关
static bool g_cfgAntiDebug = true;            // native-antidebug：反调试检测总开关
static int  g_cfgGuardIntervalMs = 1000;      // native-guard-interval-ms：守护校验周期
static bool g_cfgAntiDebugHideThreads = false;// native-antidebug-hide-threads：守护线程对调试器隐身
static bool g_cfgHookHwBp = false;           // hook-hwbp：关键入口硬件写断点（实验性）
static bool g_cfgHookPageWatch = false;      // hook-page-watch：关键入口 PAGE_GUARD（实验性）
static std::string g_configDir; // los.ini 所在目录（用于 jar-scan 等定位游戏目录）

static std::string g_cfgGetValue(const std::map<std::string, std::string>& m, const std::string& key, const std::string& def) {
    auto it = m.find(key);
    return it != m.end() ? it->second : def;
}

// 大小写不敏感的键查找：将 key 与 map 中所有键都转小写比较。
static std::string g_cfgToLower(const std::string& s) {
    std::string r = s;
    for (size_t i = 0; i < r.size(); i++) {
        if (r[i] >= 'A' && r[i] <= 'Z') r[i] = r[i] - 'A' + 'a';
    }
    return r;
}

static std::string g_cfgGetValueCI(const std::map<std::string, std::string>& m, const std::string& key, const std::string& def) {
    std::string lk = g_cfgToLower(key);
    for (const auto& kv : m) {
        if (g_cfgToLower(kv.first) == lk) return kv.second;
    }
    return def;
}


static bool g_cfgIsEnabled(const std::map<std::string, std::string>& m, const std::string& key, bool defVal) {
    std::string lk = g_cfgToLower(key);
    for (const auto& kv : m) {
        if (g_cfgToLower(kv.first) == lk) {
            const std::string& v = kv.second;
            return v == "true" || v == "mixin";
        }
    }
    return defVal;
}

static void load_los_config() {
    if (g_cfgLoaded) return;

    char cwd[MAX_PATH] = {0};
    GetCurrentDirectoryA(MAX_PATH, cwd);

    std::vector<std::string> paths;
    paths.push_back(std::string(cwd) + "\\los.ini");
    paths.push_back(std::string(cwd) + "\\..\\los.ini");
    // Forge/Minecraft 常见配置目录
    paths.push_back(std::string(cwd) + "\\config\\los.ini");
    paths.push_back(std::string(cwd) + "\\..\\config\\los.ini");
    paths.push_back(std::string(cwd) + "\\mods\\los.ini");
    paths.push_back(std::string(cwd) + "\\..\\mods\\los.ini");

    char modulePath[MAX_PATH] = {0};
    if (GetModuleFileNameA(NULL, modulePath, MAX_PATH)) {
        std::string exeDir(modulePath);
        size_t lastSlash = exeDir.find_last_of("\\/");
        if (lastSlash != std::string::npos) {
            exeDir = exeDir.substr(0, lastSlash);
            paths.push_back(exeDir + "\\los.ini");
        }
    }

    // 允许通过环境变量 LOS_CONFIG_FILE 指定配置文件路径（覆盖一切搜索）
    char envPath[MAX_PATH] = {0};
    if (GetEnvironmentVariableA("LOS_CONFIG_FILE", envPath, MAX_PATH) > 0) {
        paths.insert(paths.begin(), std::string(envPath));
    }

    std::string foundPath;
    for (const auto& p : paths) {
        if (GetFileAttributesA(p.c_str()) != INVALID_FILE_ATTRIBUTES) {
            foundPath = p;
            break;
        }
    }

    std::map<std::string, std::string> config;

    if (!foundPath.empty()) {
        std::ifstream ifs(foundPath);
        std::string line;
        while (std::getline(ifs, line)) {
            size_t start = line.find_first_not_of(" \t\r\n");
            if (start == std::string::npos) continue;
            if (line[start] == '#' || line[start] == ';') continue;
            size_t eq = line.find('=', start);
            if (eq == std::string::npos) continue;
            std::string key = line.substr(start, line.find_last_not_of(" \t\r\n", eq - 1) - start + 1);
            size_t valStart = line.find_first_not_of(" \t", eq + 1);
            if (valStart == std::string::npos) { config[key] = ""; continue; }
            std::string val = line.substr(valStart, line.find_last_not_of(" \t\r\n") - valStart + 1);
            config[key] = val;
        }
        // 保存 los.ini 所在目录，供 jar-scan 等使用
        size_t lastSep = foundPath.find_last_of("\\/");
        if (lastSep != std::string::npos) {
            g_configDir = foundPath.substr(0, lastSep);
        } else {
            g_configDir = foundPath;
        }
    } else {
        fprintf(stderr, "[LOS] los.ini not found, using defaults\n");
    }

    g_cfgDisableGdi        = g_cfgIsEnabled(config, "disable-gdi", true);
    g_cfgDisableWindow     = g_cfgIsEnabled(config, "disable-window", true);
    g_cfgBindSwapBuffers   = g_cfgIsEnabled(config, "bind-swap-buffers", true);
    // anti-exec：拦截敌方 ProcessBuilder 带 -javaagent 的重启（默认开，尽早 hook）
    g_antiExecEnabled      = g_cfgIsEnabled(config, "anti-exec", true);
    g_cfgVerboseLog        = g_cfgIsEnabled(config, "verbose-log", false);

    // GuardCore 自愈守护配置
    g_cfgNativeGuard       = g_cfgIsEnabled(config, "native-guard", true);
    g_cfgAntiDebug         = g_cfgIsEnabled(config, "native-antidebug", true);
    g_cfgGuardIntervalMs   = atoi(g_cfgGetValueCI(config, "native-guard-interval-ms", "1000").c_str());
    if (g_cfgGuardIntervalMs < 250)   g_cfgGuardIntervalMs = 250;
    if (g_cfgGuardIntervalMs > 60000) g_cfgGuardIntervalMs = 60000;
    g_cfgAntiDebugHideThreads = g_cfgIsEnabled(config, "native-antidebug-hide-threads", false);
    g_cfgHookHwBp           = g_cfgIsEnabled(config, "hook-hwbp", false);
    g_cfgHookPageWatch      = g_cfgIsEnabled(config, "hook-page-watch", false);

    if (g_cfgVerboseLog) {
        fprintf(stderr, "[LOS] config: disable-gdi=%d disable-window=%d bind-swap-buffers=%d native-guard=%d antidebug=%d guard-interval=%dms hook-hwbp=%d hook-page-watch=%d\n",
            (int)g_cfgDisableGdi, (int)g_cfgDisableWindow, (int)g_cfgBindSwapBuffers,
            (int)g_cfgNativeGuard, (int)g_cfgAntiDebug, (int)g_cfgGuardIntervalMs,
            (int)g_cfgHookHwBp, (int)g_cfgHookPageWatch);
    }

    g_cfgLoaded = true;
}

// ==================== 全局状态 ====================

static JavaVM* g_jvm = nullptr;
static jvmtiEnv* g_jvmti = nullptr;

// ClassFileLoadHook 路径（-agentpath）标志
static volatile bool g_bytecodePatched = false;
static volatile bool g_bytecodeHookCalled = false;

// RegisterNatives 路径（System.load）标志
static volatile bool g_hooked = false;

static HMODULE g_selfModule = nullptr;

// Instrumentation 守卫状态
static volatile bool g_instrGuardActive = false;
static volatile bool g_instrNativeRegPending = false;
static volatile bool g_instrBytecodeInjected = false;

// ASM 路径：预缓存 TransformService 类和方法，供 classFileLoadHook 回调中使用
// 替代 native 层 transform_instrumentation_impl 的硬编码常量池匹配（pig2mod 改字节码结构就失效）
static jclass g_transformServiceClass = nullptr;
static jmethodID g_transformAsmMethod = nullptr;
static jmethodID g_transformManagerAsmMethod = nullptr;
// 反反射 ASM 转换方法（Field/Method）
static jmethodID g_transformFieldAsmMethod = nullptr;
static jmethodID g_transformMethodAsmMethod = nullptr;

// ASM 转换后的字节码缓存（由 classFileLoadHook 写入，供 RedefineClasses 重试用）
// 当 RetransformClasses 返回 JVMTI_ERROR_UNMODIFIABLE_CLASS (err=63) 但 hook 已成功转换时，
// 用 g_orig_jvmti_RedefineClasses 直接替换字节码（绕过 vtable hook 的不可修改限制）
static unsigned char* g_asmTransformedBytes = nullptr;
static jint g_asmTransformedLen = 0;

// ==================== GuardCore：自愈守护核心（前向声明区）====================
// 纯 Win32 watchdog 线程：hook 完整性自愈 / 本 DLL .text 自校验 / 反调试 /
// JSNI poller 心跳重生。native 重绑定（抗 UnregisterNatives）挂在 poller 线程。
// 实现位于文件末尾（需要引用全部 hook 函数定义）。
// 注意：本区必须在 Process Exit Guard 之前 —— 安装点会调用 guard_register_hook 等接口。

// ---- 守卫总开关 / 心跳 ----
static volatile LONG64 g_guardAliveCounter = 0;      // watchdog 自身心跳
static volatile LONG64 g_pollerHeartbeat = 0;        // JSNI poller 心跳（poller 循环递增）
static HANDLE g_guardThread = nullptr;
static volatile bool g_guardThreadRunning = false;
static volatile bool g_guardExitAllowing = false;    // LOS 合法退出进行中：跳过 exit hook 自愈
// GuardCore 全局 hook 选主：同进程可能有 Layer Service / Transformer 等多份 LOS DLL。
// 只有 owner 运行自愈 watchdog；否则两个实例会把彼此的 GetEnv/JVMTI/ExitProcess hook
// 误判为篡改并无限重装（tamper 计数持续上涨）。
static HANDLE g_guardCoreOwnerMap = nullptr;
static volatile LONG* g_guardCoreOwnerFlag = nullptr;  // 0=无主, 1=owner 已选定
static bool g_guardCoreOwner = false;
static volatile LONG g_guardRespawnPollerCount = 0;

// ---- 状态计数器（nativeGetGuardStatus 打包返回）----
static volatile LONG g_guardHookTamperCount = 0;     // hook 被摘除/篡改并自愈次数
static volatile LONG g_guardTextTamperCount = 0;     // 本 DLL .text 被篡改并恢复次数
static volatile LONG g_guardDebugDetectCount = 0;    // 调试器检测命中次数
static volatile LONG g_guardForeignDrCount = 0;      // 敌方 DR 硬件断点（落在本 DLL）检测次数
static volatile LONG g_guardRemoteThreadCount = 0;   // 可疑模块外线程检测次数
static volatile LONG g_guardRebindCount = 0;         // native 重绑定成功次数（抗 UnregisterNatives/劫持）
static volatile LONG g_guardRebindFailCount = 0;     // native 重绑定失败次数

// ---- inline hook 快照表（原始字节 + 我方安装后字节）----
struct GuardHookEntry {
    const char* name;
    BYTE* addr;
    BYTE pristine[16];      // 安装前原始字节（自愈时先恢复原始）
    BYTE installed[16];     // 我方安装后的字节（校验基准）
    int patchLen;
    bool mhManaged;         // MinHook 管理（可用 MH_EnableHook 重放）
    volatile bool armed;    // false = 合法解除（跳过自愈）
    uintptr_t expectedJumpTarget; // 我方安装后入口跳转的真实目标（跨 2GB 时是 MinHook relay buffer，不在本 DLL 内）
    volatile LONG64 lastTamperLogTick;
    volatile LONG tamperLogSuppressed;
    bool hookHwBpEligible;
    volatile bool hookHwBpArmed;
    int hookHwBpSlot;
    uintptr_t hookHwBpAddr;
    unsigned hookHwBpLen;
    volatile LONG hookHwBpHits;
    volatile DWORD64 hookHwBpLastRip;
    volatile LONG hookPageEligible;
    volatile LONG hookPageHits;
    volatile DWORD64 hookPageLastRip;
};
#define GUARD_HOOK_MAX 16
static GuardHookEntry g_guardHooks[GUARD_HOOK_MAX];
static volatile LONG g_guardHookCount = 0;

struct HookPageWatchEntry {
    uintptr_t pageBase;
    DWORD baseProtect;
    volatile bool armed;
    volatile LONG entryMask;
};
#define HOOK_PAGE_WATCH_MAX 8
static HookPageWatchEntry g_hookPages[HOOK_PAGE_WATCH_MAX];
static volatile LONG g_hookPageCount = 0;
static SYSTEM_INFO g_hookPageSystemInfo = {};
static volatile bool g_hookHwBpActive = false;
static volatile bool g_hookPageWatchActive = false;
static volatile LONG g_hookHwBpRefreshCount = 0;
static volatile LONG g_hookPageFaultCount = 0;
static __declspec(thread) LONG t_hookHwBpPendingMask = 0;
static __declspec(thread) int t_hookHwBpPendingEntry[4] = {-1, -1, -1, -1};
static __declspec(thread) DWORD64 t_hookHwBpSavedDr7 = 0;
static __declspec(thread) DWORD64 t_hookHwBpSavedEflags = 0;
static __declspec(thread) DWORD64 t_hookHwBpWriterRip = 0;
static __declspec(thread) LONG t_hookPagePending = 0;
static __declspec(thread) int t_hookPagePendingEntry = -1;
static __declspec(thread) uintptr_t t_hookPagePendingBase = 0;
static __declspec(thread) DWORD64 t_hookPageSavedEflags = 0;
static __declspec(thread) bool t_hookPagePendingWrite = false;
static __declspec(thread) bool t_hookPageInternalWrite = false;
static void* g_hookWatchVehHandle = nullptr;

// ---- 本 DLL .text 完整性 ----
static BYTE* g_guardTextBackup = nullptr;
static uintptr_t g_guardTextBase = 0;
static SIZE_T g_guardTextSize = 0;
static volatile bool g_guardTextCaptured = false;
static UINT64 g_guardTextHashBase = 0;    // 基线哈希
static UINT64 g_guardTextHashCur = 0;     // 当前轮累计哈希
static volatile SIZE_T g_guardTextHashCursor = 0;

// ---- native 重绑定注册表（抗 UnregisterNatives / 敌方 RegisterNatives 劫持）----
#define REBIND_IDX_TRANSFORMSERVICE 0
#define REBIND_IDX_NATIVEUNSAFE     1
#define REBIND_IDX_LOSNATIVEBRIDGE  2
#define REBIND_IDX_EARLYWINDOW      3
#define REBIND_IDX_LOSRESDEC        4
#define REBIND_IDX_CLIENTDEATHPLAYER 5
#define REBIND_IDX_CLIENTGODPLAYER   6
#define REBIND_IDX_SERVERGODPLAYER   7
#define REBIND_IDX_SERVERDEATHPLAYER 8
#define REBIND_ENTRY_COUNT 9
struct RebindEntry {
    const char* className;
    jclass cls;                       // 全局引用（首次捕获后持有）
    const JNINativeMethod* methods;   // 由实现区定义的静态表
    jint methodCount;
    volatile LONG failCount;
    volatile LONG retryBackoff;       // 失败退避（tick 数）
    volatile LONG scanMissCount;      // 未捕获类时跳过计数（每 30 tick 重扫一次）
};
static RebindEntry g_rebindEntries[REBIND_ENTRY_COUNT];
static CRITICAL_SECTION g_rebindLock;

// ---- GuardCore 对外接口（实现区在文件末尾）----
static bool guard_core_try_become_owner();
static void guard_core_start();
static void guard_core_stop();
static void guard_core_allow_exit();
static void guard_register_hook(const char* name, void* addr, const BYTE* pristine, int patchLen, bool mhManaged);
static void guard_hook_set_armed(const char* name, bool armed);
static uintptr_t guard_parse_jump_target(BYTE* p);
static bool guard_addr_in_self_module(uintptr_t addr);
static bool guard_hook_is_critical(const char* name);
static void guard_hook_watch_refresh();
static void guard_hook_watch_report();
static bool guard_hook_watch_write_entry(GuardHookEntry& e);
static bool guard_hook_page_set_guard(uintptr_t pageBase, bool enabled);
static void guard_hook_page_suppress_range(BYTE* addr, SIZE_T len, bool rearm);
static void guard_hook_watch_install_veh();
static LONG CALLBACK guard_hook_watch_veh(PEXCEPTION_POINTERS ep);
static void guard_hook_watch_shutdown();
static void guard_rebind_capture(JNIEnv* env, int idx);
static void guard_rebind_tick(JNIEnv* env);
static void funcfix_reassert();
static DWORD WINAPI guard_watchdog_thread(LPVOID);
// FuncFix 对抗全局量（定义前置于 CreateThread 钩子，供新线程出生布防使用）
static jvmtiInterface_1_* g_jvmtiIfaceSaved = nullptr;
static volatile bool g_funcfixDrActive = false;
static uintptr_t g_ffDr3Target = 0;
static void funcfix_apply_thread(HANDLE h);

// ==================== Process Exit Guard（Native 层）====================
// hook Windows API 和 JVM 函数阻止敌方 mod 强制退出进程
// pig2mod/SilentLoveSword 等对抗型 mod 会调用 Runtime.getRuntime().halt() 强制退出
// halt() 不经过 SecurityManager.checkExit，必须 native 层拦截
// Runtime.halt() → JVM_Halt (jvm.dll) → ExitProcess (kernel32.dll)
static void (WINAPI* g_orig_ExitProcess)(UINT uExitCode) = nullptr;
static BOOL (WINAPI* g_orig_TerminateProcess)(HANDLE hProcess, UINT uExitCode) = nullptr;
static volatile bool g_exitGuardEnabled = false;
// ==================== Anti-Exec（Native 层）====================
// hook kernel32!CreateProcessW/CreateProcessA，拦截敌方（pig2mod）用 ProcessBuilder
// 带 -javaagent 重新拉起 Minecraft JVM 的"带参重启"。
// 由 JSNI 命令 SetAntiExec 启用（受 los.ini anti-exec 开关控制）。
static BOOL (WINAPI* g_orig_CreateProcessW)(LPCWSTR, LPWSTR, LPSECURITY_ATTRIBUTES, LPSECURITY_ATTRIBUTES, BOOL, DWORD, LPVOID, LPCWSTR, LPSTARTUPINFOW, LPPROCESS_INFORMATION) = nullptr;
static BOOL (WINAPI* g_orig_CreateProcessA)(LPCSTR, LPSTR, LPSECURITY_ATTRIBUTES, LPSECURITY_ATTRIBUTES, BOOL, DWORD, LPVOID, LPCSTR, LPSTARTUPINFOA, LPPROCESS_INFORMATION) = nullptr;
static volatile bool g_execGuardEnabled = false;
// 合法退出进行中：LOS 自己判定为合法后置位，放行后续 ExitProcess/TerminateProcess
static volatile bool g_legitExitInProgress = false;
// 崩溃退出闩锁 — 一旦检测到 JVM 崩溃/错误上报特征（退出码 1/-1 或调用方在 jvm.dll 内），
// 立即置位并永久放行所有后续退出。这能彻底杜绝 JVM 错误上报系统因进程未终止而反复重试、
// 递归刷日志（"error occurred during error reporting" 无限循环）甚至栈溢出。
static volatile LONG g_crashExitLatched = 0;
// 普通退出拦截计数 — 非崩溃、非合法路径的 ExitProcess 被连续拦截的次数。
// 超过阈值后同样闩锁放行，避免 GPU 驱动崩溃等场景误锁导致进程无法退出。
static volatile LONG g_crashExitCount = 0;
#define CRASH_EXIT_THRESHOLD 3

// 判断某地址是否位于 jvm.dll 模块内。
// 用于识别 JVM 自身崩溃/错误上报路径的退出调用：JVM 出错时会在 jvm.dll 内调用
// ExitProcess(-1) 终止进程，若我们也拦截它，错误上报循环会反复重试并递归 → 栈溢出。
// 因此凡是 return address 落在 jvm.dll 内的退出调用一律放行，只拦截外部敌对调用。
static bool IsAddrInJvm(const void* addr) {
    if (!addr) return false;
    HMODULE jvm = GetModuleHandleW(L"jvm.dll");
    if (!jvm) return false;
    HMODULE mod = nullptr;
    if (GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS |
                           GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                           (LPCWSTR)addr, &mod)) {
        return mod == jvm;
    }
    return false;
}

// 回调 Java 层判断当前退出调用栈是否来自敌对服务。
// 失败/异常一律默认放行（保证游戏正常退出不会挂起）。
static bool nativeIsHostileExit(JNIEnv* env) {
    if (!env) return false;
    static jclass g_providerClass = nullptr;
    static jmethodID g_hostileMethod = nullptr;
    if (g_providerClass == nullptr) {
        jclass cls = env->FindClass("com/lx/loveofszh/service/LOSEarlyWindowProvider");
        if (cls == nullptr) { env->ExceptionClear(); return false; }
        g_providerClass = (jclass)env->NewGlobalRef(cls);
        if (g_providerClass == nullptr) { env->ExceptionClear(); return false; }
        g_hostileMethod = env->GetStaticMethodID(g_providerClass, "nativeQueryHostileExit", "()Z");
        if (g_hostileMethod == nullptr) { env->ExceptionClear(); return false; }
    }
    jboolean hostile = env->CallStaticBooleanMethod(g_providerClass, g_hostileMethod);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    return hostile == JNI_TRUE;
}

// hook ExitProcess — 仅拦截敌对退出；JVM 崩溃/错误上报退出、合法退出一律放行。
// 关键：JVM 自身崩溃时 os::exit 调 ExitProcess(1) / ExitProcess(-1)（经 CRT 间接调用，
// return address 在 ucrtbase 而非 jvm.dll），故按退出码 1 / 0xFFFFFFFF 直接放行并置位闩锁；
// 一旦闩锁置位，后续所有 ExitProcess 均放行，杜绝错误上报递归/刷日志。
static void WINAPI hook_ExitProcess(UINT uExitCode) {
    // 崩溃退出闩锁已置位 → 一律放行（JVM 已处于崩溃/错误上报流程，绝不拦截）
    if (g_crashExitLatched) {
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }
    // JVM 自身崩溃/出错上报的退出：退出码 1 或 -1 直接放行并置位闩锁
    if (uExitCode == 1 || uExitCode == (UINT)-1) {
        InterlockedExchange(&g_crashExitLatched, 1);
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }
    // JVM 自身模块内发起的退出：放行并置位闩锁
    if (IsAddrInJvm(_ReturnAddress())) {
        InterlockedExchange(&g_crashExitLatched, 1);
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }
    if (g_legitExitInProgress) {
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }
    // 普通退出拦截计数 — 非崩溃、非合法路径的 ExitProcess 被连续拦截的次数。
    // 超过阈值后闩锁放行，避免 GPU 驱动崩溃等场景（ExitProcess 来自 nvoglv64.dll 等
    // 非 jvm.dll 模块、退出码非 1/-1）误锁导致进程无法退出、错误上报递归。
    LONG count = InterlockedIncrement(&g_crashExitCount);
    if (count > CRASH_EXIT_THRESHOLD) {
        InterlockedExchange(&g_crashExitLatched, 1);
        fprintf(stderr, "[LOS] ExitGuard: ALLOWED ExitProcess(%u) after %d blocks (crash exit)\n", uExitCode, (int)count - 1);
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }
    fprintf(stderr, "[LOS] ExitGuard: BLOCKED ExitProcess(%u) count=%d\n", uExitCode, (int)count);
    // 不调用 g_orig_ExitProcess，直接返回，进程继续运行
}

// hook TerminateProcess — 阻止强制终止（仅当目标是自身进程时）
// JVM 自身崩溃/错误上报路径（return address 在 jvm.dll 内）同样放行，避免阻塞导致递归；
// 崩溃退出闩锁置位后一律放行，杜绝错误上报递归。
static BOOL WINAPI hook_TerminateProcess(HANDLE hProcess, UINT uExitCode) {
    // 崩溃退出闩锁已置位 → 一律放行（JVM 已处于崩溃/错误上报流程，绝不拦截）
    if (g_crashExitLatched) {
        if (g_orig_TerminateProcess) return g_orig_TerminateProcess(hProcess, uExitCode);
        return TRUE;
    }
    // 只拦截对自身进程的 TerminateProcess 调用
    DWORD targetPid = GetProcessId(hProcess);
    DWORD selfPid = GetCurrentProcessId();
    if (targetPid == selfPid || hProcess == nullptr || hProcess == GetCurrentProcess()) {
        // JVM 自身崩溃/出错上报的终止：放行并置位闩锁
        if (IsAddrInJvm(_ReturnAddress())) {
            InterlockedExchange(&g_crashExitLatched, 1);
            if (g_orig_TerminateProcess) return g_orig_TerminateProcess(hProcess, uExitCode);
        }
        if (g_legitExitInProgress && g_orig_TerminateProcess) {
            return g_orig_TerminateProcess(hProcess, uExitCode);
        }
        fprintf(stderr, "[LOS] ExitGuard: BLOCKED TerminateProcess(self, %u)\n", uExitCode);
        // 返回 TRUE 假装成功，但不实际终止
        return TRUE;
    }
    // 对其他进程的 TerminateProcess 调用放行
    return g_orig_TerminateProcess(hProcess, uExitCode);
}

/**
 * 安装 Native 层进程退出守卫
 * hook JVM_Halt/JVM_Exit (jvm.dll) 和 ExitProcess/TerminateProcess (kernel32.dll)
 * 阻止敌方 mod 通过任何方式强制退出
 */
static void install_native_exit_guard() {
    if (g_exitGuardEnabled) return;

    if (MH_Initialize() != MH_OK && MH_Initialize() != MH_ERROR_ALREADY_INITIALIZED) {
        fprintf(stderr, "[LOS] ExitGuard: MH_Initialize failed\n");
        return;
    }

    // 1.（已废弃）JVM_Halt / JVM_Exit 的 hook 已移除——
    //    敌对 Runtime.halt() 最终仍会落到 kernel32 的 ExitProcess，由下面的 hook 兜底拦截；
    //    JVM 自身崩溃/错误上报路径则不经过 JVM_Halt，天然不会被本守卫拦截。
    //    直接 hook kernel32.dll 的 ExitProcess

    // 2. hook kernel32.dll 的 ExitProcess
    HMODULE k32 = GetModuleHandleW(L"kernel32.dll");
    if (!k32) {
        fprintf(stderr, "[LOS] ExitGuard: kernel32.dll not found\n");
        return;
    }

    FARPROC exitProc = GetProcAddress(k32, "ExitProcess");
    if (exitProc) {
        BYTE pristine[16];
        std::memcpy(pristine, (BYTE*)exitProc, 16);
        if (MH_CreateHook((LPVOID)exitProc, &hook_ExitProcess, (LPVOID*)&g_orig_ExitProcess) == MH_OK) {
            if (MH_EnableHook((LPVOID)exitProc) == MH_OK) {
                guard_register_hook("ExitProcess", (void*)exitProc, pristine, 16, true);
                fprintf(stderr, "[LOS] ExitGuard: hooked ExitProcess at %p\n", (void*)exitProc);
            } else {
                fprintf(stderr, "[LOS] ExitGuard: MH_EnableHook ExitProcess failed\n");
            }
        } else {
            fprintf(stderr, "[LOS] ExitGuard: MH_CreateHook ExitProcess failed\n");
        }
    }

    // 3. hook kernel32.dll 的 TerminateProcess
    FARPROC termProc = GetProcAddress(k32, "TerminateProcess");
    if (termProc) {
        BYTE pristine[16];
        std::memcpy(pristine, (BYTE*)termProc, 16);
        if (MH_CreateHook((LPVOID)termProc, &hook_TerminateProcess, (LPVOID*)&g_orig_TerminateProcess) == MH_OK) {
            if (MH_EnableHook((LPVOID)termProc) == MH_OK) {
                guard_register_hook("TerminateProcess", (void*)termProc, pristine, 16, true);
                fprintf(stderr, "[LOS] ExitGuard: hooked TerminateProcess at %p\n", (void*)termProc);
            } else {
                fprintf(stderr, "[LOS] ExitGuard: MH_EnableHook TerminateProcess failed\n");
            }
        } else {
            fprintf(stderr, "[LOS] ExitGuard: MH_CreateHook TerminateProcess failed\n");
        }
    }

    g_exitGuardEnabled = true;
    fprintf(stderr, "[LOS] ExitGuard: native exit guard installed\n");
}

// 大小写不敏感的宽字符子串查找（用于在命令行中定位 -javaagent / BootstrapLauncher）。
static bool wstr_contains_ci(const wchar_t* haystack, const wchar_t* needle) {
    if (!haystack || !needle) return false;
    size_t needleLen = wcslen(needle);
    if (needleLen == 0) return false;
    for (const wchar_t* p = haystack; *p; ++p) {
        size_t i = 0;
        for (; i < needleLen; ++i) {
            wchar_t a = p[i];
            wchar_t b = needle[i];
            if (a == 0) return false;
            if (a >= L'A' && a <= L'Z') a += (wchar_t)(L'a' - L'A');
            if (b >= L'A' && b <= L'Z') b += (wchar_t)(L'a' - L'A');
            if (a != b) break;
        }
        if (i == needleLen) return true;
    }
    return false;
}

// 大小写不敏感的窄字符子串查找。
static bool str_contains_ci(const char* haystack, const char* needle) {
    if (!haystack || !needle) return false;
    size_t needleLen = strlen(needle);
    if (needleLen == 0) return false;
    for (const char* p = haystack; *p; ++p) {
        size_t i = 0;
        for (; i < needleLen; ++i) {
            char a = p[i];
            char b = needle[i];
            if (a == 0) return false;
            if (a >= 'A' && a <= 'Z') a += (char)('a' - 'A');
            if (b >= 'A' && b <= 'Z') b += (char)('a' - 'A');
            if (a != b) break;
        }
        if (i == needleLen) return true;
    }
    return false;
}

// 判定命令行是否为敌方"带参重启"（Forge 重拉 + -javaagent）。
static bool is_hostile_restart_w(const wchar_t* cmd) {
    if (!cmd) return false;
    return wstr_contains_ci(cmd, L"-javaagent") && wstr_contains_ci(cmd, L"BootstrapLauncher");
}

static bool is_hostile_restart_a(const char* cmd) {
    if (!cmd) return false;
    return str_contains_ci(cmd, "-javaagent") && str_contains_ci(cmd, "BootstrapLauncher");
}

static BOOL WINAPI hook_CreateProcessW(
    LPCWSTR lpApplicationName, LPWSTR lpCommandLine,
    LPSECURITY_ATTRIBUTES lpProcessAttributes, LPSECURITY_ATTRIBUTES lpThreadAttributes,
    BOOL bInheritHandles, DWORD dwCreationFlags, LPVOID lpEnvironment,
    LPCWSTR lpCurrentDirectory, LPSTARTUPINFOW lpStartupInfo,
    LPPROCESS_INFORMATION lpProcessInformation) {
    if (g_antiExecEnabled) {
        const wchar_t* cmd = lpCommandLine ? lpCommandLine : lpApplicationName;
        if (is_hostile_restart_w(cmd)) {
            fprintf(stderr, "[LOS] AntiExec: BLOCKED CreateProcessW (hostile restart with -javaagent)\n");
            SetLastError(ERROR_ACCESS_DENIED);
            return FALSE;
        }
    }
    if (g_orig_CreateProcessW) {
        return g_orig_CreateProcessW(lpApplicationName, lpCommandLine, lpProcessAttributes,
            lpThreadAttributes, bInheritHandles, dwCreationFlags, lpEnvironment,
            lpCurrentDirectory, lpStartupInfo, lpProcessInformation);
    }
    return FALSE;
}

static BOOL WINAPI hook_CreateProcessA(
    LPCSTR lpApplicationName, LPSTR lpCommandLine,
    LPSECURITY_ATTRIBUTES lpProcessAttributes, LPSECURITY_ATTRIBUTES lpThreadAttributes,
    BOOL bInheritHandles, DWORD dwCreationFlags, LPVOID lpEnvironment,
    LPCSTR lpCurrentDirectory, LPSTARTUPINFOA lpStartupInfo,
    LPPROCESS_INFORMATION lpProcessInformation) {
    if (g_antiExecEnabled) {
        const char* cmd = lpCommandLine ? lpCommandLine : lpApplicationName;
        if (is_hostile_restart_a(cmd)) {
            fprintf(stderr, "[LOS] AntiExec: BLOCKED CreateProcessA (hostile restart with -javaagent)\n");
            SetLastError(ERROR_ACCESS_DENIED);
            return FALSE;
        }
    }
    if (g_orig_CreateProcessA) {
        return g_orig_CreateProcessA(lpApplicationName, lpCommandLine, lpProcessAttributes,
            lpThreadAttributes, bInheritHandles, dwCreationFlags, lpEnvironment,
            lpCurrentDirectory, lpStartupInfo, lpProcessInformation);
    }
    return FALSE;
}

/**
 * 安装 Native 层 Anti-Exec 守卫：hook kernel32!CreateProcessW/CreateProcessA，
 * 拦截 pig2mod 的 ProcessBuilder 带参重启（-javaagent + BootstrapLauncher）。
 */
static void install_native_exec_guard() {
    if (g_execGuardEnabled) return;

    if (MH_Initialize() != MH_OK && MH_Initialize() != MH_ERROR_ALREADY_INITIALIZED) {
        fprintf(stderr, "[LOS] AntiExec: MH_Initialize failed\n");
        return;
    }

    HMODULE k32 = GetModuleHandleW(L"kernel32.dll");
    if (!k32) {
        fprintf(stderr, "[LOS] AntiExec: kernel32.dll not found\n");
        return;
    }

    FARPROC cpw = GetProcAddress(k32, "CreateProcessW");
    if (cpw) {
        BYTE pristine[16];
        std::memcpy(pristine, (BYTE*)cpw, 16);
        if (MH_CreateHook((LPVOID)cpw, &hook_CreateProcessW, (LPVOID*)&g_orig_CreateProcessW) == MH_OK) {
            if (MH_EnableHook((LPVOID)cpw) == MH_OK) {
                guard_register_hook("CreateProcessW", (void*)cpw, pristine, 16, true);
                fprintf(stderr, "[LOS] AntiExec: hooked CreateProcessW at %p\n", (void*)cpw);
            } else {
                fprintf(stderr, "[LOS] AntiExec: MH_EnableHook CreateProcessW failed\n");
            }
        } else {
            fprintf(stderr, "[LOS] AntiExec: MH_CreateHook CreateProcessW failed\n");
        }
    }

    FARPROC cpa = GetProcAddress(k32, "CreateProcessA");
    if (cpa) {
        BYTE pristine[16];
        std::memcpy(pristine, (BYTE*)cpa, 16);
        if (MH_CreateHook((LPVOID)cpa, &hook_CreateProcessA, (LPVOID*)&g_orig_CreateProcessA) == MH_OK) {
            if (MH_EnableHook((LPVOID)cpa) == MH_OK) {
                guard_register_hook("CreateProcessA", (void*)cpa, pristine, 16, true);
                fprintf(stderr, "[LOS] AntiExec: hooked CreateProcessA at %p\n", (void*)cpa);
            } else {
                fprintf(stderr, "[LOS] AntiExec: MH_EnableHook CreateProcessA failed\n");
            }
        } else {
            fprintf(stderr, "[LOS] AntiExec: MH_CreateHook CreateProcessA failed\n");
        }
    }

    g_execGuardEnabled = true;
    fprintf(stderr, "[LOS] AntiExec: native exec guard installed\n");
}

/**
 * 解锁退出守卫 — 仅供 LOS 自己正常退出时调用
 * 禁用所有 hook 后调用原始 ExitProcess
 */
extern "C" JNIEXPORT void JNICALL
Java_com_lx_loveofszh_service_LOSEarlyWindowProvider_nativeAllowExit(JNIEnv* env, jclass cls, jint code) {
    guard_rebind_capture(env, REBIND_IDX_EARLYWINDOW);
    fprintf(stderr, "[LOS] ExitGuard: nativeAllowExit(%d) called, restoring all hooks\n", (int)code);

    // GuardCore：合法退出进行中 — 退出 hook 自愈在退出期间必须停手，
    // 否则 watchdog 会在 MH_DisableHook 与 ExitProcess 之间把 hook 重装回来导致退出被拦。
    guard_core_allow_exit();

    // 禁用所有 hook
    HMODULE k32 = GetModuleHandleW(L"kernel32.dll");
    if (k32) {
        FARPROC exitProc = GetProcAddress(k32, "ExitProcess");
        FARPROC termProc = GetProcAddress(k32, "TerminateProcess");
        if (exitProc) MH_DisableHook((LPVOID)exitProc);
        if (termProc) MH_DisableHook((LPVOID)termProc);
    }

    g_exitGuardEnabled = false;

    // 调用原始 ExitProcess
    if (g_orig_ExitProcess) {
        g_orig_ExitProcess((UINT)code);
    } else {
        // fallback：直接调 ExitProcess（hook 已禁用）
        ExitProcess((UINT)code);
    }
}

static std::map<std::string, std::vector<unsigned char>> g_class_originals;
static CRITICAL_SECTION g_class_cache_lock;
static volatile bool g_class_cache_ready = false;

// Native 端 jar 扫描状态
//   g_jar_scan_done       — 扫描流程已执行（无论成败）
//   g_jar_scan_succeeded  — 扫描成功找到 LOS jar 并缓存了至少一个类
//   g_losBlockCount       — 因 LOS 类不在缓存而被阻断的加载次数
static volatile bool g_jar_scan_done = false;
static volatile bool g_jar_scan_succeeded = false;
static volatile LONG g_losBlockCount = 0;

// 信任包前缀列表（动态设置）
static char** g_trustedPackages = nullptr;
static int   g_trustedPackageCount = 0;

// ---- GetEnv vtable hook ----
typedef jint (JNICALL *GetEnvFn)(JavaVM*, void**, jint);
static GetEnvFn g_orig_GetEnv = nullptr;
static volatile bool g_getEnvHooked = false;
static volatile LONG g_getEnvPassCount = 0;

// ---- jvmti vtable hook indices (0-based) ----
// 用 offsetof 自动计算 vtable 索引，兼容所有 JDK 版本（GetAllModules 等 JDK 9+ 新增函数会自动偏移）
#include <cstddef>
#define JVMTI_VT_IDX_OF(member) (offsetof(jvmtiInterface_1_, member) / sizeof(void*))
#define JVMTI_VT_IDX_SetEventCallbacks    JVMTI_VT_IDX_OF(SetEventCallbacks)
#define JVMTI_VT_IDX_RedefineClasses       JVMTI_VT_IDX_OF(RedefineClasses)
#define JVMTI_VT_IDX_RetransformClasses   JVMTI_VT_IDX_OF(RetransformClasses)

// Original jvmti function pointers
typedef jvmtiError (JNICALL *JvmtiSetEventCallbacksFn)(jvmtiEnv*, const jvmtiEventCallbacks*, jint);
typedef void (JNICALL *JvmtiClassFileLoadHookFn)(jvmtiEnv*, JNIEnv*, jclass, jobject, const char*, jobject, jint, const unsigned char*, jint*, unsigned char**);
typedef void (JNICALL *InstrumentRetransformClasses0Fn)(JNIEnv*, jobject, jlong, jobjectArray);
typedef void (JNICALL *InstrumentRedefineClasses0Fn)(JNIEnv*, jobject, jlong, jobjectArray);
typedef void (JNICALL *SetHasTransformersFn)(JNIEnv*, jobject, jlong, jboolean);
typedef jvmtiError (JNICALL *JvmtiRedefineClassesFn)(jvmtiEnv*, jint, const jvmtiClassDefinition*);
typedef jvmtiError (JNICALL *JvmtiRetransformClassesFn)(jvmtiEnv*, jint, const jclass*);
// 增强 attack-jvmti：新增被 hook 的 JVMTI 函数类型
typedef jvmtiError (JNICALL *JvmtiSetEventNotificationModeFn)(jvmtiEnv*, jvmtiEventMode, jvmtiEvent, jthread);
typedef jvmtiError (JNICALL *JvmtiIsModifiableClassFn)(jvmtiEnv*, jclass, jboolean*);
typedef jvmtiError (JNICALL *JvmtiGetClassMethodsFn)(jvmtiEnv*, jclass, jint*, jmethodID**);
typedef jvmtiError (JNICALL *JvmtiGetClassFieldsFn)(jvmtiEnv*, jclass, jint*, jfieldID**);
typedef jvmtiError (JNICALL *JvmtiGetBytecodesFn)(jvmtiEnv*, jmethodID, jint*, unsigned char**);
typedef jvmtiError (JNICALL *JvmtiGetLoadedClassesFn)(jvmtiEnv*, jint*, jclass**);
typedef jvmtiError (JNICALL *JvmtiGetClassLoaderClassesFn)(jvmtiEnv*, jobject, jint*, jclass**);
typedef jvmtiError (JNICALL *JvmtiIterateOverHeapFn)(jvmtiEnv*, jvmtiHeapObjectFilter, jvmtiHeapObjectCallback, const void*);
typedef jvmtiError (JNICALL *JvmtiIterateOverInstancesOfClassFn)(jvmtiEnv*, jclass, jvmtiHeapObjectFilter, jvmtiHeapObjectCallback, const void*);

static JvmtiSetEventCallbacksFn  g_orig_jvmti_SetEventCallbacks  = nullptr;
static JvmtiRedefineClassesFn    g_orig_jvmti_RedefineClasses    = nullptr;
static JvmtiRetransformClassesFn g_orig_jvmti_RetransformClasses = nullptr;
// MinHook trampoline（jvm.dll RedefineClasses 真实实现），供 jsni RedefineClass 绕过 hook。
// 实际定义在 install_mh_redefine_hook 附近，这里先声明。
static JvmtiRedefineClassesFn g_trampoline_jvmti_RedefineClasses = nullptr;
static JvmtiRetransformClassesFn g_trampoline_jvmti_RetransformClasses = nullptr;
// 增强 attack-jvmti：新增原始函数指针
static JvmtiSetEventNotificationModeFn       g_orig_jvmti_SetEventNotificationMode       = nullptr;
static JvmtiIsModifiableClassFn              g_orig_jvmti_IsModifiableClass              = nullptr;
static JvmtiGetClassMethodsFn                g_orig_jvmti_GetClassMethods                = nullptr;
static JvmtiGetClassFieldsFn                 g_orig_jvmti_GetClassFields                 = nullptr;
static JvmtiGetBytecodesFn                   g_orig_jvmti_GetBytecodes                   = nullptr;
static JvmtiGetLoadedClassesFn               g_orig_jvmti_GetLoadedClasses               = nullptr;
static JvmtiGetClassLoaderClassesFn          g_orig_jvmti_GetClassLoaderClasses          = nullptr;
static JvmtiIterateOverHeapFn                g_orig_jvmti_IterateOverHeap                = nullptr;
static JvmtiIterateOverInstancesOfClassFn    g_orig_jvmti_IterateOverInstancesOfClass    = nullptr;

// 增强 attack-jvmti：已安装的增强 hook 数量（日志用）
static volatile int g_enhancedHooksInstalled = 0;

static volatile bool g_jvmtiVtableHooked = false;
static volatile LONG g_jvmtiSetEventCallbacksInterceptCount = 0;
static volatile LONG g_blockedRedefineCount = 0;
static volatile LONG g_blockedRetransformCount = 0;
// attack-jvmti 开关：控制 hooked_jvmti_RedefineClasses 是否拦截外部调用
// 默认 false（vtable hook 安装但不拦截），通过 JSNI 命令 SetAttackJvmti 启用
static volatile bool g_attackJvmtiEnabled = false;

// 进程共享的手动热替换绕过标志：jsni RedefineClass 置位，vtable hook / MinHook 放行。
// 双重 DLL 场景下不能用 #pragma data_seg 共享数据段（不同 DLL 文件各自独立），
// 改用命名共享内存（CreateFileMapping），所有模块实例看到同一份标志。
static volatile LONG* g_hotReloadActive = nullptr;
static HANDLE g_hotReloadMap = nullptr;

static bool init_hot_reload_flag() {
    bool created = true;
    g_hotReloadMap = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr,
        PAGE_READWRITE, 0, sizeof(LONG), "Local\\LOS_HotReloadActive");
    if (!g_hotReloadMap) {
        // 有可能已存在，用 OpenFileMapping 打开
        g_hotReloadMap = OpenFileMappingA(FILE_MAP_ALL_ACCESS, FALSE, "Local\\LOS_HotReloadActive");
        if (!g_hotReloadMap) return false;
        created = false;
    } else if (GetLastError() == ERROR_ALREADY_EXISTS) {
        created = false;
    }
    volatile LONG* flag = (volatile LONG*)MapViewOfFile(g_hotReloadMap,
        FILE_MAP_ALL_ACCESS, 0, 0, sizeof(LONG));
    if (!flag) return false;
    // 仅新建时清零；已存在的共享标志不得清（避免另一实例重定义进行中被清零误拦截）
    if (created) *flag = 0;
    g_hotReloadActive = flag;
    return true;
}

static void hotreload_inc() {
    if (!g_hotReloadActive) init_hot_reload_flag();
    if (g_hotReloadActive) InterlockedIncrement(g_hotReloadActive);
}

static void hotreload_dec() {
    if (g_hotReloadActive) InterlockedDecrement(g_hotReloadActive);
}

static bool hotreload_on() {
    if (!g_hotReloadActive) init_hot_reload_flag();
    return g_hotReloadActive && (*g_hotReloadActive != 0);
}

// anti-reflect / anti-unsafe 开关
// 开启后拦截敌方对 Field/Method/Unsafe 的调用，通过 JSNI 命令 SetAntiReflect/SetAntiUnsafe 启用
static volatile bool g_antiReflectEnabled = false;
static volatile bool g_antiUnsafeEnabled = false;
// AntiMethodHandle 开关 — 拦截敌方对 java.lang.invoke.MethodHandle/VarHandle 的操作
// （hook MethodHandleNatives.linkCallSite / linkMethodHandleConstant，复用反射白名单检查）
static volatile bool g_antiMethodHandleEnabled = false;
// 反射/Unsafe/MethodHandle 调用白名单包前缀（这些包的调用放行，不拦截）
static const char* g_reflectWhitelist[] = {
    "com.lx.loveofszh.",        // LOS 自身全部包（service/mixin/init/entity/item/util/renderer 等）
    "plz.lizi.supersteve.",     // AntiMH 放行 supersteve，避免其自身 MethodHandle 解析被拦
    "net.minecraftforge.",
    "cpw.mods.modlauncher.",
    "cpw.mods.gross.",
    "org.spongepowered.asm.",
    "org.spongepowered.mixin.",
    "java.lang.reflect.",   // 反射框架自身
    "java.",                // JDK 内部
    "sun.",
    "jdk.",
    "com.mojang.",
    "net.minecraft.",
    "org.lwjgl.",
    "com.google.gson.",
    "com.google.common.",
    "org.slf4j.",
    "org.apache.logging.log4j.",
    "kotlin."
};
static const int g_reflectWhitelistCount = sizeof(g_reflectWhitelist) / sizeof(g_reflectWhitelist[0]);

static volatile LONG g_losRestoreCount = 0;
static volatile LONG g_losHookCalls = 0;

// ==================== Native Attack Mode ====================
// 由 Java 端通过 SetNativeAttackMode 命令设置
// 开启后 Util.Attack 末尾会调用 NativeForceKill 走 Native 绝杀路径
static volatile bool g_nativeAttackMode = false;

// ==================== GDI Render Guard ====================
// 禁止其他模组使用 GDI 渲染（BitBlt/TextOut/StretchBlt 等）
static volatile bool g_gdiGuardEnabled = false;

// DeathItem2 GDI 死亡界面激活标志 — 由 JSNI SetDeathItem2Active 设置
// hooked_wglSwapBuffers 在 swap 之后检查此标志，决定是否用 GDI 绘制死亡界面
static volatile bool g_deathItem2Active = false;

// DeathItem2 分层窗口覆盖层全局状态（提前声明，供 jsni_handle_SetDeathItem2Active 使用）
static HWND g_deathHwnd = nullptr;          // 分层窗口句柄
static HDC  g_deathMemDC = nullptr;         // 持久离屏 DC
static HBITMAP g_deathDib = nullptr;        // 32-bit ARGB DIB
static void* g_deathBits = nullptr;         // DIB 像素数据
static int  g_deathW = 0, g_deathH = 0;     // DIB 尺寸
static RECT g_deathLastRect = {0,0,0,0};    // 上次 MC 窗口 rect（检测变化）
static void* g_pfnNtUserUpdateLayeredWindow = nullptr; // syscall stub
static HANDLE g_deathPusherThread = nullptr;
static volatile bool g_deathPusherRunning = false;

struct GdiHookEntry {
    const char* funcName;
    void* origAddr;
    BYTE origBytes[16];
    int patchLen;
};

static const int GDI_HOOK_COUNT = 10;
static GdiHookEntry g_gdiHooks[GDI_HOOK_COUNT];
static const BYTE GDI_PATCH_BYTES[] = { 0x31, 0xC0, 0xC3 }; // xor eax, eax; ret (返回 0)

// ==================== JSNI (Java-Native Spin-Notch Interface) ====================

// Forward declaration used by JSNI swapBuffers hook
static int x64_insn_len(BYTE* code);

// Cached JNI references to com.lx.loveofszh.service.JSNI static fields
static jclass  g_jsniClass  = nullptr;
static jfieldID g_jsni_cmd   = nullptr;
static jfieldID g_jsni_args  = nullptr;
static jfieldID g_jsni_result = nullptr;
static jfieldID g_jsni_nativePolled = nullptr;
static jfieldID g_jsni_synchronousDispatchRequested = nullptr;
static jfieldID g_jsni_normalRenderFlag = nullptr; // JSNI.normalRenderFlag 字段 ID
static jfieldID g_jsni_lxEntityState = nullptr;    // JSNI.lxEntityState (float[]) 端外渲染实体状态
static jfieldID g_jsni_lxRenderRequested = nullptr;// JSNI.lxRenderRequested (boolean) 端外渲染请求
static jfieldID g_jsni_lxModelData = nullptr;      // JSNI.lxModelData (byte[]) 共享完整模型数据
static jfieldID g_jsni_lxModelDone = nullptr;      // JSNI.lxModelDone (boolean) 共享模型数据就绪
static jfieldID g_jsni_lxRenderEnabled = nullptr; // JSNI.lxRenderEnabled (boolean) 端外渲染总开关
static jfieldID g_jsni_lxOverlayEnabled = nullptr; // JSNI.lxOverlayEnabled (boolean)，缺失时回退 lxRenderEnabled
static volatile bool g_jsni_ready = false;
// 正常渲染管线标志 — poller 读取 JSNI.normalRenderFlag 同步到此（前向声明，实际使用在 GL hook 中）
static volatile bool g_inNormalRender = false;

// 跨实例共享的重入保护标志 — 通过 named file mapping 实现共享内存
// 防止 RetransformClasses/ReapplyMixinPro 触发的 classFileLoadHook 递归 poll_jsni
static volatile LONG* g_jsniProcessingFlag = nullptr;
static HANDLE g_jsniFlagMap = nullptr;

// ---- ClassLoadHook callback (registered via JSNI "ClassLoadHook" command) ----
static jclass     g_clh_class  = nullptr;
static jmethodID  g_clh_method = nullptr;
static volatile bool g_clh_active = false;

// ---- BindSwapBuffers callback (registered via JSNI "BindSwapBuffers" command) ----
static jclass     g_bsb_class  = nullptr;
static jmethodID  g_bsb_method = nullptr;
static volatile bool g_bsb_active = false;

// ---- EOP jvmtiEnv (captured for ReapplyMixinPro) ----
static jvmtiEnv*  g_eop_jvmti_env = nullptr;
// EOP 是否存在 — 由 Java 端通过 JSNI SetEOPPresent 设置
// 比 g_eop_jvmti_env 更可靠（后者依赖 GetEnv hook 捕获，可能误判）
static bool g_eop_present = false;

// ---- attack-jvmti：GetEnv 直接拒绝敌方（含 EOP）获取 JVMTI env 的拦截计数 ----
static volatile LONG g_getEnvDenyCount = 0;

// ---- wglSwapBuffers hook ----
typedef BOOL (WINAPI *WglSwapBuffersFn)(HDC);
static WglSwapBuffersFn g_orig_wglSwapBuffers = nullptr;
static volatile bool g_swapBuffersHooked = false;
// 保存原始函数前几字节（用于 unhook-call-rehook）
static BYTE g_swap_orig_bytes[20];
static int g_swap_orig_patchLen = 0;
static BYTE* g_swap_orig_addr = nullptr;

// ---- 双实例 swap hook 协调（命名共享内存）----
// agentpath DLL 和 System.load DLL 各为一个实例，只有抢到 BindSwapBuffers 的实例安装 hook。
// 通过共享内存让另一个实例能接管 hook：保存原始字节 + Java 回调指针。
static const char* SWAP_SHM_NAME = "LOS_SwapHook_v2";
struct SwapHookShared {
    unsigned char origBytes[20];
    int origPatchLen;
    uintptr_t callbackClass;  // jclass 全局引用（同 JVM 内跨实例有效）
    uintptr_t callbackMethod; // jmethodID（同 JVM 内跨实例有效）
    int callbackValid;
};
static HANDLE g_swapShm = nullptr;
static SwapHookShared* g_swapShared = nullptr;
static void lxEnsureSwapHook(); // 前向声明

// ---- JSNI forward declarations ----
static bool init_jsni(JNIEnv* env);
static void poll_jsni(JNIEnv* env);
static void JNICALL jsni_process_on_current_thread(JNIEnv* env, jclass);
static void install_instrument_hook();
static InstrumentRetransformClasses0Fn g_orig_InstrumentRetransformClasses0 = nullptr;
static InstrumentRedefineClasses0Fn g_orig_InstrumentRedefineClasses0 = nullptr;
static volatile bool g_instrumentHookInstalled = false;
static bool call_jsni_classload_hook(JNIEnv* env, jclass classBeingRedefined,
    jobject loader, const char* name, jobject protectionDomain,
    jint classDataLen, const unsigned char* classData,
    jint* outLen, unsigned char** outData);
static BOOL WINAPI hooked_wglSwapBuffers(HDC hdc);

// ---- Klass 指针保护 ----
// KlassPtr 轮询守护（ProtectKlassPtr/check_protected_klass）已整体移除；
// 以下两个变量仅供 KlassWatch 硬件断点（防 hook-watch）路径共享，保持 dormant。
static jobject g_protectedPlayerRef = nullptr;
static volatile bool g_compressedKlass = true;

// ---- KlassPtr 硬件断点守护（保留实现但不由 klassPtr-guard 启用）----
// 原理：活对象 klass（oop+8，压缩 4 字节）永无合法原地变更 → 任何写入即敌方所为。
// DR0=klass地址、DR7=写监视(L0 | RW0=01 | LEN0=11) → 写入指令执行前触发 #DB，
// VEH 先于 JVM 拿到控制权：TF 单步放行该指令 → 单步异常里立刻写回期望 klass 并重臂。
// DR 寄存器每线程独立：watchdog 周期性对所有线程重设（覆盖新建线程 + 敌方 native 清除）。
// 与轮询守护双层叠加：本层即时（零窗口泄漏给游戏逻辑），轮询层兜底（DR 被清/线程未覆盖时）。
static volatile uintptr_t g_klassWatchAddr = 0;   // 当前监视地址（GC 移动后由 watchdog 刷新）
static volatile bool g_klassWatchEnabled = false;
static volatile LONG g_klassWatchBlockCount = 0;  // 硬件断点拦截（写入后恢复）次数
static volatile DWORD64 g_klassWatchLastRip = 0;  // 最近一次被拦截写入的 RIP（VEH 记录，poller 打印）
// #DB 分支诊断计数器 — 定位 trap 被哪个分支吃掉（watchdog 周期打印）
static volatile LONG g_dbTotal = 0;     // VEH 收到的 SINGLE_STEP 总数
static volatile LONG g_dbB0Match = 0;   // B0 命中且地址匹配（进入 TF 单步流程）
static volatile LONG g_dbB0Step = 0;    // B0 命中但地址不匹配/过期（TF 放行，不恢复）
static volatile LONG g_dbBS = 0;        // TF 单步完成（BS）
static volatile LONG g_dbNoBits = 0;    // Dr6 无调试位的罕见单步
static volatile LONG g_dbB2 = 0;        // B2 命中（hook 字节被写，进入 TF 单步流程）
static void* g_klassVehHandle = nullptr;
// 单实例所有权（双重 DLL 场景）：命名共享内存选主，仅 owner 实例安装 VEH/sweep。
// 防止两套 VEH 过滤器状态分歧（t_klassStepping/Dr7 各一份）导致 #DB 泄漏给 JVM → fatal。
static HANDLE g_klassWatchOwnerMap = nullptr;
static volatile LONG* g_klassWatchOwnerFlag = nullptr;   // 0=无主 1=已有实例持有
static bool g_klassWatchOwner = false;
// TLS：本线程正处于"TF 单步放行敌方写入指令"的中间态（BS 异常仅在该状态下处理）
static __declspec(thread) LONG t_klassStepping = 0;

// ---- jvm.dll RedefineClasses MinHook 字节硬件断点守护（DR2 写监视）----
// EOP 通过写内存还原 MinHook 跳转字节来"拆 hook"，watchdog 轮询（1s）太慢，
// EOP 在窗口内调用 redefine 完成对 LOS 类的篡改。这里用 DR2 监视 hook 首 4 字节写入，
// 写入即触发 #DB，VEH 微秒级恢复跳转字节，让 EOP 永远拆不掉这个 hook。
// 与 KlassWatch（DR0/DR1 监视 klass 字段）共享同一个 VEH，但启用时机更早（JNI_OnLoad）。
static volatile DWORD64 g_hookWatchAddr = 0;
static volatile bool g_hookWatchEnabled = false;
static BYTE g_hookWatchBytes[16] = {0};
static volatile LONG g_hookWatchRestoreCount = 0;
static __declspec(thread) LONG t_hookStepping = 0;
static void klass_watch_install_veh();
static void klass_watch_apply_all_threads();
static void klass_watch_poll_refresh();
static bool klass_watch_try_become_owner();
static void klass_watch_hook_thread_creation();
static UINT64 read_klass_value(void* oop);
static void write_klass_value(void* address, UINT64 value);

static void jsni_handle_ClassLoadHook(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_BindSwapBuffers(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_DefineClass(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_Return(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_ReturnLibAll(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RetransformClass(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RetransformClassLOS(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RetransformClassesBatch(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RetransformClassesLOSBatch(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RedefineClass(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RedefineClassesBatch(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_GetClassInstances(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_DisableWindow(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetDisableWindow(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_ReapplyMixinPro(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetEOPPresent(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetAttackJvmti(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetAntiReflect(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetAntiUnsafe(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetAntiMethodHandle(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetAntiExec(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetNativeAttackMode(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_NativeForceKill(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_HeapScanKillEntities(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetGdiGuard(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetRenderGuard(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetNormalRender(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_NativeGlClear(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_BeginLosRender(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_EndLosRender(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_NativeGlFlush(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_DrawDeathScreenGDI(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetDeathItem2Active(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_ProbeJvmUnlock(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_UnlockJvmti(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RestoreJvmti(JNIEnv* env, jobjectArray args, jint argCount);
static void los_jvm_reapply_unlock();
static bool los_jvm_unlocked = false;

// ==================== LxEntity Native GL 直接渲染 ====================
// OpenGL 基本类型（不依赖 GL/gl.h，自行定义避免头文件冲突）
typedef unsigned int  LxGLuint;
typedef int           LxGLint;
typedef int           LxGLsizei;
typedef unsigned char LxGLboolean;
typedef char          LxGLchar;
typedef float         LxGLfloat;
typedef ptrdiff_t     LxGLsizeiptr;
typedef ptrdiff_t     LxGLintptr;

// 部件数据（已上传 GPU 的 VBO/IBO 句柄）
struct LxModelPart {
    std::string name;
    float matrix[16];   // 部件默认变换矩阵（列优先）
    LxGLuint vao;       // 每部件独立 VAO — 上传时绑定好所有属性，绘制时只需 bind+draw
    LxGLuint vbo;
    LxGLuint ibo;
    int indexCount;
};

// 部件暂存数据（poller 线程写入，render 线程首次渲染时上传 GPU）
struct LxModelPartStaging {
    std::string name;
    float matrix[16];
    std::vector<float> vertices;   // 每顶点 8 float: x,y,z,u,v,nx,ny,nz
    std::vector<int> indices;
};

static std::vector<LxModelPart> g_lxModelParts;        // 已上传 GPU 的部件
static std::vector<LxModelPartStaging> g_lxPartStaging; // 暂存部件（等待上传）
static std::vector<unsigned char> g_lxTextureStaging;  // PNG 原始数据
static volatile bool g_lxModelDataReady = false;       // UploadLxModelDone 已收到
static LxGLuint g_lxTexture = 0;
static LxGLuint g_lxShaderProgram = 0;
static LxGLuint g_lxVao = 0;
static volatile bool g_lxModelReady = false;           // 模型已上传 GPU
static volatile bool g_lxRenderRequested = false;      // 本帧需要渲染（快速通道，已弃用，保留兼容）
static volatile bool g_lxRenderEnabled = false;       // 兼容旧字段/旧命令
static volatile bool g_lxOverlayEnabled = false;      // 当前 Overlay 状态
static volatile bool g_lxOverlayLatched = false;       // Spawn Egg 触发后的 Native 永久锁存位
static SRWLOCK g_lxStateLock = SRWLOCK_INIT;          // poller 写入、overlay 线程读取
static HANDLE g_lxOverlayWakeEvent = nullptr;
static HANDLE g_lxOverlayThread = nullptr;
static volatile bool g_lxOverlayRunning = false;
static HWND g_lxOverlay = nullptr;
static HDC g_lxOverlayDC = nullptr;
static HBITMAP g_lxOverlayDib = nullptr;
static void* g_lxOverlayBits = nullptr;
static int g_lxOverlayW = 0, g_lxOverlayH = 0;
static RECT g_lxOverlayLastMonitor = {0, 0, 0, 0};
static std::vector<float> g_lxOverlayDepth; // overlay 线程复用，避免高分辨率下每帧分配
// 共享模型数据（跨 DLL 双实例）— JSNI.lxModelData/lxModelDone 由 Java 端一次性写入，
// 每个 DLL 实例的 poller 各自完整读取一份，避免双实例抢命令导致模型数据被拆分。
static std::vector<unsigned char> g_lxSharedModelData; // 完整模型数据（大端序）
static volatile bool g_lxSharedModelDone = false;      // 共享数据已就绪
static volatile bool g_lxSharedParsed = false;         // 本实例已解析共享数据到 staging
static void lxParseSharedModelData(); // 前向声明（实现在 GL 工具区）
// 实体状态
static float g_lxProjection[16];
static float g_lxView[16];
static float g_lxEntityX, g_lxEntityY, g_lxEntityZ;
static float g_lxEntityYaw, g_lxBodyRot, g_lxHeadRot;
static float g_lxWalkSpeed, g_lxWalkPos, g_lxAttackAnim;

// JSNI handler 前向声明
static void jsni_handle_UploadLxModelPart(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_UploadLxTexture(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_UploadLxModelDone(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_UploadLxEntityState(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RenderLxEntityNative(JNIEnv* env, jobjectArray args, jint argCount);
// CPU Overlay 绘制（独立线程；不访问 OpenGL 上下文）
static DWORD WINAPI lxOverlayThreadProc(LPVOID);
static void lxOverlayStart();
static void lxOverlayStop();
static void lxOverlayWake();
static void lxOverlayClearAndHide();

// 旧 GL 路径保留以兼容已有 DeathItem2/模型数据接口，但不再由 swap hook 调用。
static void drawLxEntityNative();

// 在指定 HDC 上用 GDI 绘制 LoveOFSzh 死亡界面（swap 之后调用，hdc 来自 wglSwapBuffers 参数）
static void drawDeathScreenGdiOnHdc(HDC hdc);
// DeathItem2 syscall+分层窗口覆盖层 — 激活时创建窗口+首次推送+启动 pusher 线程
static void deathOverlayActivate();
// 每帧检查窗口 rect 变化重推（由 hooked_wglSwapBuffers swap 后调用）
static void deathOverlayFrameUpdate();
// 检查 wglSwapBuffers hook 字节是否被覆盖，被覆盖立即重装
static bool deathVerifySwapBuffersHook();
// 检测 g_deathHwnd 被销毁/隐藏/未置顶时立即修复
static bool deathOverlaySelfHeal();
// 独立 pusher 线程启停
static void deathStartPusherThread();
static void deathStopPusherThread();
static bool deathResolveUpdateLayeredWindowSyscall();

// ==================== JSNI: 初始化 & 轮询 ====================

/**
 * 懒加载初始化 JSNI。
 * 优先通过 GetLoadedClasses 遍历（不受 ClassLoader 限制），
 * 当 g_jvmti 不可用时回退到 JNI FindClass（DLL 重复加载场景）。
 */
static bool init_jsni(JNIEnv* env) {
    if (g_jsni_ready) return true;

    jclass found = nullptr;

    // 路径 1: 通过 GetLoadedClasses 搜索（不受 ClassLoader 限制）
    if (g_jvmti) {
        jint classCount = 0;
        jclass* classes = nullptr;
        if ((g_orig_jvmti_GetLoadedClasses ? g_orig_jvmti_GetLoadedClasses(g_jvmti, &classCount, &classes) : g_jvmti->GetLoadedClasses(&classCount, &classes)) == JVMTI_ERROR_NONE) {
            for (jint i = 0; i < classCount; i++) {
                char* sig = nullptr;
                if (g_jvmti->GetClassSignature(classes[i], &sig, nullptr) == JVMTI_ERROR_NONE) {
                    if (sig && std::strcmp(sig, "Lcom/lx/loveofszh/service/JSNI;") == 0) {
                        found = classes[i];
                        g_jvmti->Deallocate((unsigned char*)sig);
                        break;
                    }
                    if (sig) g_jvmti->Deallocate((unsigned char*)sig);
                }
            }
            g_jvmti->Deallocate((unsigned char*)classes);
        }
    }

    // 路径 2: JNI FindClass 回退（DLL 重复加载时 g_jvmti 可能为 null）
    if (!found) {
        jclass cls = env->FindClass("com/lx/loveofszh/service/JSNI");
        if (cls && !env->ExceptionCheck()) {
            found = cls;
        } else {
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }

    if (!found) return false;

    g_jsniClass = (jclass)env->NewGlobalRef(found);
    if (!g_jsniClass) return false;

    g_jsni_cmd    = env->GetStaticFieldID(g_jsniClass, "cmd",    "Ljava/lang/String;");
    g_jsni_args   = env->GetStaticFieldID(g_jsniClass, "args",   "[Ljava/lang/Object;");
    g_jsni_result = env->GetStaticFieldID(g_jsniClass, "result", "Ljava/lang/Object;");
    g_jsni_nativePolled = env->GetStaticFieldID(g_jsniClass, "nativePolled", "Z");
    g_jsni_synchronousDispatchRequested = env->GetStaticFieldID(g_jsniClass, "synchronousDispatchRequested", "Z");

    if (!g_jsni_cmd || !g_jsni_args || !g_jsni_result) {
        return false;
    }
    if (g_jsni_nativePolled) {
        env->SetStaticBooleanField(g_jsniClass, g_jsni_nativePolled, JNI_TRUE);
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }

    JNINativeMethod processMethod = {
        (char*)"processOnCurrentThread", (char*)"()V", (void*)jsni_process_on_current_thread
    };
    if (env->RegisterNatives(g_jsniClass, &processMethod, 1) != JNI_OK && env->ExceptionCheck()) {
        env->ExceptionClear();
    }

    // 获取 normalRenderFlag 字段 ID — poller 每次轮询读取此字段设置 g_inNormalRender
    // 替代 JSNI.request("SetNormalRender") 自旋等待和 RegisterNatives（后者导致 GC 崩溃）
    g_jsni_normalRenderFlag = env->GetStaticFieldID(g_jsniClass, "normalRenderFlag", "Z");
    if (!g_jsni_normalRenderFlag) {
        fprintf(stderr, "[LOS] init_jsni: GetStaticFieldID normalRenderFlag failed\n");
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    // LxEntity 端外渲染快速通道字段 ID — Java 端直接写字段（无自旋等待），poller 读取
    g_jsni_lxEntityState = env->GetStaticFieldID(g_jsniClass, "lxEntityState", "[F");
    if (!g_jsni_lxEntityState) {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    g_jsni_lxRenderRequested = env->GetStaticFieldID(g_jsniClass, "lxRenderRequested", "Z");
    if (!g_jsni_lxRenderRequested) {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    g_jsni_lxModelData = env->GetStaticFieldID(g_jsniClass, "lxModelData", "[B");
    if (!g_jsni_lxModelData) {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    g_jsni_lxModelDone = env->GetStaticFieldID(g_jsniClass, "lxModelDone", "Z");
    if (!g_jsni_lxModelDone) {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    g_jsni_lxRenderEnabled = env->GetStaticFieldID(g_jsniClass, "lxRenderEnabled", "Z");
    if (!g_jsni_lxRenderEnabled) {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    g_jsni_lxOverlayEnabled = env->GetStaticFieldID(g_jsniClass, "lxOverlayEnabled", "Z");
    if (!g_jsni_lxOverlayEnabled) {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    g_jsni_ready = true;
    // 打印 JSNI 类的 ClassLoader，帮助诊断 DLL 双重加载时 poller 轮询的 JSNI 类
    {
        jclass clCls = env->FindClass("java/lang/Class");
        if (clCls && !env->ExceptionCheck()) {
            jmethodID getCL = env->GetMethodID(clCls, "getClassLoader", "()Ljava/lang/ClassLoader;");
            if (getCL) {
                jobject cl = env->CallObjectMethod(g_jsniClass, getCL);
                if (cl) {
                    jclass clObjCls = env->GetObjectClass(cl);
                    jmethodID toString = env->GetMethodID(clObjCls, "toString", "()Ljava/lang/String;");
                    if (toString) {
                        jstring clStr = (jstring)env->CallObjectMethod(cl, toString);
                        if (clStr) {
                            const char* chars = env->GetStringUTFChars(clStr, nullptr);
                            if (chars) {
                                LOS_VERBOSE("[LOS] init_jsni: JSNI class ClassLoader=%s\n", chars);
                                env->ReleaseStringUTFChars(clStr, chars);
                            }
                            env->DeleteLocalRef(clStr);
                        }
                    }
                    env->DeleteLocalRef(clObjCls);
                    env->DeleteLocalRef(cl);
                }
            }
            env->DeleteLocalRef(clCls);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    LOS_VERBOSE("[LOS] init_jsni: JSNI bridge ready\n");
    return true;
}

/**
 * 轮询 JSNI.cmd / JSNI.args，分发命令，设置 result，清空 cmd/args。
 * 由 ClassFileLoadHook 每次回调时调用。
 */

// 重入保护：防止 ClassFileLoadHook 回调中再次调用 poll_jsni 导致无限循环
// （RetransformClassLOS 会触发 ClassFileLoadHook，而 ClassFileLoadHook 又调用 poll_jsni）
static thread_local bool g_poll_jsni_in_progress = false;

// 标记当前线程是否为 JSNI poller 线程
// needsGuard 命令（ReapplyMixinPro/RetransformClass/RetransformClassLOS）只允许 poller 线程处理，
// 避免主线程在自旋等待期间触发类加载时，classFileLoadHook 调用 poll_jsni 与 poller 线程竞争
// g_jsniProcessingFlag（force-reset 路径会清除 poller 线程持有的 flag，导致两个线程同时 retransform）
static thread_local bool g_is_poller_thread = false;
static thread_local bool g_is_sync_dispatch = false;

// call_jsni_classload_hook 重入保护
// 防止 Java 回调触发新的类加载，新的类加载又触发 classFileLoadHook → call_jsni_classload_hook 递归
static thread_local bool g_clh_in_progress = false;

static void poll_jsni(JNIEnv* env) {
    if (!init_jsni(env)) {
        // init_jsni 失败 — JSNI 类还没被加载。
        // 此时无法读取/清空 cmd，Java 端会自旋等待。
        // 一旦 JSNI 类被加载（Java 端继续执行后），下次 poll_jsni 会成功。
        static int initFailLogCount = 0;
        initFailLogCount++;
        if (initFailLogCount % 400 == 1) {  // 每 ~2s 打一次（5ms * 400）
            if (g_cfgVerboseLog) fprintf(stderr, "[LOS] poll_jsni: init_jsni failed (count=%d), g_jvmti=%p, JSNI class not loaded yet?\n",
                    initFailLogCount, (void*)g_jvmti);
        }
        return;
    }

    // 重入保护：如果当前线程正在处理 JSNI 命令，直接返回，避免 ClassFileLoadHook 递归
    if (g_poll_jsni_in_progress) return;
    if (g_is_poller_thread && !g_is_sync_dispatch && g_jsni_synchronousDispatchRequested
            && env->GetStaticBooleanField(g_jsniClass, g_jsni_synchronousDispatchRequested) == JNI_TRUE) {
        return;
    }

    // 读取 JSNI.normalRenderFlag 并同步到 g_inNormalRender（每 5ms 一次）
    // 替代 JSNI.request("SetNormalRender") 自旋等待 — Java 端直接写字段，poller 读取
    if (g_jsni_normalRenderFlag) {
        g_inNormalRender = env->GetStaticBooleanField(g_jsniClass, g_jsni_normalRenderFlag) == JNI_TRUE;
    }

    // Spawn Egg 才是唯一启用入口：Native 第一次观察到 true 后永久锁存。
    // 锁存后忽略 Java 侧的 false/disable 请求，直到进程退出或 DLL 卸载。
    {
        bool requested = false;
        if (g_jsni_lxOverlayEnabled) {
            requested = env->GetStaticBooleanField(g_jsniClass, g_jsni_lxOverlayEnabled) == JNI_TRUE;
        } else if (g_jsni_lxRenderEnabled) {
            requested = env->GetStaticBooleanField(g_jsniClass, g_jsni_lxRenderEnabled) == JNI_TRUE;
        }
        if (requested) g_lxOverlayLatched = true;
        bool overlayEnabled = g_lxOverlayLatched;
        AcquireSRWLockExclusive(&g_lxStateLock);
        g_lxOverlayEnabled = overlayEnabled;
        g_lxRenderEnabled = overlayEnabled;
        ReleaseSRWLockExclusive(&g_lxStateLock);
        if (overlayEnabled) lxOverlayStart();
        else lxOverlayClearAndHide();
        lxOverlayWake();
    }

    // LxEntity 端外渲染快速通道 — Java 端每帧写 lxEntityState/lxRenderRequested（无自旋等待），poller 读取。
    // 替代原 JSNI.request("UploadLxEntityState"/"RenderLxEntityNative") 每帧 2 次自旋等待导致的卡顿。
    // 注意：lxRenderRequested 不在这里清除 — 由 hooked_wglSwapBuffers 每帧绘制后清除，
    // 否则双 DLL 实例会抢着清掉请求，导致装了 hook 的实例收不到请求。
    if (g_jsni_lxEntityState && g_jsni_lxRenderRequested) {
        // 渲染请求标志
        if (env->GetStaticBooleanField(g_jsniClass, g_jsni_lxRenderRequested) == JNI_TRUE) {
            static int s_renderReqSeen = 0;
            if (s_renderReqSeen < 2) {
                s_renderReqSeen++;
                fprintf(stderr, "[LOS] LxEntity poller: lxRenderRequested=true seen (count=%d)\n", s_renderReqSeen);
            }
            AcquireSRWLockExclusive(&g_lxStateLock);
            g_lxRenderRequested = true;
            ReleaseSRWLockExclusive(&g_lxStateLock);
            lxOverlayWake();
        }
        // 实体状态 float[41]
        jfloatArray stateArr = (jfloatArray)env->GetStaticObjectField(g_jsniClass, g_jsni_lxEntityState);
        if (stateArr) {
            jsize len = env->GetArrayLength(stateArr);
            if (len >= 41) {
                jfloat* f = env->GetFloatArrayElements(stateArr, nullptr);
                if (f) {
                    int off = 0;
                    AcquireSRWLockExclusive(&g_lxStateLock);
                    for (int i = 0; i < 16; i++) g_lxProjection[i] = f[off++];
                    for (int i = 0; i < 16; i++) g_lxView[i] = f[off++];
                    g_lxEntityX = f[off++]; g_lxEntityY = f[off++]; g_lxEntityZ = f[off++];
                    g_lxEntityYaw = f[off++]; g_lxBodyRot = f[off++]; g_lxHeadRot = f[off++];
                    g_lxWalkSpeed = f[off++]; g_lxWalkPos = f[off++]; g_lxAttackAnim = f[off++];
                    ReleaseSRWLockExclusive(&g_lxStateLock);
                    env->ReleaseFloatArrayElements(stateArr, f, JNI_ABORT);
                }
            }
            env->DeleteLocalRef(stateArr);
        }
    }

    // 共享模型数据 — Java 端一次性写入 lxModelData/lxModelDone，每个 DLL 实例各自完整读取，
    // 解决双实例抢 JSNI 命令导致模型部件被拆分、Done 只到一个实例的问题。
    if (g_jsni_lxModelDone && g_jsni_lxModelData && !g_lxSharedParsed) {
        if (env->GetStaticBooleanField(g_jsniClass, g_jsni_lxModelDone) == JNI_TRUE) {
            jbyteArray dataArr = (jbyteArray)env->GetStaticObjectField(g_jsniClass, g_jsni_lxModelData);
            if (dataArr) {
                jsize len = env->GetArrayLength(dataArr);
                if (len > 0) {
                    g_lxSharedModelData.resize((size_t)len);
                    env->GetByteArrayRegion(dataArr, 0, len, (jbyte*)g_lxSharedModelData.data());
                    if (env->ExceptionCheck()) env->ExceptionClear();
                    g_lxSharedModelDone = true;
                    lxParseSharedModelData();
                }
                env->DeleteLocalRef(dataArr);
            }
        }
    }

    // 注意：不能用 MonitorEnter(g_jsniClass) — Java 端 synchronized 持有该 monitor 会导致死锁

    jstring jcmd = (jstring)env->GetStaticObjectField(g_jsniClass, g_jsni_cmd);
    if (jcmd == nullptr) return;

    const char* cmd = env->GetStringUTFChars(jcmd, nullptr);
    if (!cmd) {
        // 无法读取 cmd 字符串，直接清空
        env->SetStaticObjectField(g_jsniClass, g_jsni_cmd, nullptr);
        env->SetStaticObjectField(g_jsniClass, g_jsni_args, nullptr);
        return;
    }

    // 诊断日志：poller 看到cmd 时打印（每个命令只打印一次，避免刷屏）
    {
        static int pollerSeenLogCount = 0;
        if (g_cfgVerboseLog && pollerSeenLogCount < 20) {
            pollerSeenLogCount++;
            fprintf(stderr, "[LOS] poll_jsni: seen cmd='%s' (poller=%d, jvmti=%p)\n",
                    cmd, (int)g_is_poller_thread, (void*)g_jvmti);
        }
    }

    jobjectArray jargs = (jobjectArray)env->GetStaticObjectField(g_jsniClass, g_jsni_args);
    jint argCount = jargs ? env->GetArrayLength(jargs) : 0;

    // 需要 JVMTI 的命令（retransform/redefine/枚举类）在 g_jvmti 不可用时直接返回错误，
    // 避免 Java 端永久自旋。不需要 JVMTI 的命令（ClassLoadHook/BindSwapBuffers 等）正常处理。
    bool needsJvmti = (std::strcmp(cmd, "RetransformClass") == 0 ||
                       std::strcmp(cmd, "RetransformClassLOS") == 0 ||
                       std::strcmp(cmd, "RetransformClassesBatch") == 0 ||
                       std::strcmp(cmd, "RetransformClassesLOSBatch") == 0 ||
                       std::strcmp(cmd, "RedefineClass") == 0 ||
                       std::strcmp(cmd, "RedefineClassesBatch") == 0 ||
                       std::strcmp(cmd, "GetClassInstances") == 0 ||
                       std::strcmp(cmd, "ReapplyMixinPro") == 0 ||
                       std::strcmp(cmd, "DefineClass") == 0);
    if (needsJvmti && !g_jvmti) {
        // 返回错误码 -1，清空 cmd/args
        jclass intCls = env->FindClass("java/lang/Integer");
        if (intCls && !env->ExceptionCheck()) {
            jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
            if (ctor) {
                jobject result = env->NewObject(intCls, ctor, (jint)-1);
                env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
                env->DeleteLocalRef(result);
            }
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->SetStaticObjectField(g_jsniClass, g_jsni_cmd, nullptr);
        env->SetStaticObjectField(g_jsniClass, g_jsni_args, nullptr);
        env->ReleaseStringUTFChars(jcmd, cmd);
        static int jvmtiNullLogCount = 0;
        if (jvmtiNullLogCount < 10) {
            jvmtiNullLogCount++;
            fprintf(stderr, "[LOS] poll_jsni: g_jvmti=null, returned -1 for cmd='%s'\n", cmd);
        }
        return;
    }

    // 重入保护：所有会进入 JVM 类定义/重定义路径的命令都必须共用进程级标志。
    // RedefineClass 也必须纳入：同步 Java 调用线程与 native poller 共享同一 cmd/args，
    // 若不加锁，两个线程会同时消费同一个命令并并发进入 JVM RedefineClasses。
    bool needsGuard = (std::strcmp(cmd, "ReapplyMixinPro") == 0 ||
                       std::strcmp(cmd, "RetransformClass") == 0 ||
                       std::strcmp(cmd, "RetransformClassLOS") == 0 ||
                       std::strcmp(cmd, "RetransformClassesBatch") == 0 ||
                       std::strcmp(cmd, "RetransformClassesLOSBatch") == 0 ||
                       std::strcmp(cmd, "RedefineClass") == 0 ||
                       std::strcmp(cmd, "RedefineClassesBatch") == 0);

    // needsGuard 命令只允许 poller 线程处理。
    // 主线程在 JSNI.request 自旋等待期间，可能因 System.out.println 等触发类加载，
    // 类加载触发 classFileLoadHook → poll_jsni 看到 cmd="ReapplyMixinPro"。
    // 若主线程也进入 jsni_handle_ReapplyMixinPro，会与 poller 线程同时调用 RetransformClasses，
    // 造成 JVMTI 竞争或死锁（force-reset 路径会清除 poller 持有的 flag）。
    // 让主线程跳过（不清空 cmd/args），由 poller 线程统一处理。
    if (needsGuard && !g_is_poller_thread) {
        env->ReleaseStringUTFChars(jcmd, cmd);
        return;
    }

    bool guardAcquired = false;
    if (needsGuard && g_jsniProcessingFlag) {
        if (InterlockedCompareExchange(const_cast<LONG*>(g_jsniProcessingFlag), 1, 0) != 0) {
            env->ReleaseStringUTFChars(jcmd, cmd);
            return;
        }
        guardAcquired = true;
    }

    // 设置 thread_local 重入标志，防止 ClassFileLoadHook 递归调用 poll_jsni
    g_poll_jsni_in_progress = true;

    // ---- 命令分发（用 try-catch 确保 cleanup 总是执行）----
    try {
        if (std::strcmp(cmd, "") == 0) {
            // Ping / loaded() 测试 — 仅确认响应
        }
        else if (std::strcmp(cmd, "ClassLoadHook") == 0) {
            jsni_handle_ClassLoadHook(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "BindSwapBuffers") == 0) {
            jsni_handle_BindSwapBuffers(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "DefineClass") == 0) {
            jsni_handle_DefineClass(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "Return") == 0) {
            jsni_handle_Return(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "ReturnLibAll") == 0) {
            jsni_handle_ReturnLibAll(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RetransformClass") == 0) {
            jsni_handle_RetransformClass(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RetransformClassLOS") == 0) {
            jsni_handle_RetransformClassLOS(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RetransformClassesBatch") == 0) {
            jsni_handle_RetransformClassesBatch(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RetransformClassesLOSBatch") == 0) {
            jsni_handle_RetransformClassesLOSBatch(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RedefineClass") == 0) {
            jsni_handle_RedefineClass(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RedefineClassesBatch") == 0) {
            jsni_handle_RedefineClassesBatch(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "GetClassInstances") == 0) {
            jsni_handle_GetClassInstances(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "DisableWindow") == 0) {
            jsni_handle_DisableWindow(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetDisableWindow") == 0) {
            jsni_handle_SetDisableWindow(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "ReapplyMixinPro") == 0) {
            jsni_handle_ReapplyMixinPro(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetEOPPresent") == 0) {
            jsni_handle_SetEOPPresent(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetAttackJvmti") == 0) {
            jsni_handle_SetAttackJvmti(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetAntiReflect") == 0) {
            jsni_handle_SetAntiReflect(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetAntiUnsafe") == 0) {
            jsni_handle_SetAntiUnsafe(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetAntiMethodHandle") == 0) {
            jsni_handle_SetAntiMethodHandle(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetAntiExec") == 0) {
            jsni_handle_SetAntiExec(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "UploadLxModelPart") == 0) {
            jsni_handle_UploadLxModelPart(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "UploadLxTexture") == 0) {
            jsni_handle_UploadLxTexture(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "UploadLxModelDone") == 0) {
            jsni_handle_UploadLxModelDone(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "UploadLxEntityState") == 0) {
            jsni_handle_UploadLxEntityState(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RenderLxEntityNative") == 0) {
            jsni_handle_RenderLxEntityNative(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetNativeAttackMode") == 0) {
            jsni_handle_SetNativeAttackMode(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "NativeForceKill") == 0) {
            jsni_handle_NativeForceKill(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "HeapScanKillEntities") == 0) {
            jsni_handle_HeapScanKillEntities(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetGdiGuard") == 0) {
            jsni_handle_SetGdiGuard(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetRenderGuard") == 0) {
            jsni_handle_SetRenderGuard(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetNormalRender") == 0) {
            jsni_handle_SetNormalRender(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "NativeGlClear") == 0) {
            jsni_handle_NativeGlClear(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "BeginLosRender") == 0) {
            jsni_handle_BeginLosRender(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "EndLosRender") == 0) {
            jsni_handle_EndLosRender(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "NativeGlFlush") == 0) {
            jsni_handle_NativeGlFlush(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "DrawDeathScreenGDI") == 0) {
            jsni_handle_DrawDeathScreenGDI(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetDeathItem2Active") == 0) {
            jsni_handle_SetDeathItem2Active(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "ProbeJvmUnlock") == 0) {
            jsni_handle_ProbeJvmUnlock(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "UnlockJvmti") == 0) {
            jsni_handle_UnlockJvmti(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RestoreJvmti") == 0) {
            jsni_handle_RestoreJvmti(env, jargs, argCount);
        }
        else {
            // 未知命令 — 设置 RuntimeException 作为 result
            fprintf(stderr, "[LOS] Unknown JSNI command: %s\n", cmd);
            jclass exCls = env->FindClass("java/lang/RuntimeException");
            if (exCls && !env->ExceptionCheck()) {
                char buf[256];
                _snprintf_s(buf, sizeof(buf), _TRUNCATE, "Unknown JSNI command: %s", cmd);
                jstring msg = env->NewStringUTF(buf);
                jmethodID ctor = env->GetMethodID(exCls, "<init>", "(Ljava/lang/String;)V");
                if (ctor && msg) {
                    jobject ex = env->NewObject(exCls, ctor, msg);
                    env->SetStaticObjectField(g_jsniClass, g_jsni_result, ex);
                }
            }
        }

        // 捕获取消 JNI 异常（各 handler 可能产生）
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    } catch (...) {
        fprintf(stderr, "[LOS] poll_jsni: C++ exception in cmd='%s'\n", cmd);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }

    env->ReleaseStringUTFChars(jcmd, cmd);

    // 清空 cmd/args 表示完成，Java 端自旋等待结束
    env->SetStaticObjectField(g_jsniClass, g_jsni_cmd, nullptr);
    env->SetStaticObjectField(g_jsniClass, g_jsni_args, nullptr);

    // 清除重入标志 — 即使发生异常也必须执行（try-catch 保证到此）
    if (guardAcquired && g_jsniProcessingFlag) {
        InterlockedExchange(const_cast<LONG*>(g_jsniProcessingFlag), 0);
    }

    // 清除 thread_local 重入标志
    g_poll_jsni_in_progress = false;
}

static void JNICALL jsni_process_on_current_thread(JNIEnv* env, jclass) {
    bool previous = g_is_poller_thread;
    bool previousSync = g_is_sync_dispatch;
    g_is_poller_thread = true;
    g_is_sync_dispatch = true;
    poll_jsni(env);
    g_is_sync_dispatch = previousSync;
    g_is_poller_thread = previous;
}

// ==================== JSNI: Native 轮询线程 ====================

static volatile bool g_jsniPollerRunning = false;
static HANDLE g_jsniPollerThread = nullptr;

/**
 * Native 轮询线程 — 独立于 classFileLoadHook / GetEnv，
 * 周期性调用 poll_jsni 确保 JSNI 命令能被及时处理。
 * 解决 DLL 重复加载导致 ClassFileLoadHook 被剥离 + GetEnv 空窗期超时问题。
 */
static DWORD WINAPI jsni_poller_thread(LPVOID) {
    JNIEnv* env = nullptr;
    JavaVMAttachArgs args = {0};
    args.version = JNI_VERSION_1_6;
    args.name = (char*)"LOS-JSNI-Poller";
    if (g_jvm->AttachCurrentThread((void**)&env, &args) != JNI_OK || !env) {
        g_jsniPollerRunning = false;
        return 1;
    }
    g_is_poller_thread = true;
    fprintf(stderr, "[LOS] jsni_poller_thread: started (tid=%lu)\n", GetCurrentThreadId());

    int klassCheckCounter = 0;
    int swapHookCheckCounter = 0;
    int instrumentHookCheckCounter = 0;
    while (g_jsniPollerRunning) {
        // GuardCore 心跳 — 被敌方挂起/杀死的 poller 由 watchdog 依据此值重生
        InterlockedIncrement64(&g_pollerHeartbeat);

        poll_jsni(env);
        // native 重绑定：抗敌方 UnregisterNatives / RegisterNatives 劫持
        // （"Native 从 JVM 被清掉" 的根治：周期重注册，内部按 2s 节流）
        try {
            guard_rebind_tick(env);
        } catch (...) {
        }
        static ULONGLONG lastHookWatchTick = 0;
        ULONGLONG nowTick = GetTickCount64();
        // 独立的 RedefineClasses hook-watch 仍按约 50ms 节拍维护，不属于 klassPtr-guard。
        if (g_hookWatchEnabled && (lastHookWatchTick == 0 || nowTick - lastHookWatchTick >= 50)) {
            lastHookWatchTick = nowTick;
            try {
                klass_watch_poll_refresh();
            } catch (...) {
                // 静默吞掉，下轮重试
            }
        }
        // 每 500ms（100 次 5ms 轮询）检测一次 swap hook 是否需要接管
        // 双 DLL 实例场景：确保有 LxEntity 渲染代码的实例最终接管 swap hook
        if (++swapHookCheckCounter >= 100) {
            swapHookCheckCounter = 0;
            lxEnsureSwapHook();
        }
        // 尽早 hook instrument.dll（每 50ms 检测，直到成功），赶在 EOP 的 addTransformer 之前锁死 transformer 链
        if (!g_instrumentHookInstalled && ++instrumentHookCheckCounter >= 10) {
            instrumentHookCheckCounter = 0;
            install_instrument_hook();
        }
        // full-unlock 自愈：敌方可能还原 jvm.dll 的 flag/patch，约 1s 周期重新打回。
        static int unlockReapplyCounter = 0;
        if (los_jvm_unlocked && ++unlockReapplyCounter >= 200) {
            unlockReapplyCounter = 0;
            los_jvm_reapply_unlock();
        }
        // FuncFix 对抗：敌方 FuncFix/PeerJVMTI 还原手术对策（~500ms 校验 + 写回）——
        // env iface 影子表指针写回（错误码 999 根源）+ 全局 vtable hook 槽位重换
        // + DR2 写监视点补挂
        static int funcfixCounter = 0;
        if (++funcfixCounter >= 100) {
            funcfixCounter = 0;
            try {
                funcfix_reassert();
            } catch (...) {
            }
        }
        // 互救：FuncFix PreClean 会冻结/击杀线程——watchdog 被杀时从 poller 侧复活
        // （反向：watchdog 的 guard_check_poller_liveness 按心跳复活 poller）
        if (g_cfgNativeGuard && g_guardCoreOwner && g_guardThreadRunning
                && g_guardThread && WaitForSingleObject(g_guardThread, 0) == WAIT_OBJECT_0) {
            CloseHandle(g_guardThread);
            g_guardThread = nullptr;
            g_guardThreadRunning = false;
            fprintf(stderr, "[LOS] FuncFixWatch: watchdog thread was killed - reviving from poller\n");
            guard_core_start();
        }
        Sleep(5); // 5ms 轮询间隔 — 平衡响应性与 CPU 占用
    }

    g_jvm->DetachCurrentThread();
    return 0;
}

static void start_jsni_poller() {
    // 初始化跨实例共享的重入保护标志（named file mapping）
    if (!g_jsniProcessingFlag) {
        g_jsniFlagMap = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, sizeof(LONG), "LOS_JSNI_ProcessingFlag");
        if (g_jsniFlagMap) {
            g_jsniProcessingFlag = (volatile LONG*)MapViewOfFile(g_jsniFlagMap, FILE_MAP_ALL_ACCESS, 0, 0, sizeof(LONG));
            if (g_jsniProcessingFlag) {
                // 第一个实例创建时初始化为 0；后续实例打开时保持现有值
                if (GetLastError() != ERROR_ALREADY_EXISTS) {
                    *const_cast<LONG*>(g_jsniProcessingFlag) = 0;
                }
            }
        }
    }

    if (g_jsniPollerRunning) return;
    g_jsniPollerRunning = true;
    g_jsniPollerThread = CreateThread(nullptr, 0, jsni_poller_thread, nullptr, 0, nullptr);
}

// ==================== JSNI: 命令处理器 ====================

/**
 * ClassLoadHook — 注册 Java 回调，每次类加载时由 classFileLoadHook 调用。
 * args[0] = Class  (包含静态回调方法的类)
 * args[1] = String (方法名)
 *
 * 回调签名: byte[] loadClass(ClassLoader, String, Class<?>, ProtectionDomain, byte[])
 */
static void jsni_handle_ClassLoadHook(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 2) return;

    jclass cls = (jclass)env->GetObjectArrayElement(args, 0);
    jstring methodName = (jstring)env->GetObjectArrayElement(args, 1);
    if (!cls || !methodName) return;

    const char* mname = env->GetStringUTFChars(methodName, nullptr);
    if (!mname) return;

    const char* sig =
        "(Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/lang/Class;"
        "Ljava/security/ProtectionDomain;[B)[B";

    jmethodID mid = env->GetStaticMethodID(cls, mname, sig);

    if (!mid || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(methodName, mname);
        return;
    }

    env->ReleaseStringUTFChars(methodName, mname);

    // 存储全局引用
    if (g_clh_class) env->DeleteGlobalRef(g_clh_class);
    g_clh_class = (jclass)env->NewGlobalRef(cls);
    g_clh_method = mid;
    g_clh_active = true;
}

/**
 * lxEnsureSwapHook — 确保本实例的 swap hook 是活跃的。
 * 双 DLL 实例场景：旧实例（agentpath）可能先安装了 hook，但没有 LxEntity 渲染代码。
 * 本函数检测 hook 是否已安装，若是则从共享内存读取原始字节并接管 hook，
 * 使本实例的 hooked_wglSwapBuffers（含 LxEntity 渲染）成为活跃 hook。
 * 同时从共享内存同步 Java 回调（g_bsb_class/g_bsb_method）。
 */
static void lxEnsureSwapHook() {
    if (g_swapBuffersHooked) return; // 本实例已安装

    HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
    if (!opengl32) return;
    FARPROC swapProc = GetProcAddress(opengl32, "wglSwapBuffers");
    if (!swapProc) return;

    BYTE* orig = (BYTE*)swapProc;
    bool alreadyHooked = (orig[0] == 0xFF && orig[1] == 0x25 && *(DWORD*)(orig + 2) == 0);

    // 初始化共享内存
    if (!g_swapShared) {
        g_swapShm = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE,
                                        0, sizeof(SwapHookShared), SWAP_SHM_NAME);
        if (g_swapShm) {
            g_swapShared = (SwapHookShared*)MapViewOfFile(g_swapShm, FILE_MAP_ALL_ACCESS, 0, 0,
                                                           sizeof(SwapHookShared));
        }
    }

    if (!alreadyHooked) {
        // 未被 hook — 全新安装
        int patchLen = 0;
        while (patchLen < 14) { patchLen += x64_insn_len(orig + patchLen); }
        std::memcpy(g_swap_orig_bytes, orig, patchLen);
        g_swap_orig_patchLen = patchLen;
        g_swap_orig_addr = orig;
        g_orig_wglSwapBuffers = (WglSwapBuffersFn)swapProc;

        if (g_swapShared) {
            std::memcpy(g_swapShared->origBytes, g_swap_orig_bytes, patchLen);
            g_swapShared->origPatchLen = patchLen;
        }

        DWORD old;
        VirtualProtect(orig, 14, PAGE_EXECUTE_READWRITE, &old);
        orig[0] = 0xFF; orig[1] = 0x25;
        *(DWORD*)(orig + 2) = 0;
        *(BYTE**)(orig + 6) = (BYTE*)hooked_wglSwapBuffers;
        VirtualProtect(orig, 14, old, &old);

        g_swapBuffersHooked = true;
        fprintf(stderr, "[LOS] swap hook: installed fresh at %p\n", (void*)orig);
    } else {
        // 已被其他实例 hook — 从共享内存读取原始字节并接管
        if (g_swapShared && g_swapShared->origPatchLen > 0 && g_swapShared->origPatchLen <= 20) {
            std::memcpy(g_swap_orig_bytes, g_swapShared->origBytes, g_swapShared->origPatchLen);
            g_swap_orig_patchLen = g_swapShared->origPatchLen;
            g_swap_orig_addr = orig;
            g_orig_wglSwapBuffers = (WglSwapBuffersFn)swapProc;

            DWORD old;
            VirtualProtect(orig, 14, PAGE_EXECUTE_READWRITE, &old);
            orig[0] = 0xFF; orig[1] = 0x25;
            *(DWORD*)(orig + 2) = 0;
            *(BYTE**)(orig + 6) = (BYTE*)hooked_wglSwapBuffers;
            VirtualProtect(orig, 14, old, &old);

            g_swapBuffersHooked = true;
            fprintf(stderr, "[LOS] swap hook: took over from other instance (origLen=%d)\n",
                    g_swapShared->origPatchLen);
        }
    }

    // 从共享内存同步 Java 回调（g_bsb_class / g_bsb_method）
    if (g_swapShared && g_swapShared->callbackValid && !g_bsb_class) {
        g_bsb_class = (jclass)g_swapShared->callbackClass;
        g_bsb_method = (jmethodID)g_swapShared->callbackMethod;
        g_bsb_active = true;
        fprintf(stderr, "[LOS] swap hook: synced Java callback from shared memory\n");
    }
}

/**
 * BindSwapBuffers — 注册 swapBuffers 回调并 hook wglSwapBuffers。
 * args[0] = Class  (包含静态回调方法的类)
 * args[1] = String (方法名)
 *
 * 回调签名: void swapBuffers()
 */
static void jsni_handle_BindSwapBuffers(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 2) return;

    jclass cls = (jclass)env->GetObjectArrayElement(args, 0);
    jstring methodName = (jstring)env->GetObjectArrayElement(args, 1);
    if (!cls || !methodName) return;

    const char* mname = env->GetStringUTFChars(methodName, nullptr);
    if (!mname) return;

    jmethodID mid = env->GetStaticMethodID(cls, mname, "()V");

    if (!mid || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(methodName, mname);
        return;
    }

    env->ReleaseStringUTFChars(methodName, mname);

    // 存储全局引用
    if (g_bsb_class) env->DeleteGlobalRef(g_bsb_class);
    g_bsb_class = (jclass)env->NewGlobalRef(cls);
    g_bsb_method = mid;
    g_bsb_active = true;

    // 保存回调到共享内存，让其他 DLL 实例也能调用
    if (!g_swapShared) {
        g_swapShm = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE,
                                        0, sizeof(SwapHookShared), SWAP_SHM_NAME);
        if (g_swapShm) {
            g_swapShared = (SwapHookShared*)MapViewOfFile(g_swapShm, FILE_MAP_ALL_ACCESS, 0, 0,
                                                           sizeof(SwapHookShared));
        }
    }
    if (g_swapShared) {
        g_swapShared->callbackClass = (uintptr_t)g_bsb_class;
        g_swapShared->callbackMethod = (uintptr_t)g_bsb_method;
        g_swapShared->callbackValid = 1;
    }

    // 安装 swap hook（使用 lxEnsureSwapHook 统一处理双实例）
    lxEnsureSwapHook();
}

/**
 * hooked_wglSwapBuffers — wglSwapBuffers 的 inline hook 处理函数。
 * 先调用 Java 回调，再用 unhook-call-rehook 调用原始函数。
 * 不使用 trampoline，避免 RIP 相对寻址指令在跳板中失效。
 */
static BOOL WINAPI hooked_wglSwapBuffers(HDC hdc) {
    // 一次性诊断：确认 swap hook 被调用
    static int s_swapCallCount = 0;
    if (s_swapCallCount < 1) {
        s_swapCallCount++;
        fprintf(stderr, "[LOS] LxEntity swap-hook: hooked_wglSwapBuffers CALLED (modelReady=%d, renderReq=%d, dataReady=%d)\n",
                (int)g_lxModelReady, (int)g_lxRenderRequested, (int)g_lxModelDataReady);
    }
    // 调用 Java 回调
    if (g_bsb_active && g_bsb_class && g_bsb_method && g_jvm) {
        JNIEnv* env = nullptr;
        jint getEnvResult = g_jvm->GetEnv((void**)&env, JNI_VERSION_1_6);
        bool needDetach = false;

        if (getEnvResult == JNI_EDETACHED) {
            // 当前线程未附加到 JVM（如 OpenGL 渲染线程），需要附加
            if (g_jvm->AttachCurrentThread((void**)&env, nullptr) == JNI_OK) {
                needDetach = true;
            }
        }

        if (env) {
            env->CallStaticVoidMethod(g_bsb_class, g_bsb_method);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            }

            if (needDetach) {
                g_jvm->DetachCurrentThread();
            }
        }
    }

    // CPU 物理屏幕 Overlay 不使用当前 GL context；swap 只负责唤醒独立线程。
    lxOverlayWake();

    // 调用原始 wglSwapBuffers — 使用 unhook-call-rehook 避免 trampoline 的 RIP 相对寻址问题
    if (g_swap_orig_addr && g_orig_wglSwapBuffers) {
        // 1. 临时还原原始字节
        DWORD old;
        VirtualProtect(g_swap_orig_addr, g_swap_orig_patchLen, PAGE_EXECUTE_READWRITE, &old);
        std::memcpy(g_swap_orig_addr, g_swap_orig_bytes, g_swap_orig_patchLen);
        VirtualProtect(g_swap_orig_addr, g_swap_orig_patchLen, old, &old);

        // 2. 调用原始函数
        BOOL result = g_orig_wglSwapBuffers(hdc);

        // 3. 重新安装 hook
        VirtualProtect(g_swap_orig_addr, 14, PAGE_EXECUTE_READWRITE, &old);
        g_swap_orig_addr[0] = 0xFF;
        g_swap_orig_addr[1] = 0x25;
        *(DWORD*)(g_swap_orig_addr + 2) = 0;
        *(BYTE**)(g_swap_orig_addr + 6) = (BYTE*)hooked_wglSwapBuffers;
        VirtualProtect(g_swap_orig_addr, 14, old, &old);

        // 4. DeathItem2 分层窗口覆盖层 — swap 后检查窗口 rect 变化重推
        //    覆盖层是独立 WS_EX_LAYERED|TOPMOST 窗口，syscall 推送，不依赖 GDI-on-HDC
        if (g_deathItem2Active) {
            deathOverlayFrameUpdate();
        }

        return result;
    }
    return FALSE;
}

/**
 * DefineClass — 通过 JNI DefineClass 定义类。
 * args[0] = String (类名)
 * args[1] = ClassLoader
 * args[2] = byte[] (类字节码)
 */
static void jsni_handle_DefineClass(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 3) return;

    jstring className = (jstring)env->GetObjectArrayElement(args, 0);
    jobject loader   = env->GetObjectArrayElement(args, 1);
    jbyteArray bytecode = (jbyteArray)env->GetObjectArrayElement(args, 2);

    if (!className || !bytecode) return;

    const char* name = env->GetStringUTFChars(className, nullptr);
    if (!name) return;

    jsize len = env->GetArrayLength(bytecode);
    jbyte* data = env->GetByteArrayElements(bytecode, nullptr);
    if (!data) {
        env->ReleaseStringUTFChars(className, name);
        return;
    }

    jclass result = env->DefineClass(name, loader, data, len);

    env->ReleaseByteArrayElements(bytecode, data, JNI_ABORT);
    env->ReleaseStringUTFChars(className, name);

    if (!env->ExceptionCheck()) {
        env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
    } else {
        env->ExceptionClear();
    }
}

/**
 * Return — 使指定 DLL 的函数直接返回 0。
 * args[0] = String (DLL 名，如 "Gdi32.dll")
 * args[1] = String (函数名，如 "StretchBlt")
 *
 * 在函数入口写入 xor eax,eax; ret (3 bytes)，使其立即返回 0。
 * 同时保存原始 3 字节，供 restore_return_func 恢复。
 */

// 保存被 patch 函数的原始字节，key = "dll!func"
struct PatchedFuncEntry { void* addr; BYTE originalBytes[3]; };
static std::map<std::string, PatchedFuncEntry> g_patchedFuncs;
// disable-window 运行时开关（区别于 g_cfgDisableWindow 配置标志）
static volatile bool g_disableWindowEnabled = false;

static void apply_return_func(const char* dll, const char* func) {
    HMODULE hMod = GetModuleHandleA(dll);
    if (!hMod) hMod = LoadLibraryA(dll);
    if (!hMod) return;
    FARPROC addr = GetProcAddress(hMod, func);
    if (!addr) return;

    std::string key = std::string(dll) + "!" + func;

    DWORD old;
    if (VirtualProtect(addr, 3, PAGE_EXECUTE_READWRITE, &old)) {
        BYTE* code = (BYTE*)addr;

        // 保存原始字节（仅首次 patch 时保存，避免覆盖）
        if (g_patchedFuncs.find(key) == g_patchedFuncs.end()) {
            PatchedFuncEntry entry;
            entry.addr = (void*)addr;
            entry.originalBytes[0] = code[0];
            entry.originalBytes[1] = code[1];
            entry.originalBytes[2] = code[2];
            g_patchedFuncs[key] = entry;
        }

        code[0] = 0x31;
        code[1] = 0xC0;
        code[2] = 0xC3;
        VirtualProtect(addr, 3, old, &old);
    }
}

/**
 * restore_return_func — 恢复被 apply_return_func patch 的函数原始字节。
 * 返回 true 表示成功恢复，false 表示未找到 patch 记录。
 */
static bool restore_return_func(const char* dll, const char* func) {
    std::string key = std::string(dll) + "!" + func;
    auto it = g_patchedFuncs.find(key);
    if (it == g_patchedFuncs.end()) return false;

    PatchedFuncEntry& pf = it->second;
    DWORD old;
    if (VirtualProtect(pf.addr, 3, PAGE_EXECUTE_READWRITE, &old)) {
        BYTE* code = (BYTE*)pf.addr;
        code[0] = pf.originalBytes[0];
        code[1] = pf.originalBytes[1];
        code[2] = pf.originalBytes[2];
        VirtualProtect(pf.addr, 3, old, &old);
    }
    g_patchedFuncs.erase(it);
    return true;
}

static void apply_return_lib_all(const char* dll) {
    HMODULE hMod = GetModuleHandleA(dll);
    if (!hMod) hMod = LoadLibraryA(dll);
    if (!hMod) return;
    IMAGE_DOS_HEADER* dos = (IMAGE_DOS_HEADER*)hMod;
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return;
    IMAGE_NT_HEADERS* nt = (IMAGE_NT_HEADERS*)((BYTE*)hMod + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return;
    IMAGE_DATA_DIRECTORY* exportDir = &nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT];
    if (exportDir->VirtualAddress == 0 || exportDir->Size == 0) return;

    IMAGE_EXPORT_DIRECTORY* exports = (IMAGE_EXPORT_DIRECTORY*)((BYTE*)hMod + exportDir->VirtualAddress);
    DWORD* funcs    = (DWORD*)((BYTE*)hMod + exports->AddressOfFunctions);
    DWORD* names    = (DWORD*)((BYTE*)hMod + exports->AddressOfNames);
    WORD*  ordinals = (WORD*)((BYTE*)hMod + exports->AddressOfNameOrdinals);

    for (DWORD i = 0; i < exports->NumberOfNames; i++) {
        FARPROC addr = (FARPROC)((BYTE*)hMod + funcs[ordinals[i]]);
        if ((BYTE*)addr >= (BYTE*)hMod + exportDir->VirtualAddress &&
            (BYTE*)addr <  (BYTE*)hMod + exportDir->VirtualAddress + exportDir->Size) {
            continue;
        }
        DWORD old;
        if (VirtualProtect(addr, 3, PAGE_EXECUTE_READWRITE, &old)) {
            BYTE* code = (BYTE*)addr;
            code[0] = 0x31;
            code[1] = 0xC0;
            code[2] = 0xC3;
            VirtualProtect(addr, 3, old, &old);
        }
    }
}

static void jsni_handle_Return(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 2) return;

    jstring dllName  = (jstring)env->GetObjectArrayElement(args, 0);
    jstring funcName = (jstring)env->GetObjectArrayElement(args, 1);
    if (!dllName || !funcName) return;

    const char* dll  = env->GetStringUTFChars(dllName, nullptr);
    const char* func = env->GetStringUTFChars(funcName, nullptr);
    if (!dll || !func) {
        if (dll)  env->ReleaseStringUTFChars(dllName, dll);
        if (func) env->ReleaseStringUTFChars(funcName, func);
        return;
    }

    apply_return_func(dll, func);

    env->ReleaseStringUTFChars(dllName, dll);
    env->ReleaseStringUTFChars(funcName, func);
}

/**
 * ReturnLibAll — 使整个 DLL 的所有导出函数返回 0。
 * args[0] = String (DLL 名，如 "Msimg32.dll")
 *
 * 遍历 PE 导出表，对每个导出函数写入 xor eax,eax; ret。
 */
static void jsni_handle_ReturnLibAll(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;

    jstring dllName = (jstring)env->GetObjectArrayElement(args, 0);
    if (!dllName) return;

    const char* dll = env->GetStringUTFChars(dllName, nullptr);
    if (!dll) return;

    apply_return_lib_all(dll);

    env->ReleaseStringUTFChars(dllName, dll);
}

// JVMTI 返回码诊断名称。仅用于日志，不参与任何放行/拒绝决策。
static const char* los_jvmti_error_name(jvmtiError err) {
    switch (err) {
        case JVMTI_ERROR_NONE: return "JVMTI_ERROR_NONE";
        case JVMTI_ERROR_INVALID_CLASS_FORMAT: return "JVMTI_ERROR_INVALID_CLASS_FORMAT";
        case JVMTI_ERROR_FAILS_VERIFICATION: return "JVMTI_ERROR_FAILS_VERIFICATION";
        case JVMTI_ERROR_UNSUPPORTED_REDEFINITION_METHOD_ADDED: return "JVMTI_ERROR_UNSUPPORTED_REDEFINITION_METHOD_ADDED";
        case JVMTI_ERROR_UNSUPPORTED_REDEFINITION_SCHEMA_CHANGED: return "JVMTI_ERROR_UNSUPPORTED_REDEFINITION_SCHEMA_CHANGED";
        case JVMTI_ERROR_UNSUPPORTED_REDEFINITION_METHOD_DELETED: return "JVMTI_ERROR_UNSUPPORTED_REDEFINITION_METHOD_DELETED";
        case JVMTI_ERROR_UNSUPPORTED_REDEFINITION_METHOD_MODIFIERS_CHANGED: return "JVMTI_ERROR_UNSUPPORTED_REDEFINITION_METHOD_MODIFIERS_CHANGED";
        case JVMTI_ERROR_UNSUPPORTED_REDEFINITION_CLASS_ATTRIBUTE_CHANGED: return "JVMTI_ERROR_UNSUPPORTED_REDEFINITION_CLASS_ATTRIBUTE_CHANGED";
        case JVMTI_ERROR_UNMODIFIABLE_CLASS: return "JVMTI_ERROR_UNMODIFIABLE_CLASS";
        case JVMTI_ERROR_MUST_POSSESS_CAPABILITY: return "JVMTI_ERROR_MUST_POSSESS_CAPABILITY";
        case JVMTI_ERROR_NATIVE_METHOD: return "JVMTI_ERROR_NATIVE_METHOD";
        case JVMTI_ERROR_INTERNAL: return "JVMTI_ERROR_INTERNAL";
        default: return "JVMTI_ERROR_UNKNOWN";
    }
}

static void los_log_jvmti_class_result(const char* operation, jclass cls, jvmtiError err) {
    if (!g_cfgVerboseLog && err == JVMTI_ERROR_NONE) return;

    char* signature = nullptr;
    if (g_jvmti && cls) {
        g_jvmti->GetClassSignature(cls, &signature, nullptr);
    }
    fprintf(stderr, "[LOS][DIAG] %s target=%s err=%d (%s)\n",
            operation,
            signature ? signature : "<unknown>",
            (int)err,
            los_jvmti_error_name(err));
    if (signature && g_jvmti) {
        g_jvmti->Deallocate((unsigned char*)signature);
    }
}

// ==================== JVMTI 解锁探测（只读） ====================
// 目的：定位当前 Zulu 17 jvm.dll 中 VM_RedefineClasses 校验点的运行时地址，
// 为后续 patch 提供精确锚点。只读字节、只输出日志，不修改任何内存。
// 锚点来自该 jvm.dll 的 .rdata vtable 与 PDB（image base 0x180000000）。
struct LosJvmUnlockAnchor {
    const char* name;
    DWORD rva;
};

static const LosJvmUnlockAnchor LOS_JVM_UNLOCK_ANCHORS[] = {
    { "VM_RedefineClasses::doit",          0x539380 },
    { "CheckClass::do_klass",              0x539120 },
    { "AdjustAndCleanMetadata::do_klass",  0x538F20 },
    { "redefine_single_class",             0x53B4F0 },
};

static bool los_is_readable(const void* p, size_t n) {
    if (!p) return false;
    MEMORY_BASIC_INFORMATION mbi = {};
    if (VirtualQuery(p, &mbi, sizeof(mbi)) != sizeof(mbi)) return false;
    if (mbi.State != MEM_COMMIT) return false;
    if (mbi.Protect == PAGE_NOACCESS || mbi.Protect == 0) return false;
    DWORD prot = mbi.Protect & 0xFF;
    if (prot == PAGE_EXECUTE || prot == PAGE_EXECUTE_READ
        || prot == PAGE_EXECUTE_READWRITE || prot == PAGE_EXECUTE_WRITECOPY
        || prot == PAGE_READONLY || prot == PAGE_READWRITE || prot == PAGE_WRITECOPY) {
        return ((uintptr_t)p + n) <= ((uintptr_t)mbi.BaseAddress + mbi.RegionSize);
    }
    return false;
}

// 扫描 x64 机器码中的 MOV EAX/ECX/EDX, imm32 模式，imm 为给定值。
// 仅用于报告命中偏移，不做任何写入。
static int los_scan_imm32(const unsigned char* p, size_t n, unsigned int imm, int* outOffsets, int maxOut) {
    int found = 0;
    for (size_t i = 0; i + 6 <= n; i++) {
        unsigned char op = p[i];
        unsigned char r = op & 7;
        // B8+r = mov eax..edi, imm32 ; B9+r = mov ecx..esi? 实际 0xB8..0xBF 覆盖 eax/ecx/edx/ebx/esp/ebp/esi/edi
        if (op >= 0xB8 && op <= 0xBF) {
            (void)r;
            unsigned int v = *(const unsigned int*)(p + i + 1);
            if (v == imm && found < maxOut) {
                outOffsets[found++] = (int)i;
            }
            i += 4;
        }
        // C7 /0 id = mov r/m32, imm32（常用于栈上写错误码再返回）
        else if (op == 0xC7 && i + 7 <= n && (p[i+1] >> 6) == 0) {
            unsigned int v = *(const unsigned int*)(p + i + 3);
            if (v == imm && found < maxOut) {
                outOffsets[found++] = (int)i;
            }
            i += 6;
        }
    }
    return found;
}

static void jsni_handle_ProbeJvmUnlock(JNIEnv* env, jobjectArray args, jint argCount) {
    (void)args; (void)argCount;
    HMODULE jvm = GetModuleHandleW(L"jvm.dll");
    if (!jvm) {
        fprintf(stderr, "[LOS] ProbeJvmUnlock: jvm.dll not loaded\n");
        jclass strCls = env->FindClass("java/lang/String");
        if (strCls && !env->ExceptionCheck()) {
            jstring s = env->NewStringUTF("jvm.dll not loaded");
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, s);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    uintptr_t base = (uintptr_t)jvm;
    fprintf(stderr, "[LOS] ProbeJvmUnlock: jvm.dll base=%p\n", (void*)base);

    // 错误码：62 FAILS_VERIFICATION / 63 METHOD_ADDED / 64 SCHEMA_CHANGED /
    // 67 METHOD_DELETED / 71 METHOD_MODIFIERS_CHANGED / 72 CLASS_ATTRIBUTE_CHANGED
    static const unsigned int kErrorCodes[] = { 62, 63, 64, 67, 71, 72 };

    char result[2048] = {0};
    int used = 0;
    for (const auto& a : LOS_JVM_UNLOCK_ANCHORS) {
        void* addr = (void*)(base + a.rva);
        if (!los_is_readable(addr, 256)) {
            fprintf(stderr, "[LOS] ProbeJvmUnlock: %s @ RVA 0x%X -> %p NOT READABLE\n", a.name, a.rva, addr);
            continue;
        }
        const unsigned char* code = (const unsigned char*)addr;
        fprintf(stderr, "[LOS] ProbeJvmUnlock: %s @ RVA 0x%X -> %p head: %02X %02X %02X %02X %02X %02X %02X %02X\n",
                a.name, a.rva, addr,
                code[0], code[1], code[2], code[3], code[4], code[5], code[6], code[7]);

        int hits[16] = {0};
        for (unsigned int ec : kErrorCodes) {
            int n = los_scan_imm32(code, 512, ec, hits, 16);
            if (n > 0) {
                for (int k = 0; k < n && k < 16; k++) {
                    fprintf(stderr, "[LOS] ProbeJvmUnlock:   err=%u at %s+0x%X\n", ec, a.name, hits[k]);
                }
            }
        }
        if (used < (int)sizeof(result) - 128) {
            used += _snprintf_s(result + used, sizeof(result) - used, _TRUNCATE,
                "%s=0x%X;", a.name, a.rva);
        }
    }

    // 报告 g_orig 指针（JVMTI 层入口，用于对照）
    fprintf(stderr, "[LOS] ProbeJvmUnlock: g_orig_jvmti_RedefineClasses=%p g_orig_jvmti_RetransformClasses=%p attackJvmti=%d\n",
            (void*)g_orig_jvmti_RedefineClasses, (void*)g_orig_jvmti_RetransformClasses, (int)g_attackJvmtiEnabled);

    jclass strCls = env->FindClass("java/lang/String");
    if (strCls && !env->ExceptionCheck()) {
        jstring s = env->NewStringUTF(result);
        env->SetStaticObjectField(g_jsniClass, g_jsni_result, s);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// ==================== JVMTI 全解限（可回滚，本机自用） ====================
// 目标：解除 JVMTI RedefineClasses/RetransformClasses 对"已加载类"的全部 schema 限制：
//   任意方法增删、方法/类修饰符变化、字段增删/改类型、继承关系（父类/接口）变化、跳过字节码验证。
//   全部在内存里完成，不需要任何 -XX / -X 启动参数（用户启动器无法加参数）。
//
// 机制（Zulu 17.0.18+8 jvm.dll，objdump 反汇编逐字节确认，全部带原始字节校验）：
// 1) 直接改写 3 个 HotSpot product 标志的全局 bool（等价于改启动参数）：
//      AllowRedefinitionToAddDeleteMethods  0xB93DA4 -> 1（允许增删方法的基础开关）
//      BytecodeVerificationLocal            0xB93D0D -> 0（跳过字节码验证）
//      BytecodeVerificationRemote           0xB28AAD -> 0（跳过字节码验证）
// 2) patch 15 个机器码点（只改门控/分支，不破坏 compare_and_normalize_class_versions 的规范化）：
//      - 方法增删：NOP 掉 can_add_or_delete 内联的 is_private / is_static||is_final 四个条件跳转，
//        支持任意方法（含 public/instance）。
//      - 方法修饰符：NOP 掉 METHOD_MODIFIERS_CHANGED 的 jne。
//      - 类修饰符：je -> jmp（恒走"修饰符相等"分支）。
//      - 继承关系：父类 / 接口数量的 je -> jmp，接口名称的 jne -> NOP。
//      - 字段：NOP 掉 name/sig、offset、modifiers、count 四组校验的条件跳转。
//
// 安全提示：标准 HotSpot 的转移代码不会重建实例布局与 vtable/itable，所以"字段/继承"
// 这两类在 patch 后会被"接受"但实际可能得不到正确结果（用户明确要求全部解限、不计稳定性）。
// 所有 patch 点都做原始字节校验，jvm.dll 构建不匹配（升级后）直接拒绝、不写坏内存；
// 保存原值，可完整回滚。

// 需要改写的标志全局变量（.data，bool，1 字节）。{ RVA, 目标值 }
struct LosJvmFlagWrite {
    DWORD rva;
    unsigned char value;
};
static const LosJvmFlagWrite LOS_JVM_FLAG_WRITES[] = {
    { 0xB93DA4, 1 },  // AllowRedefinitionToAddDeleteMethods -> true
    { 0xB93D0D, 0 },  // BytecodeVerificationLocal -> false（跳过验证）
    { 0xB28AAD, 0 },  // BytecodeVerificationRemote -> false（跳过验证）
};

// 构建一致性校验锚点：can_add_or_delete 内联处对标志的读取指令
// `80 3D disp32 00`（cmp byte ptr [rip+disp32], 0x0）。两处都命中才认为 jvm.dll 构建匹配。
struct LosJvmFlagRefSite {
    DWORD rva;
    unsigned char bytes[7];
};
static const LosJvmFlagRefSite LOS_JVM_FLAG_REF_SITES[] = {
    { 0x53887E, { 0x80, 0x3D, 0x1F, 0xB5, 0x65, 0x00, 0x00 } }, // "added" 路径
    { 0x53899B, { 0x80, 0x3D, 0x02, 0xB4, 0x65, 0x00, 0x00 } }, // "deleted" 路径
};

// 需要 patch 的机器码点（orig = 期望的原始字节，repl = 替换字节，len = 长度）。
struct LosJvmPatchSite {
    DWORD rva;
    unsigned char orig[6];
    unsigned char repl[6];
    int len;
};
static const LosJvmPatchSite LOS_JVM_UNLOCK_SITES[] = {
    // ---- 方法增删：任意方法（去掉 private/static/final 限制）----
    { 0x538894, { 0x0F, 0x84, 0xE4, 0x02, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x53889D, { 0x0F, 0x84, 0xDB, 0x02, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x5389B2, { 0x0F, 0x84, 0x04, 0x02, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x5389BB, { 0x0F, 0x84, 0xFB, 0x01, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    // ---- 方法修饰符变化 ----
    { 0x538A39, { 0x0F, 0x85, 0xC5, 0x01, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    // ---- 类修饰符变化 ----
    { 0x538363, { 0x74, 0x39, 0x00, 0x00, 0x00, 0x00 }, { 0xEB, 0x39, 0x00, 0x00, 0x00, 0x00 }, 2 },
    // ---- 继承关系：父类 / 接口数量 / 接口名称 ----
    { 0x537EFF, { 0x74, 0x66, 0x00, 0x00, 0x00, 0x00 }, { 0xEB, 0x66, 0x00, 0x00, 0x00, 0x00 }, 2 },
    { 0x537F7A, { 0x74, 0x3F, 0x00, 0x00, 0x00, 0x00 }, { 0xEB, 0x3F, 0x00, 0x00, 0x00, 0x00 }, 2 },
    { 0x537FEF, { 0x75, 0x52, 0x00, 0x00, 0x00, 0x00 }, { 0x90, 0x90, 0x00, 0x00, 0x00, 0x00 }, 2 },
    // ---- 字段：name / sig / offset / modifiers / count ----
    { 0x538466, { 0x0F, 0x85, 0xA8, 0x01, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x53846F, { 0x0F, 0x85, 0x9F, 0x01, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x5384AF, { 0x0F, 0x85, 0xCC, 0x00, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x5384E1, { 0x75, 0x56, 0x00, 0x00, 0x00, 0x00 }, { 0x90, 0x90, 0x00, 0x00, 0x00, 0x00 }, 2 },
    { 0x53867F, { 0x0F, 0x8C, 0xC2, 0x05, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x538690, { 0x0F, 0x8C, 0xB1, 0x05, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
};

static unsigned char los_jvm_flag_orig[sizeof(LOS_JVM_FLAG_WRITES) / sizeof(LOS_JVM_FLAG_WRITES[0])];

// 校验 jvm.dll 构建是否与当前硬编码 RVA 一致（标志引用点 + 所有 patch 点的原始字节）。
static bool los_jvm_verify_build(HMODULE jvm) {
    for (const auto& s : LOS_JVM_FLAG_REF_SITES) {
        const unsigned char* p = (const unsigned char*)jvm + s.rva;
        if (!los_is_readable(p, 7)) return false;
        if (std::memcmp(p, s.bytes, 7) != 0) return false;
    }
    for (const auto& s : LOS_JVM_UNLOCK_SITES) {
        const unsigned char* p = (const unsigned char*)jvm + s.rva;
        if (!los_is_readable(p, s.len)) return false;
        if (std::memcmp(p, s.orig, s.len) != 0) return false;
    }
    return true;
}

// 写 jvm.dll 指定 RVA 的单字节（自动改页保护并刷指令缓存）。返回是否成功。
static bool los_jvm_write_byte(HMODULE jvm, DWORD rva, unsigned char value) {
    unsigned char* p = (unsigned char*)jvm + rva;
    if (!los_is_readable(p, 1)) return false;
    DWORD old = 0;
    if (!VirtualProtect(p, 1, PAGE_READWRITE, &old)) return false;
    *p = value;
    VirtualProtect(p, 1, old, &old);
    FlushInstructionCache(GetCurrentProcess(), p, 1);
    return true;
}

// 向 .text 指定 RVA 写入 len 字节（自动改页保护并刷指令缓存）。返回是否成功。
static bool los_jvm_patch_range(HMODULE jvm, DWORD rva, const unsigned char* bytes, int len) {
    unsigned char* p = (unsigned char*)jvm + rva;
    if (!los_is_readable(p, len)) return false;
    DWORD old = 0;
    if (!VirtualProtect(p, len, PAGE_EXECUTE_READWRITE, &old)) return false;
    std::memcpy(p, bytes, len);
    VirtualProtect(p, len, old, &old);
    FlushInstructionCache(GetCurrentProcess(), p, len);
    return true;
}

// 周期自愈：若 full-unlock 已开启但敌方还原了 flag/patch，则重新打回。
// 由 poller 线程周期调用，对抗敌方（EOP）对 jvm.dll .text 的还原。
static void los_jvm_reapply_unlock() {
    if (!los_jvm_unlocked) return;
    HMODULE jvm = GetModuleHandleW(L"jvm.dll");
    if (!jvm) return;
    const int nFlags = (int)(sizeof(LOS_JVM_FLAG_WRITES) / sizeof(LOS_JVM_FLAG_WRITES[0]));
    for (int i = 0; i < nFlags; i++) {
        unsigned char* p = (unsigned char*)jvm + LOS_JVM_FLAG_WRITES[i].rva;
        if (los_is_readable(p, 1) && *p != LOS_JVM_FLAG_WRITES[i].value) {
            los_jvm_write_byte(jvm, LOS_JVM_FLAG_WRITES[i].rva, LOS_JVM_FLAG_WRITES[i].value);
        }
    }
    for (const auto& s : LOS_JVM_UNLOCK_SITES) {
        const unsigned char* p = (const unsigned char*)jvm + s.rva;
        if (los_is_readable(p, s.len) && std::memcmp(p, s.repl, s.len) != 0) {
            los_jvm_patch_range(jvm, s.rva, s.repl, s.len);
        }
    }
}

static void jsni_handle_UnlockJvmti(JNIEnv* env, jobjectArray args, jint argCount) {
    (void)args; (void)argCount;
    HMODULE jvm = GetModuleHandleW(L"jvm.dll");
    if (!jvm) {
        fprintf(stderr, "[LOS] UnlockJvmti: jvm.dll not loaded\n");
        return;
    }
    if (los_jvm_unlocked) {
        fprintf(stderr, "[LOS] UnlockJvmti: already patched\n");
        return;
    }
    const int nFlags = (int)(sizeof(LOS_JVM_FLAG_WRITES) / sizeof(LOS_JVM_FLAG_WRITES[0]));
    const int nSites = (int)(sizeof(LOS_JVM_UNLOCK_SITES) / sizeof(LOS_JVM_UNLOCK_SITES[0]));
    int ok = 0;
    if (!los_jvm_verify_build(jvm)) {
        fprintf(stderr, "[LOS] UnlockJvmti: jvm.dll build mismatch (patch sites not matched), abort\n");
    } else {
        // 保存标志原值，写目标值
        for (int i = 0; i < nFlags; i++) {
            los_jvm_flag_orig[i] = *((unsigned char*)jvm + LOS_JVM_FLAG_WRITES[i].rva);
        }
        bool flagsOk = true;
        for (int i = 0; i < nFlags; i++) {
            if (!los_jvm_write_byte(jvm, LOS_JVM_FLAG_WRITES[i].rva, LOS_JVM_FLAG_WRITES[i].value)) {
                flagsOk = false;
                fprintf(stderr, "[LOS] UnlockJvmti: failed to write flag RVA 0x%X\n", LOS_JVM_FLAG_WRITES[i].rva);
            }
        }
        if (!flagsOk) {
            for (int i = 0; i < nFlags; i++) los_jvm_write_byte(jvm, LOS_JVM_FLAG_WRITES[i].rva, los_jvm_flag_orig[i]);
            fprintf(stderr, "[LOS] UnlockJvmti: flag write failed, rolled back\n");
        } else {
            ok = nFlags;
            for (const auto& s : LOS_JVM_UNLOCK_SITES) {
                if (los_jvm_patch_range(jvm, s.rva, s.repl, s.len)) {
                    ok++;
                } else {
                    for (const auto& t : LOS_JVM_UNLOCK_SITES) los_jvm_patch_range(jvm, t.rva, t.orig, t.len);
                    for (int i = 0; i < nFlags; i++) los_jvm_write_byte(jvm, LOS_JVM_FLAG_WRITES[i].rva, los_jvm_flag_orig[i]);
                    ok = 0;
                    fprintf(stderr, "[LOS] UnlockJvmti: failed to patch site 0x%X, rolled back\n", s.rva);
                    break;
                }
            }
        }
        if (ok > 0) {
            los_jvm_unlocked = true;
            fprintf(stderr, "[LOS] UnlockJvmti: FULL UNLOCK — %d flags + %d/%d code sites (any method/field/hierarchy/modifier, no verification)\n",
                    nFlags, ok - nFlags, nSites);
        }
    }
    if (env && g_jsniClass && !env->ExceptionCheck()) {
        jclass intCls = env->FindClass("java/lang/Integer");
        if (intCls) {
            jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
            if (ctor) {
                env->SetStaticObjectField(g_jsniClass, g_jsni_result, env->NewObject(intCls, ctor, (jint)ok));
            }
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void jsni_handle_RestoreJvmti(JNIEnv* env, jobjectArray args, jint argCount) {
    (void)args; (void)argCount;
    HMODULE jvm = GetModuleHandleW(L"jvm.dll");
    if (!jvm) {
        fprintf(stderr, "[LOS] RestoreJvmti: jvm.dll not loaded\n");
        return;
    }
    if (!los_jvm_unlocked) {
        fprintf(stderr, "[LOS] RestoreJvmti: not patched\n");
        return;
    }
    const int nFlags = (int)(sizeof(LOS_JVM_FLAG_WRITES) / sizeof(LOS_JVM_FLAG_WRITES[0]));
    const int nSites = (int)(sizeof(LOS_JVM_UNLOCK_SITES) / sizeof(LOS_JVM_UNLOCK_SITES[0]));
    int restored = 0;
    for (const auto& s : LOS_JVM_UNLOCK_SITES) {
        if (los_jvm_patch_range(jvm, s.rva, s.orig, s.len)) restored++;
    }
    int flagsRestored = 0;
    for (int i = 0; i < nFlags; i++) {
        if (los_jvm_write_byte(jvm, LOS_JVM_FLAG_WRITES[i].rva, los_jvm_flag_orig[i])) flagsRestored++;
    }
    los_jvm_unlocked = false;
    fprintf(stderr, "[LOS] RestoreJvmti: restored %d/%d code sites, %d/%d flags\n",
            restored, nSites, flagsRestored, nFlags);
    if (env && g_jsniClass && !env->ExceptionCheck()) {
        jclass intCls = env->FindClass("java/lang/Integer");
        if (intCls) {
            jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
            if (ctor) {
                env->SetStaticObjectField(g_jsniClass, g_jsni_result, env->NewObject(intCls, ctor, (jint)0));
            }
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

/**
 * RetransformClass — 调用 JVM TI RetransformClasses。
 * args[0] = Class (要触发重转换的类)
 */
static void jsni_handle_RetransformClass(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1 || !g_jvmti) return;

    jclass cls = (jclass)env->GetObjectArrayElement(args, 0);
    if (!cls) return;

    // 注意：不在此调用 SetEventCallbacks — 会覆盖整个回调表（包括 Forge/EOP 的回调），
    // 导致 Forge 类转换管道损坏，EOP initEOP 中 getDeclaredMethods0 崩溃。
    // RetransformEOP 改用 RedefineClass（直接传修改后的字节码，不依赖 ClassFileLoadHook）。

    jvmtiError err = (g_orig_jvmti_RetransformClasses ? g_orig_jvmti_RetransformClasses(g_jvmti, 1, &cls) : g_jvmti->RetransformClasses(1, &cls));
    los_log_jvmti_class_result("RetransformClass", cls, err);

    // 返回错误码作为 result（Integer）
    jclass intCls = env->FindClass("java/lang/Integer");
    if (intCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
        if (ctor) {
            jobject result = env->NewObject(intCls, ctor, (jint)err);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

/**
 * RetransformClassLOS — 绕过 vtable hook 直接调用原始 RetransformClasses。
 * 专门用于 LOS 自身的 restore-self：hook 会拦截 com/lx/ 类的 retransform 保护其
 * 不被外部篡改，但 LOS 自己需要 retransform 重新应用 Mixin，所以走此命令绕过 hook。
 * args[0] = Class (要触发重转换的类)
 */
static void jsni_handle_RetransformClassLOS(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1 || !g_jvmti || !g_orig_jvmti_RetransformClasses) return;

    jclass cls = (jclass)env->GetObjectArrayElement(args, 0);
    if (!cls) return;

    // 绕过 vtable hook，直接调用原始函数
    jvmtiError err = g_orig_jvmti_RetransformClasses(g_jvmti, 1, &cls);
    los_log_jvmti_class_result("RetransformClassLOS", cls, err);

    // 返回错误码作为 result（Integer）
    jclass intCls = env->FindClass("java/lang/Integer");
    if (intCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
        if (ctor) {
            jobject result = env->NewObject(intCls, ctor, (jint)err);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void jsni_handle_RetransformClassesBatch(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1 || !g_jvmti) return;
    jobjectArray classArray = (jobjectArray)env->GetObjectArrayElement(args, 0);
    if (!classArray) return;
    jsize count = env->GetArrayLength(classArray);
    std::vector<jclass> classes;
    classes.reserve(count);
    for (jsize i = 0; i < count; i++) {
        jclass cls = (jclass)env->GetObjectArrayElement(classArray, i);
        if (!cls) continue;
        jboolean modifiable = JNI_FALSE;
        if (g_jvmti->IsModifiableClass(cls, &modifiable) == JVMTI_ERROR_NONE && modifiable) {
            classes.push_back(cls);
        } else {
            env->DeleteLocalRef(cls);
        }
    }
    jvmtiError err = classes.empty() ? JVMTI_ERROR_UNMODIFIABLE_CLASS
            : (g_orig_jvmti_RetransformClasses
                ? g_orig_jvmti_RetransformClasses(g_jvmti, (jint)classes.size(), classes.data())
                : g_jvmti->RetransformClasses((jint)classes.size(), classes.data()));
    for (jclass cls : classes) {
        los_log_jvmti_class_result("RetransformClassesBatch", cls, err);
        env->DeleteLocalRef(cls);
    }
    jclass intCls = env->FindClass("java/lang/Integer");
    if (intCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
        if (ctor) {
            jobject value = env->NewObject(intCls, ctor, (jint)err);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, value);
            env->DeleteLocalRef(value);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

/**
 * RetransformClassesLOSBatch — 批量 retransform LOS 自身类（绕过 vtable hook）。
 * args[0] = Class[] (要 retransform 的类数组)
 * 一次 JVMTI 调用处理所有类，避免逐个 retransform 的自旋等待开销。
 * 返回 Integer（错误码，0 = 成功）
 */
static void jsni_handle_RetransformClassesLOSBatch(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1 || !g_jvmti || !g_orig_jvmti_RetransformClasses) return;

    jobjectArray classArray = (jobjectArray)env->GetObjectArrayElement(args, 0);
    if (!classArray) return;

    jsize count = env->GetArrayLength(classArray);
    if (count <= 0) return;

    // 收集所有 Class 引用到 C 数组
    jclass* classes = (jclass*)malloc(sizeof(jclass) * count);
    if (!classes) return;

    jsize valid = 0;
    for (jsize i = 0; i < count; i++) {
        jclass cls = (jclass)env->GetObjectArrayElement(classArray, i);
        if (cls) {
            classes[valid++] = cls;
        }
    }

    if (valid == 0) {
        free(classes);
        return;
    }

    // 一次性 retransform 所有类（绕过 vtable hook）
    jvmtiError err = g_orig_jvmti_RetransformClasses(g_jvmti, valid, classes);
    for (jsize i = 0; i < valid; i++) {
        los_log_jvmti_class_result("RetransformClassesLOSBatch", classes[i], err);
    }

    // 释放局部引用
    for (jsize i = 0; i < valid; i++) {
        env->DeleteLocalRef(classes[i]);
    }
    free(classes);

    // 返回错误码
    jclass intCls = env->FindClass("java/lang/Integer");
    if (intCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
        if (ctor) {
            jobject result = env->NewObject(intCls, ctor, (jint)err);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

/**
 * RedefineClass — 调用 JVM TI RedefineClasses 替换类定义。
 * args[0] = Class
 * args[1] = byte[] (新字节码)
 */
static void jsni_handle_RedefineClass(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 2 || !g_jvmti) return;

    jclass cls = (jclass)env->GetObjectArrayElement(args, 0);
    jbyteArray bytecode = (jbyteArray)env->GetObjectArrayElement(args, 1);
    if (!cls || !bytecode) return;

    jsize len = env->GetArrayLength(bytecode);
    jbyte* data = env->GetByteArrayElements(bytecode, nullptr);
    if (!data) return;

    jvmtiClassDefinition def;
    def.klass = cls;
    def.class_byte_count = (jint)len;
    def.class_bytes = (unsigned char*)data;

    // 用真实实现绕过 vtable hook / MinHook（依可用性依次选择）：
    // 1) g_orig_jvmti_RedefineClasses —— 安装 vtable hook 时捕获的原始指针
    // 2) g_trampoline_jvmti_RedefineClasses —— MinHook 的 trampoline（jvm.dll 真实实现）
    // 3) 从全新的未 patch 的 jvmtiEnv 里取原始指针 —— LOS 自调用 GetEnv 时 GetEnv hook
    //    会跳过 patch（is_return_address_self），因此该 env 的 vtable 仍是原始函数。
    // 4) g_jvmti->RedefineClasses —— 兜底（走 vtable，依赖 hooked 的 LOS 自身放行逻辑）
    jvmtiError err;
    JvmtiRedefineClassesFn realRedefine = nullptr;
    if (g_orig_jvmti_RedefineClasses) {
        realRedefine = g_orig_jvmti_RedefineClasses;
    } else if (g_trampoline_jvmti_RedefineClasses) {
        realRedefine = g_trampoline_jvmti_RedefineClasses;
    } else {
        jvmtiEnv* freshEnv = nullptr;
        if (g_jvm && g_jvm->GetEnv((void**)&freshEnv, JVMTI_VERSION_1_2) == JNI_OK && freshEnv) {
            jvmtiInterface_1_* iface = *(jvmtiInterface_1_**)freshEnv;
            if (iface) realRedefine = (JvmtiRedefineClassesFn)iface->RedefineClasses;
        }
    }
    if (realRedefine) {
        bool eopDisabled = false;
        if (g_eop_present && g_eop_jvmti_env) {
            eopDisabled = g_eop_jvmti_env->SetEventNotificationMode(
                    JVMTI_DISABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr) == JVMTI_ERROR_NONE;
        }
        hotreload_inc();
        err = realRedefine(g_jvmti, 1, &def);
        hotreload_dec();
        if (eopDisabled) {
            g_eop_jvmti_env->SetEventNotificationMode(
                    JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
        }
    } else {
        hotreload_inc();
        err = g_jvmti->RedefineClasses(1, &def);
        hotreload_dec();
    }
    los_log_jvmti_class_result("RedefineClass", cls, err);
    env->ReleaseByteArrayElements(bytecode, data, JNI_ABORT);

    // 返回错误码
    jclass intCls = env->FindClass("java/lang/Integer");
    if (intCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
        if (ctor) {
            jobject result = env->NewObject(intCls, ctor, (jint)err);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

/**
 * RedefineClassesBatch — 一次原子提交多个类的 Bytecode 替换。
 * 互相引用的类（如 FbItem 引用其匿名类 FbItem$1）必须同一次 RedefineClasses 调用，
 * 否则 HotSpot 会因陈旧常量池引用报 JVMTI_ERROR_INTERNAL(113)。
 * args[0] = Class[]; args[1] = byte[][]（与 args[0] 一一对应）
 */
static void jsni_handle_RedefineClassesBatch(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 2 || !g_jvmti) {
        if (g_jvmti && env && !env->ExceptionCheck()) {
            jclass intCls = env->FindClass("java/lang/Integer");
            if (intCls) {
                jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
                if (ctor) {
                    jobject result = env->NewObject(intCls, ctor, (jint)-1);
                    env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
                }
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        return;
    }

    jobjectArray classArray = (jobjectArray)env->GetObjectArrayElement(args, 0);
    jobjectArray bytesArray = (jobjectArray)env->GetObjectArrayElement(args, 1);
    if (!classArray || !bytesArray) return;

    jsize classCount = env->GetArrayLength(classArray);
    jsize bytesCount = env->GetArrayLength(bytesArray);
    if (classCount <= 0 || classCount != bytesCount) return;

    // 收集所有 (Class, byte[]) 对
    jvmtiClassDefinition* defs = (jvmtiClassDefinition*)malloc(sizeof(jvmtiClassDefinition) * classCount);
    if (!defs) return;
    jbyte** byteBuffers = (jbyte**)malloc(sizeof(jbyte*) * classCount);
    if (!byteBuffers) { free(defs); return; }

    jsize valid = 0;
    for (jsize i = 0; i < classCount; i++) {
        jclass cls = (jclass)env->GetObjectArrayElement(classArray, i);
        jbyteArray jb = (jbyteArray)env->GetObjectArrayElement(bytesArray, i);
        if (!cls || !jb) continue;
        jsize len = env->GetArrayLength(jb);
        if (len <= 0) continue;
        jbyte* data = env->GetByteArrayElements(jb, nullptr);
        if (!data) continue;
        defs[valid].klass = cls;
        defs[valid].class_byte_count = (jint)len;
        defs[valid].class_bytes = (unsigned char*)data;
        byteBuffers[valid] = data;
        valid++;
    }

    if (valid > 0) {
        // 用真实实现绕过 vtable hook / MinHook，一次原子提交所有类
        JvmtiRedefineClassesFn realRedefine = g_orig_jvmti_RedefineClasses;
        if (!realRedefine) realRedefine = g_trampoline_jvmti_RedefineClasses;
        jvmtiError err;
        hotreload_inc();
        if (realRedefine) {
            err = realRedefine(g_jvmti, valid, defs);
        } else {
            err = g_jvmti->RedefineClasses(valid, defs);
        }
        hotreload_dec();

        // 释放字节数组
        for (jsize i = 0; i < valid; i++) {
            jbyteArray jb = (jbyteArray)env->GetObjectArrayElement(bytesArray, i);
            if (jb) env->ReleaseByteArrayElements(jb, byteBuffers[i], JNI_ABORT);
            env->DeleteLocalRef((jobject)defs[i].klass);
        }

        // 返回最后一个/首个错误码（0=全部成功）
        jclass intCls = env->FindClass("java/lang/Integer");
        if (intCls && !env->ExceptionCheck()) {
            jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
            if (ctor) {
                jobject result = env->NewObject(intCls, ctor, (jint)err);
                env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
            }
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    free(byteBuffers);
    free(defs);
}

/**
 * GetClassInstances — 获取 JVM 中所有已加载的类。
 * args[0] = Class (用于创建结果数组的 Class 类型，通常传 Class.class)
 *
 * 返回 Class[] 数组。
 */
static void jsni_handle_GetClassInstances(JNIEnv* env, jobjectArray args, jint argCount) {
    if (!g_jvmti) {
        fprintf(stderr, "[LOS] GetClassInstances: g_jvmti is null\n");
        return;
    }

    jint classCount = 0;
    jclass* classes = nullptr;

    // LOS 自己调用：走 g_orig_jvmti_GetLoadedClasses 绕过 vtable hook
    // 否则会被 hooked_jvmti_GetLoadedClasses 拦截返回空列表
    jvmtiError err;
    if (g_orig_jvmti_GetLoadedClasses) {
        err = g_orig_jvmti_GetLoadedClasses(g_jvmti, &classCount, &classes);
    } else {
        err = g_jvmti->GetLoadedClasses(&classCount, &classes);
    }
    if (err != JVMTI_ERROR_NONE) {
        fprintf(stderr, "[LOS] GetClassInstances: GetLoadedClasses failed, err=%d, orig=%p\n",
                (int)err, (void*)g_orig_jvmti_GetLoadedClasses);
        return;
    }
    // 如果原始函数返回 0 个类，可能 g_orig_jvmti_GetLoadedClasses 来自被 hook 的 jvmti 环境
    // 尝试用 g_jvmti->GetLoadedClasses 直接调用作为兜底（vtable 可能未被 hook 或 hook 已失效）
    if (classCount == 0 && g_orig_jvmti_GetLoadedClasses) {
        jclass* classes2 = nullptr;
        jint classCount2 = 0;
        jvmtiError err2 = g_jvmti->GetLoadedClasses(&classCount2, &classes2);
        if (err2 == JVMTI_ERROR_NONE && classCount2 > 0) {
            classes = classes2;
            classCount = classCount2;
            fprintf(stderr, "[LOS] GetClassInstances: orig returned 0, direct call returned %d classes\n", (int)classCount);
        }
    }
    fprintf(stderr, "[LOS] GetClassInstances: GetLoadedClasses returned %d classes\n", (int)classCount);

    jclass classClass = env->FindClass("java/lang/Class");
    if (!classClass || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        g_jvmti->Deallocate((unsigned char*)classes);
        return;
    }

    jobjectArray result = env->NewObjectArray(classCount, classClass, nullptr);
    if (!result) {
        g_jvmti->Deallocate((unsigned char*)classes);
        return;
    }

    for (jint i = 0; i < classCount; i++) {
        env->SetObjectArrayElement(result, i, classes[i]);
    }

    g_jvmti->Deallocate((unsigned char*)classes);
    env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
}

/**
 * DisableWindow — 隐藏 Minecraft/GLFW 窗口。
 * 使用 FindWindow + ShowWindow(SW_HIDE)。
 */
static void jsni_handle_DisableWindow(JNIEnv* env, jobjectArray args, jint argCount) {
    // GLFW 3.x 窗口类名为 "GLFW30"
    HWND hwnd = FindWindowA("GLFW30", nullptr);
    if (hwnd) {
        ShowWindow(hwnd, SW_HIDE);
    }
}

/**
 * SetDisableWindow — 动态开关 disable-window 功能。
 * args[0] = Boolean (true=启用禁窗口, false=恢复窗口)
 *
 * 启用时：patch User32.dll 的 4 个窗口操作函数（EnableWindow/FillRect/SetWindowLongPtrW/A），
 *         阻止外部程序通过 Win32 API 创建/操纵窗口。原始字节已由 apply_return_func 保存。
 * 禁用时：恢复 User32.dll 原始字节，允许外部程序正常调用窗口 API。
 * 注意：此功能不涉及 Minecraft/GLFW 窗口本身的显示或隐藏。
 */
static void jsni_handle_SetDisableWindow(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    jclass boolCls = env->GetObjectClass(valObj);
    jmethodID boolValue = boolCls ? env->GetMethodID(boolCls, "booleanValue", "()Z") : nullptr;
    bool enable = false;
    if (boolValue) {
        enable = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
    }
    env->DeleteLocalRef(valObj);
    if (boolCls) env->DeleteLocalRef(boolCls);
    if (env->ExceptionCheck()) env->ExceptionClear();

    if (enable && !g_disableWindowEnabled) {
        // 启用：patch User32 窗口函数，阻止外部程序操纵窗口
        apply_return_func("User32.dll", "EnableWindow");
        apply_return_func("User32.dll", "FillRect");
        apply_return_func("User32.dll", "SetWindowLongPtrW");
        apply_return_func("User32.dll", "SetWindowLongPtrA");
        g_disableWindowEnabled = true;
        fprintf(stderr, "[LOS] SetDisableWindow: enabled (User32 functions patched, external window ops blocked)\n");
    } else if (!enable && g_disableWindowEnabled) {
        // 禁用：恢复 User32 原始字节，允许外部程序正常调用
        restore_return_func("User32.dll", "EnableWindow");
        restore_return_func("User32.dll", "FillRect");
        restore_return_func("User32.dll", "SetWindowLongPtrW");
        restore_return_func("User32.dll", "SetWindowLongPtrA");
        g_disableWindowEnabled = false;
        fprintf(stderr, "[LOS] SetDisableWindow: disabled (User32 functions restored, external window ops allowed)\n");
    }
}

/**
 * ReapplyMixinPro — 在 EOP ClassLoadHook 之后重新应用 LOS MixinPro 钩子。
 * 临时禁用 EOP 的 ClassFileLoadHook，然后通过 RetransformClasses
 * 触发 LOS 的 classFileLoadHook 回调，由 Java 端 loadClass() 在
 * classBeingRedefined != null 时重新注入 LOS MixinPro。
 */
/**
 * SetEOPPresent — 由 Java 端通知 native EOP 是否存在。
 * args[0] = Boolean (true=EOP存在, false=EOP不存在)
 * 比 g_eop_jvmti_env 检测更可靠（后者依赖 GetEnv hook 捕获）
 */
static void jsni_handle_SetEOPPresent(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    // valObj 是 java.lang.Boolean，调用 booleanValue() 获取值
    jclass boolCls = env->GetObjectClass(valObj);
    jmethodID boolValue = boolCls ? env->GetMethodID(boolCls, "booleanValue", "()Z") : nullptr;
    if (boolValue) {
        g_eop_present = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
    }
    env->DeleteLocalRef(valObj);
    if (boolCls) env->DeleteLocalRef(boolCls);
    if (env->ExceptionCheck()) env->ExceptionClear();
    fprintf(stderr, "[LOS] SetEOPPresent: g_eop_present=%s\n", g_eop_present ? "true" : "false");
}

/**
 * SetAttackJvmti — 由 Java 端控制 attack-jvmti 开关。
 * args[0] = Boolean (true 启用拦截，false 放行)
 * 返回 Boolean.TRUE 表示成功。
 */
static void jsni_handle_SetAttackJvmti(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    bool newVal = false;
    jclass boolCls = env->GetObjectClass(valObj);
    jmethodID boolValue = boolCls ? env->GetMethodID(boolCls, "booleanValue", "()Z") : nullptr;
    if (boolValue) {
        newVal = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
    }
    env->DeleteLocalRef(valObj);
    if (boolCls) env->DeleteLocalRef(boolCls);
    if (env->ExceptionCheck()) env->ExceptionClear();

    g_attackJvmtiEnabled = newVal;
    fprintf(stderr, "[LOS] SetAttackJvmti: g_attackJvmtiEnabled=%s\n", g_attackJvmtiEnabled ? "true" : "false");

    // 返回 Boolean.TRUE
    jclass boolRetCls = env->FindClass("java/lang/Boolean");
    if (boolRetCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(boolRetCls, "<init>", "(Z)V");
        if (ctor) {
            jobject result = env->NewObject(boolRetCls, ctor, JNI_TRUE);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
            env->DeleteLocalRef(result);
        }
        env->DeleteLocalRef(boolRetCls);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// ============================================================================
//  反反射 / 反 Unsafe — Unsafe native 方法替换
// ============================================================================

// 保存原始 Unsafe native 方法指针（用于 LOS 自己的调用绕过）
// Forward declarations — 实际定义在后面
static bool check_reflect_caller_trusted(JNIEnv* env, int skipFrames);
static jboolean JNICALL reflect_impl_$$los_check_reflect(JNIEnv* env, jclass cls);

// ============================================================================
//  AntiMethodHandle — hook java.lang.invoke.MethodHandleNatives 的 native 方法
// ============================================================================
// 敌方绕过反射/Unsafe 拦截时，会改用 java.lang.invoke.MethodHandle / VarHandle
// （通过 MethodHandles.Lookup.find* 或 IMPL_LOOKUP 获取句柄后 invoke/get/set）。
//
// 注意：JDK 17 中 linkCallSite / linkMethodHandleConstant 是【非 native】Java 方法
// （内部才调 native），RegisterNatives 无法替换它们——必须 hook 真正 native 的：
//   resolve  — MethodHandles.Lookup.findStatic/findVirtual/findGetter 等每次解析方法都走它
//   expand   — MemberName 展开（find* 内部也走）
// 这两个是 MethodHandle 方法/字段解析的核心 native 入口，KDY 等敌方每次
// MethodHandles.Lookup.find* 攻击都会经过 resolve。

typedef jobject (*MHN_resolve_fn)(JNIEnv*, jclass, jobject, jclass, jint, jboolean);
typedef void (*MHN_expand_fn)(JNIEnv*, jclass, jobject);
static MHN_resolve_fn g_orig_MHN_resolve = nullptr;
static MHN_expand_fn g_orig_MHN_expand = nullptr;

// ============================================================================
//  AntiMethodHandle — JVMTI SetBreakpoint 方案
// ============================================================================
// JDK 17 对平台 native 方法（java.base 内部类的 native）的 RegisterNatives 是"假成功"：
// 返回 JNI_OK 但实际修改的是另一个 Method*，导致 find_native_function_offset 失败、
// 原始指针无法保存，且替换后 resolve 返回 null 崩溃。RegisterNatives 路径不可行。
//
// 改用 JVMTI SetBreakpoint 在 MemberName$Factory.resolve（纯 Java 方法，JDK 内部类，
// 无 native 保护、无"原始指针"问题）入口设断点。每次调用触发 Breakpoint 回调：
//   - 放行：不抛异常，断点后正常继续（天然无副作用）
//   - 拦截：回调里 ThrowNew(SecurityException)，JVM 在断点处抛出
// 回调在 JNI_OnLoad 时随 ClassFileLoadHook 一起注册（避免覆盖回调表）。
static jmethodID g_factoryResolveMid = nullptr;
// 当前生效的拦截事件模式：0=未启用, 1=Breakpoint, 2=MethodEntry
static volatile int g_methodHandleHookMode = 0;

static void JNICALL los_breakpoint_callback(jvmtiEnv* jvmti, JNIEnv* env, jthread thread,
                                            jmethodID method, jlocation location) {
    if (!g_antiMethodHandleEnabled || !g_factoryResolveMid) return;
    if (method != g_factoryResolveMid) return;
    if (!check_reflect_caller_trusted(env, 1)) {
        fprintf(stderr, "[LOS] AntiMethodHandle: BLOCKED MethodHandle resolve (breakpoint)\n");
        jclass sec = env->FindClass("java/lang/SecurityException");
        if (sec) {
            env->ThrowNew(sec, "blocked by LOS AntiMethodHandle");
            env->DeleteLocalRef(sec);
        }
    }
}

// MethodEntry 回调：全局事件，回调内按 jmethodID 过滤，仅在 resolve 上做栈检查。
// 与 Breakpoint 回调逻辑一致（事件触发时 resolve 已是栈顶 Java 帧，skipFrames=1 定位其调用者）。
static void JNICALL los_method_entry_callback(jvmtiEnv* jvmti, JNIEnv* env, jthread thread,
                                              jmethodID method) {
    if (!g_antiMethodHandleEnabled || !g_factoryResolveMid) return;
    if (method != g_factoryResolveMid) return;
    if (!check_reflect_caller_trusted(env, 1)) {
        fprintf(stderr, "[LOS] AntiMethodHandle: BLOCKED MethodHandle resolve (method-entry)\n");
        jclass sec = env->FindClass("java/lang/SecurityException");
        if (sec) {
            env->ThrowNew(sec, "blocked by LOS AntiMethodHandle");
            env->DeleteLocalRef(sec);
        }
    }
}

// get_jvm_code_range / find_native_function_offset / read_native_function /
// find_static_native_function_offset 已被移除——这些只被旧 register_unsafe_hooks
// （#if 0 保留）引用，但在 JDK17 的 sun.misc.Unsafe 全 Java 委托方法上无效。

/**
 * 通过 RegisterNatives + MinHook inline hook 双重替换 Unsafe 的 native 方法。
 * 1. 找到 _native_function 偏移
 * 2. 保存所有方法的原始函数指针
 * 3. RegisterNatives 替换（对解释模式有效）
 * 4. MinHook inline hook 原始函数地址（对 JNI 调用有效，且 RegisterNatives 被恢复后仍有效）
 */
static bool register_unsafe_hooks(JNIEnv* env) {
    // Zulu 17 (JDK 9+) 的 sun.misc.Unsafe.getObject/putObject/objectFieldOffset 等
    // 已全部改为【普通 Java 方法】（内部委托 jdk.internal.misc.Unsafe），不再是 native。
    // native 层 RegisterNatives/MinHook 对非 native 方法无从下手：
    //   - find_native_function_offset 找不到 _native_function（方法根本没有 native 函数）
    //   - RegisterNatives 重注册平台方法被 JDK17 保护，且替换毫无意义（只刷 warning）
    // 反 Unsafe 的拦截由 Java 层 AntiUnsafe-Java 负责：重定义 sun.misc.Unsafe 类，
    // 在 get/put/objectFieldOffset/getUnsafe 等入口注入首业务帧黑名单检查
    // （com.kdy./kakiku.pig2mod. 调用 → SecurityException）。此处不做无效的 native 注册。
    fprintf(stderr, "[LOS] AntiUnsafe: sun.misc.Unsafe 均为 Java 委托方法，"
                    "native hook 无效，由 Java 层 AntiUnsafe-Java 覆盖\n");
    return true;
#if 0  // 旧实现保留参考：对 JDK9+ 的 Java 委托方法完全无效（假成功+刷 warning）
    jclass unsafeClass = env->FindClass("sun/misc/Unsafe");
    if (!unsafeClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        fprintf(stderr, "[LOS] AntiUnsafe: sun/misc/Unsafe not found\n");
        return false;
    }

    // 获取 jvm.dll 代码段范围
    uintptr_t jvmBase, jvmEnd;
    if (!get_jvm_code_range(&jvmBase, &jvmEnd)) {
        fprintf(stderr, "[LOS] AntiUnsafe: cannot get jvm.dll range\n");
        env->DeleteLocalRef(unsafeClass);
        return false;
    }

    // 方法列表
    struct MethodEntry {
        const char* name;
        const char* sig;
        void* hookFn;
        void** origPtr;
    };
    MethodEntry methods[] = {
        {"getObject",        "(Ljava/lang/Object;J)Ljava/lang/Object;", (void*)hooked_Unsafe_getObject,  (void**)&g_orig_Unsafe_getObject},
        {"putObject",        "(Ljava/lang/Object;JLjava/lang/Object;)V", (void*)hooked_Unsafe_putObject,  (void**)&g_orig_Unsafe_putObject},
        {"getLong",          "(Ljava/lang/Object;J)J",                   (void*)hooked_Unsafe_getLong,    (void**)&g_orig_Unsafe_getLong},
        {"putLong",          "(Ljava/lang/Object;JJ)V",                  (void*)hooked_Unsafe_putLong,    (void**)&g_orig_Unsafe_putLong},
        {"getInt",           "(Ljava/lang/Object;J)I",                   (void*)hooked_Unsafe_getInt,     (void**)&g_orig_Unsafe_getInt},
        {"putInt",           "(Ljava/lang/Object;JI)V",                  (void*)hooked_Unsafe_putInt,     (void**)&g_orig_Unsafe_putInt},
        {"getBoolean",       "(Ljava/lang/Object;J)Z",                   (void*)hooked_Unsafe_getBoolean, (void**)&g_orig_Unsafe_getBoolean},
        {"putBoolean",       "(Ljava/lang/Object;JZ)V",                  (void*)hooked_Unsafe_putBoolean, (void**)&g_orig_Unsafe_putBoolean},
        {"objectFieldOffset","(Ljava/lang/reflect/Field;)J",            (void*)hooked_Unsafe_objectFieldOffset, (void**)&g_orig_Unsafe_objectFieldOffset},
    };
    int count = sizeof(methods) / sizeof(methods[0]);

    // 1. 用第一个方法找到 _native_function 偏移（同时 RegisterNatives 替换第一个方法）
    uintptr_t firstOrigFn = 0;
    int nfOffset = find_native_function_offset(env, unsafeClass,
        methods[0].name, methods[0].sig, methods[0].hookFn,
        jvmBase, jvmEnd, &firstOrigFn);

    if (nfOffset < 0) {
        fprintf(stderr, "[LOS] AntiUnsafe: cannot find _native_function offset, using RegisterNatives only\n");
        // 退回 RegisterNatives 方式（不保存原始指针，不 inline hook）
        JNINativeMethod nm[9];
        for (int i = 0; i < count; i++) {
            nm[i].name = (char*)methods[i].name;
            nm[i].signature = (char*)methods[i].sig;
            nm[i].fnPtr = methods[i].hookFn;
        }
        env->RegisterNatives(unsafeClass, nm, count);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(unsafeClass);
        return false;
    }

    // 保存第一个方法的原始函数指针
    *methods[0].origPtr = (void*)firstOrigFn;
    fprintf(stderr, "[LOS] AntiUnsafe: _native_function offset = 0x%x, first orig fn = 0x%llx\n",
            nfOffset, (unsigned long long)firstOrigFn);

    // 2. 用偏移读取其他方法的原始函数指针，然后 RegisterNatives 替换
    for (int i = 1; i < count; i++) {
        jmethodID mid = env->GetMethodID(unsafeClass, methods[i].name, methods[i].sig);
        if (mid) {
            uintptr_t origFn = read_native_function(mid, nfOffset);
            *methods[i].origPtr = (void*)origFn;
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    // 3. RegisterNatives 替换所有方法（第一个已经替换了，这里替换剩余的）
    for (int i = 1; i < count; i++) {
        JNINativeMethod m = {(char*)methods[i].name, (char*)methods[i].sig, methods[i].hookFn};
        env->RegisterNatives(unsafeClass, &m, 1);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    fprintf(stderr, "[LOS] AntiUnsafe: RegisterNatives replaced %d methods\n", count);

    // 4. MinHook inline hook 原始函数地址（双重保护）
    // inline hook 直接修改原始函数的机器码，即使 RegisterNatives 被恢复也仍然有效
    if (MH_Initialize() != MH_OK && MH_Initialize() != MH_ERROR_ALREADY_INITIALIZED) {
        fprintf(stderr, "[LOS] AntiUnsafe: MH_Initialize failed\n");
    } else {
        int hooked = 0;
        for (int i = 0; i < count; i++) {
            if (*methods[i].origPtr) {
                // inline hook 原始函数地址
                void* trampoline = nullptr;
                if (MH_CreateHook((LPVOID)*methods[i].origPtr, methods[i].hookFn, &trampoline) == MH_OK) {
                    if (MH_EnableHook((LPVOID)*methods[i].origPtr) == MH_OK) {
                        hooked++;
                        // trampoline 是调用原始函数的入口，更新 origPtr 为 trampoline
                        *methods[i].origPtr = trampoline;
                    }
                }
            }
        }
        fprintf(stderr, "[LOS] AntiUnsafe: inline hooked %d/%d native functions\n", hooked, count);
    }

    env->DeleteLocalRef(unsafeClass);
    return true;
#endif  // 旧 register_unsafe_hooks 实现（对 JDK9+ Java 委托方法无效）
}

/**
 * jdk.internal.misc.Unsafe 的 get/put 为 native + @IntrinsicCandidate，
 * C2 会将其内联成直接内存指令，native hook 无法覆盖内联路径；
 * RegisterNatives 重注册平台 native 方法在 JDK17 被保护（warning+失效）。
 * 敌方拿实例/偏移的入口已由 Java 层 AntiReflect-Java（Field.get）+ AntiUnsafe-Java
 * （offset/get/put）拦截，此处不再做无效注册。
 */
static bool register_jdk_internal_unsafe_hooks(JNIEnv* env) {
    fprintf(stderr, "[LOS] AntiUnsafe: jdk.internal.misc.Unsafe 为 intrinsic native，"
                    "RegisterNatives 受平台保护不可用，由 Java 层防线覆盖\n");
    return true;
#if 0  // 旧实现保留参考（intrinsic native 无法 native hook）
    jclass unsafeClass = env->FindClass("jdk/internal/misc/Unsafe");
    if (!unsafeClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        fprintf(stderr, "[LOS] AntiUnsafe: jdk/internal/misc/Unsafe not found\n");
        return false;
    }

    // jdk.internal.misc.Unsafe 的 native 方法签名与 sun.misc.Unsafe 基本一致
    // 但 objectFieldOffset 在 jdk.internal.misc.Unsafe 中不存在（它用 fields 的直接偏移）
    JNINativeMethod methods[] = {
        {(char*)"getObject",       (char*)"(Ljava/lang/Object;J)Ljava/lang/Object;", (void*)hooked_Unsafe_getObject},
        {(char*)"putObject",       (char*)"(Ljava/lang/Object;JLjava/lang/Object;)V", (void*)hooked_Unsafe_putObject},
        {(char*)"getLong",         (char*)"(Ljava/lang/Object;J)J",                   (void*)hooked_Unsafe_getLong},
        {(char*)"putLong",         (char*)"(Ljava/lang/Object;JJ)V",                  (void*)hooked_Unsafe_putLong},
        {(char*)"getInt",          (char*)"(Ljava/lang/Object;J)I",                   (void*)hooked_Unsafe_getInt},
        {(char*)"putInt",          (char*)"(Ljava/lang/Object;JI)V",                  (void*)hooked_Unsafe_putInt},
        {(char*)"getBoolean",      (char*)"(Ljava/lang/Object;J)Z",                   (void*)hooked_Unsafe_getBoolean},
        {(char*)"putBoolean",      (char*)"(Ljava/lang/Object;JZ)V",                  (void*)hooked_Unsafe_putBoolean},
    };
    jint count = sizeof(methods) / sizeof(methods[0]);

    jint result = env->RegisterNatives(unsafeClass, methods, count);
    if (result != JNI_OK) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        fprintf(stderr, "[LOS] AntiUnsafe: RegisterNatives failed for jdk.internal.misc.Unsafe\n");
        env->DeleteLocalRef(unsafeClass);
        return false;
    }

    fprintf(stderr, "[LOS] AntiUnsafe: hooked %d jdk.internal.misc.Unsafe native methods\n", count);
    env->DeleteLocalRef(unsafeClass);
    return true;
#endif  // 旧 register_jdk_internal_unsafe_hooks 实现（intrinsic native 无法 native hook）
}

/**
 * AntiMethodHandle — 拦截 MethodHandles.Lookup.find* 的方法解析入口。
 *
 * MethodHandles.Lookup.findStatic/findVirtual/findGetter 等最终都调用
 * MemberName$Factory.resolve（纯 Java 方法，JDK 内部类）。在其入口设事件钩子：
 *   - 每次 find* 攻击触发事件回调，检查调用栈（复用反射白名单）
 *   - 敌方 → ThrowNew(SecurityException)；放行 → 正常继续
 *
 * 事件方案（按能力可用性回退）：
 *   A. JVMTI SetBreakpoint（需 can_generate_breakpoint_events）— 精确到方法，无全局开销
 *   B. JVMTI MethodEntry（需 can_generate_method_entry_events）— 全局事件，
 *      回调内按 jmethodID 过滤，仅在 resolve 上做栈检查
 *
 * 不碰 MethodHandleNatives.resolve 的 native（JDK 17 平台 native RegisterNatives 假成功，
 * 会导致崩溃），因此无需原始函数指针、无 find offset 问题。
 */

// 重新注册完整回调表（ClassFileLoadHook + Breakpoint + MethodEntry），
// 保证 register_methodhandle_hooks 无论走哪个事件方案，对应回调都已就位。
static void JNICALL classFileLoadHook(jvmtiEnv* jvmti, JNIEnv* jni,
    jclass classBeingRedefined, jobject loader, const char* name,
    jobject protectionDomain, jint classDataLen, const unsigned char* classData,
    jint* newClassDataLen, unsigned char** newClassData);

static bool ensure_anti_methodhandle_callbacks(jvmtiEnv* jvmti) {
    if (!jvmti) return false;
    jvmtiEventCallbacks callbacks = {0};
    callbacks.ClassFileLoadHook = &classFileLoadHook;
    callbacks.Breakpoint = &los_breakpoint_callback;
    callbacks.MethodEntry = &los_method_entry_callback;
    jvmtiError err = jvmti->SetEventCallbacks(&callbacks, (jint)sizeof(callbacks));
    if (err != JVMTI_ERROR_NONE) {
        fprintf(stderr, "[LOS] AntiMethodHandle: SetEventCallbacks failed (%d)\n", (int)err);
        return false;
    }
    return true;
}

static bool register_methodhandle_hooks(JNIEnv* env) {
    if (!g_jvmti) {
        fprintf(stderr, "[LOS] AntiMethodHandle: JVMTI not available\n");
        return false;
    }

    // 能力已在 JNI_OnLoad 一次性授予（含 breakpoint + method_entry）。
    // 这里用 GetCapabilities 核对，不再重复 AddCapabilities：
    // JDK17 对"已添加过的能力"再次 AddCapabilities 会返回 NOT_AVAILABLE=98。
    jvmtiCapabilities capInfo = {0};
    g_jvmti->GetCapabilities(&capInfo);
    fprintf(stderr, "[LOS] AntiMethodHandle: caps retransform=%d breakpoint=%d methodEntry=%d\n",
            (int)capInfo.can_retransform_classes,
            (int)capInfo.can_generate_breakpoint_events,
            (int)capInfo.can_generate_method_entry_events);

    jclass factory = env->FindClass("java/lang/invoke/MemberName$Factory");
    if (!factory) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        fprintf(stderr, "[LOS] AntiMethodHandle: MemberName$Factory not found\n");
        return false;
    }
    g_factoryResolveMid = env->GetMethodID(factory, "resolve",
        "(BLjava/lang/invoke/MemberName;Ljava/lang/Class;IZ)Ljava/lang/invoke/MemberName;");
    env->DeleteLocalRef(factory);
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (!g_factoryResolveMid) {
        fprintf(stderr, "[LOS] AntiMethodHandle: resolve jmethodID not found\n");
        return false;
    }

    // ---- 方案 A：Breakpoint（能力已授予则直接设断点）----
    if (capInfo.can_generate_breakpoint_events) {
        if (ensure_anti_methodhandle_callbacks(g_jvmti)) {
            // 启用 Breakpoint 事件（优先用原始指针绕过 vtable hook；无原始指针则直接调用）
            jvmtiError notifErr = JVMTI_ERROR_NONE;
            if (g_orig_jvmti_SetEventNotificationMode) {
                notifErr = g_orig_jvmti_SetEventNotificationMode(g_jvmti, JVMTI_ENABLE, JVMTI_EVENT_BREAKPOINT, nullptr);
            } else {
                notifErr = g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_BREAKPOINT, nullptr);
            }
            if (notifErr != JVMTI_ERROR_NONE) {
                fprintf(stderr, "[LOS] AntiMethodHandle: enable breakpoint event failed (%d)\n", (int)notifErr);
            }
            // 在 resolve 方法入口（location=0）设断点
            jvmtiError bpErr = g_jvmti->SetBreakpoint(g_factoryResolveMid, 0);
            if (bpErr == JVMTI_ERROR_NONE) {
                g_methodHandleHookMode = 1;
                fprintf(stderr, "[LOS] AntiMethodHandle: SetBreakpoint on MemberName$Factory.resolve OK\n");
                return true;
            }
            fprintf(stderr, "[LOS] AntiMethodHandle: SetBreakpoint failed (%d), falling back to MethodEntry\n", (int)bpErr);
        }
    } else {
        fprintf(stderr, "[LOS] AntiMethodHandle: breakpoint cap NOT granted, falling back to MethodEntry\n");
    }

    // ---- 方案 B：MethodEntry 全局事件 + jmethodID 过滤 ----
    if (!capInfo.can_generate_method_entry_events) {
        fprintf(stderr, "[LOS] AntiMethodHandle: method_entry cap NOT granted, FAILED\n");
        return false;
    }
    if (!ensure_anti_methodhandle_callbacks(g_jvmti)) return false;

    jvmtiError notifErr = JVMTI_ERROR_NONE;
    if (g_orig_jvmti_SetEventNotificationMode) {
        notifErr = g_orig_jvmti_SetEventNotificationMode(g_jvmti, JVMTI_ENABLE, JVMTI_EVENT_METHOD_ENTRY, nullptr);
    } else {
        notifErr = g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_METHOD_ENTRY, nullptr);
    }
    if (notifErr != JVMTI_ERROR_NONE) {
        fprintf(stderr, "[LOS] AntiMethodHandle: enable method-entry event failed (%d)\n", (int)notifErr);
        return false;
    }

    g_methodHandleHookMode = 2;
    fprintf(stderr, "[LOS] AntiMethodHandle: MethodEntry hook on MemberName$Factory.resolve OK\n");
    return true;
}

/**
 * 注册 $$los_check_reflect 到 Field/Method 类。
 */
static bool register_reflect_check_natives(JNIEnv* env) {
    if (!g_antiReflectEnabled) return false;

    JNINativeMethod method = {
        (char*)"$$los_check_reflect",
        (char*)"()Z",
        (void*)reflect_impl_$$los_check_reflect
    };

    bool anyRegistered = false;

    // 注册到 Field
    jclass fieldClass = env->FindClass("java/lang/reflect/Field");
    if (fieldClass) {
        // 需要先确保 Field 类有 $$los_check_reflect native 方法声明
        // 这通过 ASM 字节码注入完成（TransformService.transformFieldASM）
        // 如果 ASM 注入未完成，RegisterNatives 会失败
        jint result = env->RegisterNatives(fieldClass, &method, 1);
        if (result == JNI_OK) {
            anyRegistered = true;
            fprintf(stderr, "[LOS] AntiReflect: $$los_check_reflect registered to Field\n");
        } else {
            if (env->ExceptionCheck()) env->ExceptionClear();
            // Field 可能尚未被 ASM 转换（$$los_check_reflect 方法声明不存在）
            // RetransformClasses 后会重试
        }
        env->DeleteLocalRef(fieldClass);
    } else {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    // 注册到 Method
    jclass methodClass = env->FindClass("java/lang/reflect/Method");
    if (methodClass) {
        jint result = env->RegisterNatives(methodClass, &method, 1);
        if (result == JNI_OK) {
            anyRegistered = true;
            fprintf(stderr, "[LOS] AntiReflect: $$los_check_reflect registered to Method\n");
        } else {
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        env->DeleteLocalRef(methodClass);
    } else {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    return anyRegistered;
}

/**
 * 触发 Field/Method 的 RetransformClasses，让 ClassFileLoadHook 注入 $$los_check_reflect。
 */
static bool trigger_reflect_retransform(JNIEnv* env) {
    if (!g_jvmti) {
        fprintf(stderr, "[LOS] AntiReflect: g_jvmti not available, skip retransform\n");
        return false;
    }

    bool anyRetransformed = false;

    // Field
    jclass fieldClass = env->FindClass("java/lang/reflect/Field");
    if (fieldClass) {
        jvmtiError err = g_jvmti->RetransformClasses(1, &fieldClass);
        if (err == JVMTI_ERROR_NONE) {
            anyRetransformed = true;
            fprintf(stderr, "[LOS] AntiReflect: Field retransform triggered\n");
        } else {
            fprintf(stderr, "[LOS] AntiReflect: Field retransform failed: %d\n", err);
        }
        env->DeleteLocalRef(fieldClass);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();

    // Method
    jclass methodClass = env->FindClass("java/lang/reflect/Method");
    if (methodClass) {
        jvmtiError err = g_jvmti->RetransformClasses(1, &methodClass);
        if (err == JVMTI_ERROR_NONE) {
            anyRetransformed = true;
            fprintf(stderr, "[LOS] AntiReflect: Method retransform triggered\n");
        } else {
            fprintf(stderr, "[LOS] AntiReflect: Method retransform failed: %d\n", err);
        }
        env->DeleteLocalRef(methodClass);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();

    return anyRetransformed;
}

static void jsni_handle_SetAntiReflect(JNIEnv* env, jobjectArray args, jint argCount) {
    bool newVal = false;
    if (argCount >= 1 && args) {
        jobject valObj = env->GetObjectArrayElement(args, 0);
        jclass boolCls = env->FindClass("java/lang/Boolean");
        if (boolCls && valObj && env->IsInstanceOf(valObj, boolCls)) {
            jmethodID boolValue = env->GetMethodID(boolCls, "booleanValue", "()Z");
            if (boolValue) {
                newVal = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
            }
        }
        if (valObj) env->DeleteLocalRef(valObj);
        if (boolCls) env->DeleteLocalRef(boolCls);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    g_antiReflectEnabled = newVal;
    fprintf(stderr, "[LOS] SetAntiReflect: g_antiReflectEnabled=%s\n", g_antiReflectEnabled ? "true" : "false");

    // 注：RetransformClasses 不允许添加新方法（JVMTI_ERROR_UNSUPPORTED_REDEFINITION_METHOD_ADDED=63），
    // 因此不再通过 ASM + RetransformClasses 在 Field/Method 类中添加 $$los_check_reflect native 方法。
    // 反反射改由以下机制覆盖：
    //   - Field 反射：由反 Unsafe hook 覆盖（Field.get*/set* → Unsafe.getObject/putObject → hooked_Unsafe_getObject 检查调用栈）
    //   - Method.invoke：由 Unsafe hook 间接覆盖（MethodAccessor 最终也通过 Unsafe 访问字段）
    // 调用栈白名单检查在 hooked_Unsafe_* 函数中执行。

    // 返回 Boolean.TRUE
    jclass boolRetCls = env->FindClass("java/lang/Boolean");
    if (boolRetCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(boolRetCls, "<init>", "(Z)V");
        if (ctor) {
            jobject result = env->NewObject(boolRetCls, ctor, JNI_TRUE);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
            env->DeleteLocalRef(result);
        }
        env->DeleteLocalRef(boolRetCls);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void jsni_handle_SetAntiUnsafe(JNIEnv* env, jobjectArray args, jint argCount) {
    bool newVal = false;
    if (argCount >= 1 && args) {
        jobject valObj = env->GetObjectArrayElement(args, 0);
        jclass boolCls = env->FindClass("java/lang/Boolean");
        if (boolCls && valObj && env->IsInstanceOf(valObj, boolCls)) {
            jmethodID boolValue = env->GetMethodID(boolCls, "booleanValue", "()Z");
            if (boolValue) {
                newVal = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
            }
        }
        if (valObj) env->DeleteLocalRef(valObj);
        if (boolCls) env->DeleteLocalRef(boolCls);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    g_antiUnsafeEnabled = newVal;
    fprintf(stderr, "[LOS] SetAntiUnsafe: g_antiUnsafeEnabled=%s\n", g_antiUnsafeEnabled ? "true" : "false");

    if (newVal) {
        // 1. hook sun.misc.Unsafe（RegisterNatives + inline hook 双重保护）
        register_unsafe_hooks(env);
        // 2. hook jdk.internal.misc.Unsafe（JDK 9+ 底层 Unsafe）
        register_jdk_internal_unsafe_hooks(env);
    }

    // 返回 Boolean.TRUE
    jclass boolRetCls = env->FindClass("java/lang/Boolean");
    if (boolRetCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(boolRetCls, "<init>", "(Z)V");
        if (ctor) {
            jobject result = env->NewObject(boolRetCls, ctor, JNI_TRUE);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
            env->DeleteLocalRef(result);
        }
        env->DeleteLocalRef(boolRetCls);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void jsni_handle_SetAntiExec(JNIEnv* env, jobjectArray args, jint argCount) {
    bool newVal = false;
    if (argCount >= 1 && args) {
        jobject valObj = env->GetObjectArrayElement(args, 0);
        jclass boolCls = env->FindClass("java/lang/Boolean");
        if (boolCls && valObj && env->IsInstanceOf(valObj, boolCls)) {
            jmethodID boolValue = env->GetMethodID(boolCls, "booleanValue", "()Z");
            if (boolValue) {
                newVal = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
            }
        }
        if (valObj) env->DeleteLocalRef(valObj);
        if (boolCls) env->DeleteLocalRef(boolCls);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    g_antiExecEnabled = newVal;
    fprintf(stderr, "[LOS] SetAntiExec: g_antiExecEnabled=%s\n", g_antiExecEnabled ? "true" : "false");

    if (newVal) {
        install_native_exec_guard();
    }

    // 返回 Boolean.TRUE
    jclass boolRetCls = env->FindClass("java/lang/Boolean");
    if (boolRetCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(boolRetCls, "<init>", "(Z)V");
        if (ctor) {
            jobject result = env->NewObject(boolRetCls, ctor, JNI_TRUE);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
            env->DeleteLocalRef(result);
        }
        env->DeleteLocalRef(boolRetCls);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void jsni_handle_SetAntiMethodHandle(JNIEnv* env, jobjectArray args, jint argCount) {
    bool newVal = false;
    if (argCount >= 1 && args) {
        jobject valObj = env->GetObjectArrayElement(args, 0);
        jclass boolCls = env->FindClass("java/lang/Boolean");
        if (boolCls && valObj && env->IsInstanceOf(valObj, boolCls)) {
            jmethodID boolValue = env->GetMethodID(boolCls, "booleanValue", "()Z");
            if (boolValue) {
                newVal = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
            }
        }
        if (valObj) env->DeleteLocalRef(valObj);
        if (boolCls) env->DeleteLocalRef(boolCls);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    g_antiMethodHandleEnabled = newVal;
    fprintf(stderr, "[LOS] SetAntiMethodHandle: g_antiMethodHandleEnabled=%s\n",
            g_antiMethodHandleEnabled ? "true" : "false");

    if (newVal) {
        // hook java.lang.invoke.MethodHandleNatives 的 linkCallSite / linkMethodHandleConstant
        register_methodhandle_hooks(env);
    }

    // 返回 Boolean.TRUE
    jclass boolRetCls = env->FindClass("java/lang/Boolean");
    if (boolRetCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(boolRetCls, "<init>", "(Z)V");
        if (ctor) {
            jobject result = env->NewObject(boolRetCls, ctor, JNI_TRUE);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, result);
            env->DeleteLocalRef(result);
        }
        env->DeleteLocalRef(boolRetCls);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// ==================== KlassPtr 硬件断点守护（DR0 写监视） ====================

// KlassPtr 轮询守护（ProtectKlassPtr/check_protected_klass）已整体移除。
// KlassWatch（DR0 写监视）不再布防，g_klassWatchEnabled 恒为 false，
// 此存根仅为 VEH 休眠回写路径保留编译兼容。
static UINT64 compute_expected_klass64() {
    return 0;
}

// DR7 配置：L0+L1 双槽，RW=01（仅写触发），LEN=11（监视 4 字节）
// DR0=oop+8、DR1=oop+12：合计覆盖 klass 字段全部 8 字节 ——
//   压缩 oop：klass 只写 4 字节（命中 DR0）；非压缩 oop：8 字节写（DR0/DR1 必中其一）。
// 旧实现只监视 4 字节且读写全部按 int：非压缩 oop 环境（大堆 / -XX:-UseCompressedOops）
// 下 8 字节指针写会命中 DR1 之外的字节、轮询比较也拿错值 → 守护整体失效。
// bit10 (0x400) 是 SDM 规定的保留位 must-be-1 —— 部分实现写 0 会导致断点静默不触发
// （#DB=0 疑似根因之一；Windows 调试器设 DR 时均带上该位）
#define LOS_DR7_WRITE4_SINGLE ((DWORD64)0x1 | (DWORD64)0x400 \
        | ((DWORD64)0x1 << 16) | ((DWORD64)0x3 << 18))
#define LOS_DR7_WRITE8_DUAL ((DWORD64)0x1 | (DWORD64)0x4 | (DWORD64)0x400 \
        | ((DWORD64)0x1 << 16) | ((DWORD64)0x1 << 20) \
        | ((DWORD64)0x3 << 18) | ((DWORD64)0x3 << 22))
// DR2 监视 jvm.dll RedefineClasses MinHook 首 4 字节（L2=bit4, RW2=01 写, LEN2=11 4字节）
#define LOS_DR7_HOOK_BITS ((DWORD64)0x10 | ((DWORD64)0x1 << 24) | ((DWORD64)0x3 << 26))

static UINT64 read_klass_value(void* oop) {
    return g_compressedKlass
            ? (UINT64)*(volatile UINT32*)((char*)oop + 8)
            : *(volatile UINT64*)((char*)oop + 8);
}

static void write_klass_value(void* address, UINT64 value) {
    DWORD oldProtect;
    SIZE_T size = g_compressedKlass ? 4 : 8;
    VirtualProtect(address, size, PAGE_READWRITE, &oldProtect);
    if (g_compressedKlass) {
        *(volatile UINT32*)address = (UINT32)value;
    } else {
        *(volatile UINT64*)address = value;
    }
    VirtualProtect(address, size, oldProtect, &oldProtect);
}

// 恢复 jvm.dll RedefineClasses MinHook 的跳转字节（EOP 拆 hook 后由 VEH 立即写回）
static void restore_hook_bytes() {
    if (!g_hookWatchEnabled || !g_hookWatchAddr) return;
    DWORD old;
    if (VirtualProtect((void*)g_hookWatchAddr, 16, PAGE_EXECUTE_READWRITE, &old)) {
        std::memcpy((void*)g_hookWatchAddr, g_hookWatchBytes, 16);
        VirtualProtect((void*)g_hookWatchAddr, 16, old, &old);
        FlushInstructionCache(GetCurrentProcess(), (void*)g_hookWatchAddr, 16);
        InterlockedIncrement(&g_hookWatchRestoreCount);
    }
}

// 判断 DR0/DR1 当前指向的地址是否仍是受保护对象的 klass 字段。
// GC 搬家后对象地址变化，旧地址内存可能被 JVM 重新分配 → 那种写入是合法的，不能当敌方处理。
static bool klass_watch_addr_is_current(CONTEXT* ctx) {
    if (!g_protectedPlayerRef || !ctx) return false;
    void* oop = *(void**)g_protectedPlayerRef;
    return oop && ((uintptr_t)oop + 8 == ctx->Dr0)
            && (g_compressedKlass || (uintptr_t)oop + 12 == ctx->Dr1);
}

/**
 * VEH — 硬件断点核心处理（第一优先级，先于 JVM 的 SEH/VEH）。
 *
 * 铁律：守护启用期间，EXCEPTION_SINGLE_STEP 一律由本 VEH 认领（绝不 CONTINUE_SEARCH）。
 * 进程内不存在合法的单步/调试寄存器第二用户；JVM 收到未处理单步异常会直接 hs_err fatal
 * （实测：SS 经 Unsafe.putIntVolatile 写 klass，B0 trap 泄漏 → jvm.dll fatal）。
 * 宁可吞掉可疑异常，绝不外漏。
 *
 * "写入后立即恢复"流程（无需指令长度解码，对任意写入指令通用）：
 *   1) 敌方写入指令触发 DR0（Dr6.B0=1）：暂拆 L0 + 置 TF，放行该指令执行
 *   2) 指令执行完毕触发单步异常（Dr6.BS=1）：写回期望 klass，重臂断点
 */
static LONG CALLBACK klass_watch_veh(PEXCEPTION_POINTERS ep) {
    if (!g_klassWatchEnabled && !g_hookWatchEnabled) return EXCEPTION_CONTINUE_SEARCH;
    if (ep->ExceptionRecord->ExceptionCode != EXCEPTION_SINGLE_STEP) return EXCEPTION_CONTINUE_SEARCH;
    CONTEXT* ctx = ep->ContextRecord;
    DWORD64 dr6 = ctx->Dr6;
    InterlockedIncrement(&g_dbTotal);

    // ---- 步骤 2：TF 单步陷阱（BS=1）----
    // t_klassStepping=1：我们置的 TF 触发（放行的写入指令已执行完）→ 按需恢复+重臂。
    // t_klassStepping=0 仍有 BS（竞态 / 敌方自玩 TF）：清 TF 吞掉，重臂保持守护。
    if (dr6 & ((DWORD64)1 << 14)) {
        InterlockedIncrement(&g_dbBS);
        ctx->EFlags &= ~(DWORD64)0x100;   // 清 TF
        ctx->Dr6 = 0;
        if (g_klassWatchEnabled) ctx->Dr7 |= (g_compressedKlass ? 0x1 : 0x5);
        if (g_hookWatchEnabled) ctx->Dr7 |= 0x10;
        if (t_klassStepping) {
            t_klassStepping = 0;
            if (klass_watch_addr_is_current(ctx)) {
                // 敌方写入已落内存 — 立刻恢复为期望 klass（8 字节整体，压缩/非压缩 oop 通吃）
                write_klass_value((void*)(uintptr_t)ctx->Dr0, compute_expected_klass64());
                InterlockedIncrement(&g_klassWatchBlockCount);
                g_klassWatchLastRip = ctx->Rip;
                // 注意：VEH 内绝不 fprintf —— 若敌方写入发生在 stdio 锁持有中会死锁本线程；
                // 拦截统计由 poller watchdog（klass_watch_poll_refresh）代为打印。
            }
            // 地址已过期（GC 搬家后内存重用）：不恢复，watchdog 稍后刷新 DR0 到新地址
        }
        if (t_hookStepping) {
            t_hookStepping = 0;
            restore_hook_bytes();   // EOP 拆 hook 的写入已落内存 → 立即写回跳转字节
        }
        return EXCEPTION_CONTINUE_EXECUTION;
    }

    // ---- 步骤 1：DR0/DR1 写命中（Dr6.B0 / Dr6.B1）----
    // 一律 TF 单步放行该写入指令（绝不永久拆除断点）：
    //  - 地址匹配（我方监视的 klass 字段）→ 单步完成后在 BS 分支恢复
    //  - 地址不匹配/过期（GC 搬家后 JVM 重用内存等）→ 单步放行且不恢复
    // 两种情况都保持断点布防，杜绝"拆除断点→2s 空窗→敌方自由写入"的旧问题。
    if (dr6 & 0x3) {
        if (klass_watch_addr_is_current(ctx)) {
            InterlockedIncrement(&g_dbB0Match);
        } else {
            InterlockedIncrement(&g_dbB0Step);
        }
        ctx->Dr7 &= ~(DWORD64)(g_compressedKlass ? 0x1 : 0x5);
        ctx->EFlags |= 0x100;         // 置 TF — 该指令执行完毕后立即再断下来
        ctx->Dr6 = 0;
        t_klassStepping = 1;
        return EXCEPTION_CONTINUE_EXECUTION;
    }

    // ---- 步骤 1b：DR2 写命中（Dr6.B2，EOP 拆 jvmRedefineClasses hook）----
    if (dr6 & ((DWORD64)1 << 2)) {
        InterlockedIncrement(&g_dbB2);
        ctx->Dr7 &= ~(DWORD64)0x10;   // 暂拆 L2
        ctx->EFlags |= 0x100;         // 置 TF — 放行该写入指令
        ctx->Dr6 = 0;
        t_hookStepping = 1;
        return EXCEPTION_CONTINUE_EXECUTION;
    }

    // Dr6 无任何调试位但仍是 SINGLE_STEP：
    //  - hook/klass watch 的 TF 单步在某些环境（VBS/HVCI、rep 指令）下 Dr6.BS 未正确设置，
    //    落到这里 —— 若 t_klassStepping/t_hookStepping 则按单步完成处理（恢复+重臂）。
    //  - 真正的 RF 残留等罕见来源：清 TF 吞掉。
    InterlockedIncrement(&g_dbNoBits);
    ctx->EFlags &= ~(DWORD64)0x100;   // 清 TF
    ctx->Dr6 = 0;
    if (t_klassStepping) {
        t_klassStepping = 0;
        if (g_klassWatchEnabled) ctx->Dr7 |= (g_compressedKlass ? 0x1 : 0x5);
        if (klass_watch_addr_is_current(ctx)) {
            write_klass_value((void*)(uintptr_t)ctx->Dr0, compute_expected_klass64());
            InterlockedIncrement(&g_klassWatchBlockCount);
            g_klassWatchLastRip = ctx->Rip;
        }
    }
    if (t_hookStepping) {
        t_hookStepping = 0;
        if (g_hookWatchEnabled) ctx->Dr7 |= 0x10;
        restore_hook_bytes();
    }
    return EXCEPTION_CONTINUE_EXECUTION;
}

// 给单个（已挂起的）线程设置 DR0/DR1/DR7/DR6（双槽监视 klass 字段 8 字节）。
// 回读验证：SetThreadContext 假成功（VBS/HVCI 等安全机制静默丢弃 DR 写入）时
// 返回 false，watchdog 汇总打印 — 用于定位 #DB=0 的"断点从未生效"场景。
enum KlassWatchApplyResult {
    KLASS_WATCH_OK,
    KLASS_WATCH_GET_FAILED,
    KLASS_WATCH_SET_FAILED,
    KLASS_WATCH_VERIFY_GET_FAILED,
    KLASS_WATCH_VERIFY_MISMATCH
};

static KlassWatchApplyResult klass_watch_apply_thread(HANDLE hThread, DWORD* error,
        DWORD64* actualDr0, DWORD64* actualDr1, DWORD64* actualDr7) {
    if (error) *error = ERROR_SUCCESS;
    CONTEXT ctx;
    ZeroMemory(&ctx, sizeof(ctx));
    ctx.ContextFlags = CONTEXT_DEBUG_REGISTERS;
    SetLastError(ERROR_SUCCESS);
    if (!GetThreadContext(hThread, &ctx)) {
        if (error) *error = GetLastError();
        return KLASS_WATCH_GET_FAILED;
    }
    ctx.Dr0 = g_klassWatchEnabled ? (DWORD64)g_klassWatchAddr : 0;
    ctx.Dr1 = (g_klassWatchEnabled && !g_compressedKlass) ? (DWORD64)g_klassWatchAddr + 4 : 0;
    ctx.Dr2 = g_hookWatchEnabled ? g_hookWatchAddr : 0;
    ctx.Dr7 = (g_klassWatchEnabled ? (g_compressedKlass ? LOS_DR7_WRITE4_SINGLE : LOS_DR7_WRITE8_DUAL) : 0)
            | (g_hookWatchEnabled ? LOS_DR7_HOOK_BITS : 0);
    ctx.Dr6 = 0;
    SetLastError(ERROR_SUCCESS);
    if (!SetThreadContext(hThread, &ctx)) {
        if (error) *error = GetLastError();
        return KLASS_WATCH_SET_FAILED;
    }
    CONTEXT verify;
    ZeroMemory(&verify, sizeof(verify));
    verify.ContextFlags = CONTEXT_DEBUG_REGISTERS;
    SetLastError(ERROR_SUCCESS);
    if (!GetThreadContext(hThread, &verify)) {
        if (error) *error = GetLastError();
        return KLASS_WATCH_VERIFY_GET_FAILED;
    }
    if (actualDr0) *actualDr0 = verify.Dr0;
    if (actualDr1) *actualDr1 = verify.Dr1;
    if (actualDr7) *actualDr7 = verify.Dr7;
    DWORD64 expectedDr7 = (g_klassWatchEnabled ? (g_compressedKlass ? LOS_DR7_WRITE4_SINGLE : LOS_DR7_WRITE8_DUAL) : 0)
                        | (g_hookWatchEnabled ? LOS_DR7_HOOK_BITS : 0);
    if (verify.Dr0 != (g_klassWatchEnabled ? (DWORD64)g_klassWatchAddr : 0)
            || (g_klassWatchEnabled && !g_compressedKlass && verify.Dr1 != (DWORD64)g_klassWatchAddr + 4)
            || (g_hookWatchEnabled && verify.Dr2 != g_hookWatchAddr)
            || (verify.Dr7 & expectedDr7) != expectedDr7) {
        return KLASS_WATCH_VERIFY_MISMATCH;
    }
    return KLASS_WATCH_OK;
}

/**
 * 全线程扫描打硬件断点：覆盖现有线程、新建线程（间隔窗口内）、敌方 native 清除后的重设。
 * 挂起窗口内只做无锁无堆分配的系统调用（快照在挂起前创建），避免死锁。
 */
static void klass_watch_apply_all_threads() {
    // polling-only 模式下两个硬件 watcher 都关闭，不做线程枚举/挂起/DR 写入。
    if ((!g_klassWatchEnabled || !g_klassWatchAddr) && !g_hookWatchEnabled) return;

    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    if (snap == INVALID_HANDLE_VALUE) {
        fprintf(stderr, "[LOS] KlassWatch: thread snapshot failed (err=%lu)\n", GetLastError());
        return;
    }

    DWORD pid = GetCurrentProcessId();
    DWORD selfTid = GetCurrentThreadId();
    int okCount = 0, failCount = 0;
    int openFail = 0, suspendFail = 0, getFail = 0, setFail = 0, verifyGetFail = 0, mismatchFail = 0;
    DWORD firstFailErr = ERROR_SUCCESS;
    const char* firstFailStage = nullptr;
    DWORD64 firstDr0 = 0, firstDr1 = 0, firstDr7 = 0;

    THREADENTRY32 te;
    te.dwSize = sizeof(te);
    if (Thread32First(snap, &te)) {
        do {
            if (te.th32OwnerProcessID != pid) continue;
            if (te.th32ThreadID == selfTid) continue;  // 自己稍后用 intrinsics 写

            HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_SET_CONTEXT,
                                  FALSE, te.th32ThreadID);
            // 某些 JVM/系统线程的安全描述符拒绝精确权限；同进程 fallback 到 ALL_ACCESS，
            // 仅在首个 OpenThread 失败时尝试，避免正常路径增加句柄权限。
            if (!h) {
                SetLastError(ERROR_SUCCESS);
                h = OpenThread(THREAD_ALL_ACCESS, FALSE, te.th32ThreadID);
                if (!h) {
                    DWORD openErr = GetLastError();
                    openFail++;
                    failCount++;
                    if (!firstFailStage) { firstFailStage = "OpenThread"; firstFailErr = openErr; }
                    continue;
                }
            }

            DWORD suspendResult = SuspendThread(h);
            if (suspendResult != (DWORD)-1) {
                DWORD applyError = ERROR_SUCCESS;
                DWORD64 actualDr0 = 0, actualDr1 = 0, actualDr7 = 0;
                KlassWatchApplyResult applyResult = klass_watch_apply_thread(
                        h, &applyError, &actualDr0, &actualDr1, &actualDr7);
                if (applyResult == KLASS_WATCH_OK) {
                    okCount++;
                } else {
                    failCount++;
                    const char* stage;
                    if (applyResult == KLASS_WATCH_GET_FAILED) { getFail++; stage = "GetThreadContext"; }
                    else if (applyResult == KLASS_WATCH_SET_FAILED) { setFail++; stage = "SetThreadContext"; }
                    else if (applyResult == KLASS_WATCH_VERIFY_GET_FAILED) { verifyGetFail++; stage = "VerifyGetThreadContext"; }
                    else { mismatchFail++; stage = "VerifyMismatch"; }
                    if (!firstFailStage) {
                        firstFailStage = stage;
                        firstFailErr = applyError;
                        firstDr0 = actualDr0;
                        firstDr1 = actualDr1;
                        firstDr7 = actualDr7;
                    }
                }
                ResumeThread(h);
            } else {
                suspendFail++;
                failCount++;
                if (!firstFailStage) { firstFailStage = "SuspendThread"; firstFailErr = GetLastError(); }
            }
            CloseHandle(h);
        } while (Thread32Next(snap, &te));
    }
    CloseHandle(snap);

    // 当前（poller）线程不打断点：
    // 1) __writedr / mov dr0,reg 是 ring0 特权指令，用户态执行必触发
    //    EXCEPTION_PRIV_INSTRUCTION（第一次 sweep 就会抛 C++ 异常）；
    // 2) SetThreadContext 不能作用于运行中的自身线程；
    // 3) poller 只跑 LOS 自己的守护逻辑，绝不执行敌方 mod 代码 → 无需监视。
    // 敌方可执行代码所在的线程（render/server/worker/netty 等）已全部由上面的循环覆盖。

    fprintf(stderr, "[LOS] KlassWatch: DR0=%p applied=%d failed=%d open=%d suspend=%d get=%d set=%d verifyGet=%d mismatch=%d first=%s/%lu actual=%llx,%llx,%llx\n",
            (void*)g_klassWatchAddr, okCount, failCount, openFail, suspendFail, getFail, setFail,
            verifyGetFail, mismatchFail, firstFailStage ? firstFailStage : "none", firstFailErr,
            (unsigned long long)firstDr0, (unsigned long long)firstDr1, (unsigned long long)firstDr7);
}

/**
 * 新线程硬件断点覆盖 — hook kernel32!CreateThread。
 * 敌方（如 SS 的 SSThread）可能用短命线程执行 klass 写入：线程生命周期 < 2s sweep 间隔，
 * 周期性全线程扫描永远覆盖不到 → #DB=0、拦截零命中。
 * hook 方式：强制 CREATE_SUSPENDED 创建 → 立即 SetThreadContext 布防 DR0 → Resume。
 * 所有新线程（含 JVM GC/netty）从第一条指令起就在写监视之下。
 * JVM 线程创建路径：os::create_thread → _beginthreadex → kernel32!CreateThread（全覆盖）。
 */
static HANDLE (WINAPI* g_orig_CreateThread)(LPSECURITY_ATTRIBUTES, SIZE_T,
                                            LPTHREAD_START_ROUTINE, LPVOID, DWORD, LPDWORD) = nullptr;

static HANDLE WINAPI klass_watch_hook_CreateThread(LPSECURITY_ATTRIBUTES sa, SIZE_T stackSize,
        LPTHREAD_START_ROUTINE start, LPVOID param, DWORD createFlags, LPDWORD threadId) {
    const bool arm = (g_klassWatchEnabled && g_klassWatchAddr != 0) || g_hookWatchEnabled || g_funcfixDrActive;
    if (!arm) {
        return g_orig_CreateThread(sa, stackSize, start, param, createFlags, threadId);
    }
    if (!(createFlags & CREATE_SUSPENDED)) {
        // 常规创建：挂起创建 → 布防 → 恢复（调用方语义不变）
        createFlags |= CREATE_SUSPENDED;
        HANDLE h = g_orig_CreateThread(sa, stackSize, start, param, createFlags, threadId);
        if (h) {
            DWORD error;
            DWORD64 dr0, dr1, dr7;
            if (g_klassWatchEnabled && g_klassWatchAddr != 0) klass_watch_apply_thread(h, &error, &dr0, &dr1, &dr7);
            funcfix_apply_thread(h);
            ResumeThread(h);
        }
        return h;
    }
    // 调用方本就要求挂起创建：直接布防，由调用方稍后自行恢复
    HANDLE h = g_orig_CreateThread(sa, stackSize, start, param, createFlags, threadId);
    if (h) {
        DWORD error;
        DWORD64 dr0, dr1, dr7;
        if (g_klassWatchEnabled && g_klassWatchAddr != 0) klass_watch_apply_thread(h, &error, &dr0, &dr1, &dr7);
        funcfix_apply_thread(h);
    }
    return h;
}

static void klass_watch_hook_thread_creation() {
    if (g_orig_CreateThread) return;  // 已安装
    HMODULE k32 = GetModuleHandleW(L"kernel32.dll");
    if (!k32) return;
    FARPROC p = GetProcAddress(k32, "CreateThread");
    if (!p) return;
    BYTE pristine[16];
    std::memcpy(pristine, (BYTE*)p, 16);
    if (MH_CreateHook((LPVOID)p, &klass_watch_hook_CreateThread, (LPVOID*)&g_orig_CreateThread) == MH_OK
        && MH_EnableHook((LPVOID)p) == MH_OK) {
        guard_register_hook("CreateThread", (void*)p, pristine, 16, true);
        fprintf(stderr, "[LOS] KlassWatch: CreateThread hook installed (new-thread DR coverage)\n");
    } else {
        g_orig_CreateThread = nullptr;
        fprintf(stderr, "[LOS] KlassWatch: CreateThread hook FAILED\n");
    }
}

// 安装 VEH（幂等，首处理器优先）
static void klass_watch_install_veh() {
    if (g_klassVehHandle) return;
    g_klassVehHandle = AddVectoredExceptionHandler(1, klass_watch_veh);
    fprintf(stderr, "[LOS] KlassWatch: VEH %s\n", g_klassVehHandle ? "installed" : "FAILED");
}

/**
 * 单实例选主 — 命名共享内存 CAS，双重 DLL 场景下仅一个实例拥有硬件层
 * （VEH + 全线程 sweep）。另一实例纯轮询，避免两套 VEH/sweep 状态竞态。
 * 首个调用者赢得所有权；游戏进程生命周期内 DLL 不卸载，无需归还。
 */
static bool klass_watch_try_become_owner() {
    if (g_klassWatchOwner) return true;
    if (!g_klassWatchOwnerFlag) {
        g_klassWatchOwnerMap = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE,
                                                  0, sizeof(LONG), "LOS_KlassWatch_Owner");
        if (!g_klassWatchOwnerMap) return false;
        g_klassWatchOwnerFlag = (volatile LONG*)MapViewOfFile(g_klassWatchOwnerMap, FILE_MAP_ALL_ACCESS,
                                                              0, 0, sizeof(LONG));
        if (!g_klassWatchOwnerFlag) return false;
        if (GetLastError() != ERROR_ALREADY_EXISTS) {
            *const_cast<LONG*>(g_klassWatchOwnerFlag) = 0;   // 首个创建者初始化
        }
    }
    LONG prev = InterlockedCompareExchange(const_cast<LONG*>(g_klassWatchOwnerFlag), 1, 0);
    g_klassWatchOwner = (prev == 0);
    return g_klassWatchOwner;
}

/**
 * watchdog — 挂在 jsni_poller 线程（与轮询守护同节奏，50ms）：
 *   1) GC 搬家检测：全局引用 handle 解出的 oop 地址变了 → 刷新 DR0 并全线程重设
 *   2) 周期性全线程重设（~2s）：覆盖新建线程 + 敌方 native 清除 DR 的对抗
 */
static void klass_watch_poll_refresh() {
    if (!g_klassWatchEnabled && !g_hookWatchEnabled) return;

    bool needSweep = false;

    if (g_klassWatchEnabled && g_protectedPlayerRef) {
        // 拦截统计打印（VEH 里只记数不打日志，这里代打）。
        // SS 攻击是背包每 tick 写一次（~20次/秒），节流到 1 秒最多 1 条，避免刷屏。
        static LONG lastPrintedCount = 0;
        static ULONGLONG lastPrintedTick = 0;
        LONG curCount = g_klassWatchBlockCount;
        if (curCount != lastPrintedCount && GetTickCount64() - lastPrintedTick >= 1000) {
            fprintf(stderr, "[LOS] KlassWatch: BLOCKED hostile klass writes (total=%ld, +%ld/s, lastRIP=%p)\n",
                    curCount, curCount - lastPrintedCount, (void*)g_klassWatchLastRip);
            lastPrintedCount = curCount;
            lastPrintedTick = GetTickCount64();
        }
        // #DB 分支诊断（节流 5s，无条件打印）— #DB=0 说明断点从未触发（线程未覆盖/DR失效），
        // 非 0 看分支占比定位 trap 流向
        static ULONGLONG lastDiagTick = 0;
        if (GetTickCount64() - lastDiagTick >= 5000) {
            void* curOop = *(void**)g_protectedPlayerRef;
            fprintf(stderr, "[LOS] KlassWatch diag: #DB=%ld B0match=%ld B0step=%ld BS=%ld noBits=%ld B2=%ld watch=%p hook=%p\n",
                    g_dbTotal, g_dbB0Match, g_dbB0Step, g_dbBS, g_dbNoBits, g_dbB2,
                    (void*)g_klassWatchAddr, (void*)g_hookWatchAddr);
            lastDiagTick = GetTickCount64();
        }

        // GC 搬家检测：对象地址变化 → 刷新 DR0 并立即全线程重设
        void* oop = *(void**)g_protectedPlayerRef;
        if (oop) {
            uintptr_t cur = (uintptr_t)oop + 8;
            if (cur != g_klassWatchAddr) {
                g_klassWatchAddr = cur;
                fprintf(stderr, "[LOS] KlassWatch: GC moved object, DR0 refresh -> %p\n", (void*)cur);
                needSweep = true;
            }
        }
    }

    // hook watch 恢复统计（节流 5s）— 验证 DR2 是否真的在拦 EOP 拆 hook
    if (g_hookWatchEnabled) {
        static ULONGLONG lastHookDiagTick = 0;
        if (GetTickCount64() - lastHookDiagTick >= 5000) {
            fprintf(stderr, "[LOS] HookWatch: DR2 restored jvmRedefineClasses hook %ld times\n",
                    g_hookWatchRestoreCount);
            lastHookDiagTick = GetTickCount64();
        }
    }

    // 周期全线程重设（klass + hook 共用，覆盖新建线程 + 敌方 native 清除 DR）
    static int sweepCounter = 1000;  // 首次调用即全量扫描
    if (needSweep || ++sweepCounter >= 40) {  // 40 × 50ms = 2s
        sweepCounter = 0;
        klass_watch_apply_all_threads();
    }
}


// ==================== Native Attack Handlers ====================

/**
 * SetNativeAttackMode — 设置 Native 攻击模式开关。
 * args[0] = Boolean (true=开启, false=关闭)
 * 开启后 Java 端 Util.Attack 末尾会调用 NativeForceKill 走 Native 绝杀路径。
 */
static void jsni_handle_SetNativeAttackMode(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    jclass boolCls = env->GetObjectClass(valObj);
    jmethodID boolValue = boolCls ? env->GetMethodID(boolCls, "booleanValue", "()Z") : nullptr;
    if (boolValue) {
        g_nativeAttackMode = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
    }
    env->DeleteLocalRef(valObj);
    if (boolCls) env->DeleteLocalRef(boolCls);
    if (env->ExceptionCheck()) env->ExceptionClear();
    fprintf(stderr, "[LOS] SetNativeAttackMode: g_nativeAttackMode=%s\n", g_nativeAttackMode ? "true" : "false");
}

/**
 * NativeForceKill — 绕过 Java setter 直接写内存绝对杀死单个实体。
 * args[0] = Entity (要杀死的实体)
 *
 * 实现策略（覆盖 LxEntity 级防御，LxEntity 的 setHealth/kill/setRemoved 都是空实现）：
 *   1. 通过 JNI 反射获取 Unsafe 实例
 *   2. 反射获取 LivingEntity 的 health / dead / deathTime / removalReason 字段偏移
 *   3. 用 Unsafe.putFloat(health=-Float.MAX_VALUE) / putBoolean(dead=true) / putInt(deathTime=20)
 *   4. 通过 JNI 调用 entityData.set(HEALTH_ID, 0F) 直接写 SynchedEntityData
 *   5. 通过 JNI 调用 remove(KILLED) / discard() (可能被 LxEntity 拦截，但字段已写)
 *
 * 返回 Boolean true 表示执行完成（不代表杀死成功，LxEntity 可能被 tick 修复）。
 */
static void jsni_handle_NativeForceKill(JNIEnv* env, jobjectArray args, jint argCount) {
    // Native 端攻击统一由 g_nativeAttackMode 决定是否释放
    if (!g_nativeAttackMode) return;
    if (argCount < 1 || !g_jsniClass) return;

    jobject entityObj = env->GetObjectArrayElement(args, 0);
    if (!entityObj) return;

    // 创建全局引用以防本地引用在调用过程中失效
    jobject entityGlobal = env->NewGlobalRef(entityObj);
    env->DeleteLocalRef(entityObj);

    jclass entityClass = env->GetObjectClass(entityGlobal);

    // ---- 1. 获取 Unsafe 实例 ----
    jclass unsafeClass = env->FindClass("sun/misc/Unsafe");
    if (!unsafeClass || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        unsafeClass = (jclass)env->NewGlobalRef(env->FindClass("sun/misc/Unsafe"));
    }
    jfieldID unsafeField = unsafeClass ? env->GetStaticFieldID(unsafeClass, "theUnsafe", "Lsun/misc/Unsafe;") : nullptr;
    jobject unsafeObj = (unsafeField && unsafeClass) ? env->GetStaticObjectField(unsafeClass, unsafeField) : nullptr;

    // ---- 2. 反射获取 LivingEntity 字段 ----
    jclass livingClass = env->FindClass("net/minecraft/world/entity/LivingEntity");
    jclass entityBaseClass = env->FindClass("net/minecraft/world/entity/Entity");
    jclass removalReasonClass = env->FindClass("net/minecraft/world/entity/Entity$RemovalReason");

    // health 字段 (float)
    jfieldID healthField = livingClass ? env->GetFieldID(livingClass, "health", "F") : nullptr;
    if (!healthField && livingClass) {
        // 尝试 SRG 名
        healthField = env->GetFieldID(livingClass, "f_19789_", "F");
    }
    // dead 字段 (boolean) — 在 LivingEntity 或 Entity 上
    jfieldID deadField = livingClass ? env->GetFieldID(livingClass, "dead", "Z") : nullptr;
    if (!deadField && livingClass) {
        deadField = env->GetFieldID(livingClass, "f_20889_", "Z");
    }
    if (!deadField && entityBaseClass) {
        deadField = env->GetFieldID(entityBaseClass, "dead", "Z");
    }
    // deathTime 字段 (int) — 在 LivingEntity 上
    jfieldID deathTimeField = livingClass ? env->GetFieldID(livingClass, "deathTime", "I") : nullptr;
    if (!deathTimeField && livingClass) {
        deathTimeField = env->GetFieldID(livingClass, "f_20890_", "I");
    }
    // removalReason 字段 — 在 Entity 上
    jfieldID removalReasonField = entityBaseClass ? env->GetFieldID(entityBaseClass, "removalReason", "Lnet/minecraft/world/entity/Entity$RemovalReason;") : nullptr;

    // 额外字段：hurtTime / hurtDuration / invulnerableTime / invulnerable
    jfieldID hurtTimeField = livingClass ? env->GetFieldID(livingClass, "hurtTime", "I") : nullptr;
    if (!hurtTimeField && livingClass) { if (env->ExceptionCheck()) env->ExceptionClear(); hurtTimeField = env->GetFieldID(livingClass, "f_20891_", "I"); }
    jfieldID hurtDurationField = livingClass ? env->GetFieldID(livingClass, "hurtDuration", "I") : nullptr;
    if (!hurtDurationField && livingClass) { if (env->ExceptionCheck()) env->ExceptionClear(); hurtDurationField = env->GetFieldID(livingClass, "f_20892_", "I"); }
    jfieldID invulnerableTimeField = livingClass ? env->GetFieldID(livingClass, "invulnerableTime", "I") : nullptr;
    if (!invulnerableTimeField && livingClass) { if (env->ExceptionCheck()) env->ExceptionClear(); invulnerableTimeField = env->GetFieldID(livingClass, "f_20890_", "I"); }
    jfieldID invulnerableField = entityBaseClass ? env->GetFieldID(entityBaseClass, "invulnerable", "Z") : nullptr;
    if (!invulnerableField && entityBaseClass) { if (env->ExceptionCheck()) env->ExceptionClear(); invulnerableField = env->GetFieldID(entityBaseClass, "f_14676_", "Z"); }

    // ---- 3. 用 Unsafe 直接写字段（绕过 setter）----
    if (unsafeObj && unsafeClass) {
        jclass unsafeCls = env->GetObjectClass(unsafeObj);
        // putFloat(Object, long offset, float value)
        jmethodID putFloat = env->GetMethodID(unsafeCls, "putFloat", "(Ljava/lang/Object;JF)V");
        // putBoolean(Object, long offset, boolean value)
        jmethodID putBoolean = env->GetMethodID(unsafeCls, "putBoolean", "(Ljava/lang/Object;JZ)V");
        // putInt(Object, long offset, int value)
        jmethodID putInt = env->GetMethodID(unsafeCls, "putInt", "(Ljava/lang/Object;JI)V");
        // objectFieldOffset(Field)
        jmethodID fieldOffset = env->GetMethodID(unsafeCls, "objectFieldOffset", "(Ljava/lang/reflect/Field;)J");
        // putObject(Object, long offset, Object value)
        jmethodID putObject = env->GetMethodID(unsafeCls, "putObject", "(Ljava/lang/Object;JLjava/lang/Object;)V");

        // 写 health = -Float.MAX_VALUE
        if (putFloat && fieldOffset && healthField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, healthField);
            env->CallVoidMethod(unsafeObj, putFloat, entityGlobal, off, (jfloat)(-3.4028235E38F));
        }
        // 写 dead = true
        if (putBoolean && fieldOffset && deadField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, deadField);
            env->CallVoidMethod(unsafeObj, putBoolean, entityGlobal, off, JNI_TRUE);
        }
        // 写 deathTime = 100（强制死亡动画完成，触发掉落）
        if (putInt && fieldOffset && deathTimeField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, deathTimeField);
            env->CallVoidMethod(unsafeObj, putInt, entityGlobal, off, (jint)100);
        }
        // 写 hurtTime = 0（清除受伤动画）
        if (putInt && fieldOffset && hurtTimeField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, hurtTimeField);
            env->CallVoidMethod(unsafeObj, putInt, entityGlobal, off, (jint)0);
        }
        // 写 hurtDuration = 0
        if (putInt && fieldOffset && hurtDurationField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, hurtDurationField);
            env->CallVoidMethod(unsafeObj, putInt, entityGlobal, off, (jint)0);
        }
        // 写 invulnerableTime = 0（清除无敌时间）
        if (putInt && fieldOffset && invulnerableTimeField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, invulnerableTimeField);
            env->CallVoidMethod(unsafeObj, putInt, entityGlobal, off, (jint)0);
        }
        // 写 invulnerable = false（取消无敌状态）
        if (putBoolean && fieldOffset && invulnerableField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, invulnerableField);
            env->CallVoidMethod(unsafeObj, putBoolean, entityGlobal, off, JNI_FALSE);
        }
        // 写 removalReason = KILLED
        if (putObject && fieldOffset && removalReasonField && removalReasonClass) {
            // 获取 RemovalReason.KILLED 静态字段
            jfieldID killedField = env->GetStaticFieldID(removalReasonClass, "KILLED", "Lnet/minecraft/world/entity/Entity$RemovalReason;");
            if (killedField) {
                jobject killedEnum = env->GetStaticObjectField(removalReasonClass, killedField);
                if (killedEnum) {
                    jlong off = env->CallLongMethod(unsafeObj, fieldOffset, removalReasonField);
                    env->CallVoidMethod(unsafeObj, putObject, entityGlobal, off, killedEnum);
                    env->DeleteLocalRef(killedEnum);
                }
            }
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    // ---- 4. 直接写 entityData.set(DATA_HEALTH_ID, 0F) ----
    if (livingClass && entityBaseClass) {
        // 获取 getEntityData() 方法 (Entity 上) — 尝试多个方法名
        jmethodID getEntityData = env->GetMethodID(entityBaseClass, "getEntityData", "()Lnet/minecraft/network/syncher/SynchedEntityData;");
        if (!getEntityData) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            getEntityData = env->GetMethodID(entityBaseClass, "m_20188_", "()Lnet/minecraft/network/syncher/SynchedEntityData;");
        }
        if (getEntityData) {
            jobject entityData = env->CallObjectMethod(entityGlobal, getEntityData);
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (entityData) {
                jclass synchedClass = env->FindClass("net/minecraft/network/syncher/SynchedEntityData");
                if (synchedClass) {
                    // 获取 DATA_HEALTH_ID 静态字段 (EntityDataAccessor)
                    jfieldID healthIdField = env->GetStaticFieldID(livingClass, "DATA_HEALTH_ID", "Lnet/minecraft/network/syncher/EntityDataAccessor;");
                    if (!healthIdField && env->ExceptionCheck()) env->ExceptionClear();
                    if (healthIdField) {
                        jobject accessor = env->GetStaticObjectField(livingClass, healthIdField);
                        if (accessor) {
                            // 调用 set(EntityDataAccessor, Object)
                            jmethodID setMethod = env->GetMethodID(synchedClass, "set", "(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V");
                            if (setMethod) {
                                jclass floatClass = env->FindClass("java/lang/Float");
                                jmethodID floatValueOf = env->GetMethodID(floatClass, "valueOf", "(F)Ljava/lang/Float;");
                                if (floatValueOf) {
                                    jobject zeroFloat = env->CallObjectMethod(floatClass, floatValueOf, (jfloat)0.0F);
                                    if (zeroFloat) {
                                        env->CallVoidMethod(entityData, setMethod, accessor, zeroFloat);
                                        if (env->ExceptionCheck()) env->ExceptionClear();
                                        env->DeleteLocalRef(zeroFloat);
                                    }
                                }
                            }
                            env->DeleteLocalRef(accessor);
                        }
                    }
                }
                env->DeleteLocalRef(entityData);
            }
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    // ---- 5. 调用 remove(KILLED) / discard() (可能被 LxEntity 拦截，但字段已写) ----
    if (entityBaseClass && removalReasonClass) {
        jfieldID killedField = env->GetStaticFieldID(removalReasonClass, "KILLED", "Lnet/minecraft/world/entity/Entity$RemovalReason;");
        jobject killedEnum = killedField ? env->GetStaticObjectField(removalReasonClass, killedField) : nullptr;
        // remove(RemovalReason)
        jmethodID removeMethod = env->GetMethodID(entityBaseClass, "remove", "(Lnet/minecraft/world/entity/Entity$RemovalReason;)V");
        if (removeMethod && killedEnum) {
            env->CallVoidMethod(entityGlobal, removeMethod, killedEnum);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        // discard()
        jmethodID discardMethod = env->GetMethodID(entityBaseClass, "discard", "()V");
        if (discardMethod) {
            env->CallVoidMethod(entityGlobal, discardMethod);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        // kill()
        jmethodID killMethod = env->GetMethodID(entityBaseClass, "kill", "()V");
        if (killMethod) {
            env->CallVoidMethod(entityGlobal, killMethod);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (killedEnum) env->DeleteLocalRef(killedEnum);
    }

    // ---- 6. 调用 setHealth(0)（绕过重写防御）----
    if (livingClass) {
        jmethodID setHealthMethod = env->GetMethodID(livingClass, "setHealth", "(F)V");
        if (!setHealthMethod) { if (env->ExceptionCheck()) env->ExceptionClear(); setHealthMethod = env->GetMethodID(livingClass, "m_21153_", "(F)V"); }
        if (setHealthMethod) {
            env->CallVoidMethod(entityGlobal, setHealthMethod, (jfloat)0.0F);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }

    // 清理
    if (entityClass) env->DeleteLocalRef(entityClass);
    if (unsafeObj) env->DeleteLocalRef(unsafeObj);
    if (unsafeClass) { /* 可能是 global ref，不删 */ }
    if (livingClass) env->DeleteLocalRef(livingClass);
    if (entityBaseClass) env->DeleteLocalRef(entityBaseClass);
    if (removalReasonClass) env->DeleteLocalRef(removalReasonClass);
    if (env->ExceptionCheck()) env->ExceptionClear();

    // 返回 Boolean true
    jclass boolCls = env->FindClass("java/lang/Boolean");
    if (boolCls && !env->ExceptionCheck()) {
        jfieldID trueField = env->GetStaticFieldID(boolCls, "TRUE", "Ljava/lang/Boolean;");
        if (trueField) {
            jobject trueVal = env->GetStaticObjectField(boolCls, trueField);
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, trueVal);
            env->DeleteLocalRef(trueVal);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();

    env->DeleteGlobalRef(entityGlobal);
}

/**
 * HeapScanKillEntities — 通过 JVMTI 扫描所有 LivingEntity 实例并返回数量。
 * args[0] = (可选) 类名过滤，null 表示所有 LivingEntity 子类
 *
 * 实现策略：
 *   1. 使用 GetLoadedClasses 找到所有 LivingEntity 子类
 *   2. 对每个子类，使用 JVMTI GetObjectsWithTags 获取实例
 *   3. 对每个实例调用 NativeForceKill 逻辑（复用 Unsafe 写字段）
 *
 * 返回 Integer (扫描到的 LivingEntity 子类数量)。
 *
 * 注：实际的实体杀死由 Java 端 collectNearbyTargets + NativeForceKill 完成，
 *     此命令主要用于扫描堆中所有 LivingEntity 子类，返回可扫描的类数。
 */
static void jsni_handle_HeapScanKillEntities(JNIEnv* env, jobjectArray args, jint argCount) {
    // Native 端攻击统一由 g_nativeAttackMode 决定是否释放
    if (!g_nativeAttackMode) return;
    if (!g_jvmti || !g_jsniClass) return;

    // 获取 LivingEntity class
    jclass livingClass = env->FindClass("net/minecraft/world/entity/LivingEntity");
    if (!livingClass || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        jclass intCls = env->FindClass("java/lang/Integer");
        if (intCls) {
            jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
            if (ctor) env->SetStaticObjectField(g_jsniClass, g_jsni_result, env->NewObject(intCls, ctor, (jint)0));
        }
        return;
    }

    // 使用 GetLoadedClasses 找到所有 LivingEntity 子类
    jint classCount = 0;
    jclass* classes = nullptr;
    if ((g_orig_jvmti_GetLoadedClasses ? g_orig_jvmti_GetLoadedClasses(g_jvmti, &classCount, &classes) : g_jvmti->GetLoadedClasses(&classCount, &classes)) != JVMTI_ERROR_NONE) {
        env->DeleteLocalRef(livingClass);
        return;
    }

    // 收集所有 LivingEntity 子类（包括 LivingEntity 本身）
    jint scanCount = 0;
    for (jint i = 0; i < classCount; i++) {
        if (!classes[i]) continue;
        if (env->IsAssignableFrom(classes[i], livingClass) == JNI_TRUE) {
            scanCount++;
        }
    }
    g_jvmti->Deallocate((unsigned char*)classes);

    // 返回 Integer (扫描到的 LivingEntity 子类数量)
    jclass intCls = env->FindClass("java/lang/Integer");
    if (intCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
        if (ctor) {
            env->SetStaticObjectField(g_jsniClass, g_jsni_result, env->NewObject(intCls, ctor, scanCount));
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(livingClass);
}

/**
 * SetGdiGuard — 开关 GDI 渲染防御。
 * args[0] = Boolean (true=禁止 GDI 渲染, false=恢复)
 *
 * 启用时 hook GDI32.dll 的以下函数，让它们直接返回 0（禁止其他模组用 GDI 绘制）：
 *   BitBlt, StretchBlt, TextOutA, TextOutW, DrawTextA, DrawTextW,
 *   Polyline, Rectangle, FillRect, SetPixelV
 *
 * 使用 inline hook：在函数入口写入 xor eax,eax; ret（返回 0）。
 */
static void jsni_handle_SetGdiGuard(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    jclass boolCls = env->GetObjectClass(valObj);
    jmethodID boolValue = boolCls ? env->GetMethodID(boolCls, "booleanValue", "()Z") : nullptr;
    bool enable = false;
    if (boolValue) {
        enable = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
    }
    env->DeleteLocalRef(valObj);
    if (boolCls) env->DeleteLocalRef(boolCls);
    if (env->ExceptionCheck()) env->ExceptionClear();

    HMODULE gdi32 = GetModuleHandleA("gdi32.dll");
    if (!gdi32) {
        fprintf(stderr, "[LOS] SetGdiGuard: gdi32.dll not loaded\n");
        return;
    }

    // GDI 函数列表
    static const char* gdiFuncNames[GDI_HOOK_COUNT] = {
        "BitBlt", "StretchBlt", "TextOutA", "TextOutW",
        "DrawTextA", "DrawTextW", "Polyline", "Rectangle",
        "FillRect", "SetPixelV"
    };

    if (enable && !g_gdiGuardEnabled) {
        // 安装 hook
        int hookCount = 0;
        for (int i = 0; i < GDI_HOOK_COUNT; i++) {
            void* addr = (void*)GetProcAddress(gdi32, gdiFuncNames[i]);
            if (!addr) continue;

            g_gdiHooks[hookCount].funcName = gdiFuncNames[i];
            g_gdiHooks[hookCount].origAddr = addr;

            // 计算需要 patch 的长度（至少覆盖 3 字节的 xor eax,eax; ret）
            int patchLen = 0;
            while (patchLen < 3) {
                patchLen += x64_insn_len((BYTE*)addr + patchLen);
            }
            if (patchLen > 16) continue;

            // 保存原始字节
            std::memcpy(g_gdiHooks[hookCount].origBytes, addr, patchLen);
            g_gdiHooks[hookCount].patchLen = patchLen;

            // 写入 xor eax,eax; ret + NOP 填充
            DWORD old;
            VirtualProtect(addr, patchLen, PAGE_EXECUTE_READWRITE, &old);
            std::memcpy(addr, GDI_PATCH_BYTES, 3);
            // 剩余字节用 NOP 填充
            for (int j = 3; j < patchLen; j++) {
                ((BYTE*)addr)[j] = 0x90; // NOP
            }
            VirtualProtect(addr, patchLen, old, &old);

            hookCount++;
        }
        g_gdiGuardEnabled = true;
        fprintf(stderr, "[LOS] SetGdiGuard: enabled, hooked %d GDI functions\n", hookCount);
    } else if (!enable && g_gdiGuardEnabled) {
        // 卸载 hook — 恢复原始字节
        for (int i = 0; i < GDI_HOOK_COUNT; i++) {
            if (g_gdiHooks[i].origAddr && g_gdiHooks[i].patchLen > 0) {
                DWORD old;
                VirtualProtect(g_gdiHooks[i].origAddr, g_gdiHooks[i].patchLen, PAGE_EXECUTE_READWRITE, &old);
                std::memcpy(g_gdiHooks[i].origAddr, g_gdiHooks[i].origBytes, g_gdiHooks[i].patchLen);
                VirtualProtect(g_gdiHooks[i].origAddr, g_gdiHooks[i].patchLen, old, &old);

                g_gdiHooks[i].origAddr = nullptr;
                g_gdiHooks[i].patchLen = 0;
            }
        }
        g_gdiGuardEnabled = false;
        fprintf(stderr, "[LOS] SetGdiGuard: disabled, all GDI hooks removed\n");
    }

    // 返回 Boolean true
    if (g_jsniClass) {
        jclass boolCls2 = env->FindClass("java/lang/Boolean");
        if (boolCls2 && !env->ExceptionCheck()) {
            jfieldID trueField = env->GetStaticFieldID(boolCls2, "TRUE", "Ljava/lang/Boolean;");
            if (trueField) {
                jobject trueVal = env->GetStaticObjectField(boolCls2, trueField);
                env->SetStaticObjectField(g_jsniClass, g_jsni_result, trueVal);
                env->DeleteLocalRef(trueVal);
            }
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// ==================== OpenGL Hook (OutOfScreen 渲染防御) ====================

typedef void (WINAPI *glClearFn)(unsigned int);
typedef void (WINAPI *glDrawElementsFn)(unsigned int, int, unsigned int, const void*);
typedef void (WINAPI *glDrawArraysFn)(unsigned int, int, int);
typedef void (WINAPI *glFlushFn)(void);
typedef void (WINAPI *glFinishFn)(void);
static glClearFn g_orig_glClear = nullptr;
static glDrawElementsFn g_orig_glDrawElements = nullptr;
static glDrawArraysFn g_orig_glDrawArrays = nullptr;
static glFlushFn g_orig_glFlush = nullptr;
static glFinishFn g_orig_glFinish = nullptr;
static volatile bool g_renderGuardEnabled = false;
// g_inNormalRender 已在 poll_jsni 之前的全局区声明（line 260）
// LOS 自身 OutOfScreen 渲染标志：true 时放行 LOS 的 glClear + draw calls
static volatile bool g_inLosRender = false;

void WINAPI hook_glClear(unsigned int mask) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) {
        return;
    }
    if (g_orig_glClear) {
        g_orig_glClear(mask);
    }
}

void WINAPI hook_glDrawElements(unsigned int mode, int count, unsigned int type, const void* indices) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) {
        return;
    }
    if (g_orig_glDrawElements) {
        g_orig_glDrawElements(mode, count, type, indices);
    }
}

void WINAPI hook_glDrawArrays(unsigned int mode, int first, int count) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) {
        return;
    }
    if (g_orig_glDrawArrays) {
        g_orig_glDrawArrays(mode, first, count);
    }
}

// 拦截 glFlush — 无论对方是否 NativeHook glDraw*，最终都要 flush 到 GPU
void WINAPI hook_glFlush(void) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) {
        return;
    }
    if (g_orig_glFlush) {
        g_orig_glFlush();
    }
}

// 拦截 glFinish — 同上，作为 flush 的备用拦截点
void WINAPI hook_glFinish(void) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) {
        return;
    }
    if (g_orig_glFinish) {
        g_orig_glFinish();
    }
}

// ==================== OpenGL 扩展函数 Hook (GL 1.2+，通过 wglGetProcAddress 获取) ====================
// 这些函数不在 opengl32.dll 中导出，对方可能通过它们绕过 GL 1.1 hook

typedef void (WINAPI *glDrawRangeElementsFn)(unsigned int, unsigned int, unsigned int, int, unsigned int, const void*);
typedef void (WINAPI *glDrawArraysInstancedFn)(unsigned int, int, int, int);
typedef void (WINAPI *glDrawElementsInstancedFn)(unsigned int, int, unsigned int, const void*, int);
typedef void (WINAPI *glMultiDrawArraysFn)(unsigned int, const int*, const int*, int);
typedef void (WINAPI *glMultiDrawElementsFn)(unsigned int, const int*, unsigned int, const void* const*, int);
typedef void (WINAPI *glBlitFramebufferFn)(int, int, int, int, int, int, int, int, unsigned int, unsigned int);
// PROC 类型用于 wglGetProcAddress
typedef void* (WINAPI *wglGetProcAddressFn)(const char*);

static glDrawRangeElementsFn g_orig_glDrawRangeElements = nullptr;
static glDrawArraysInstancedFn g_orig_glDrawArraysInstanced = nullptr;
static glDrawElementsInstancedFn g_orig_glDrawElementsInstanced = nullptr;
static glMultiDrawArraysFn g_orig_glMultiDrawArrays = nullptr;
static glMultiDrawElementsFn g_orig_glMultiDrawElements = nullptr;
static glBlitFramebufferFn g_orig_glBlitFramebuffer = nullptr;
static wglGetProcAddressFn g_orig_wglGetProcAddress = nullptr;

// 已 hook 的扩展函数地址表，避免重复 hook
static std::map<void*, bool> g_hookedExtAddrs;

void WINAPI hook_glDrawRangeElements(unsigned int mode, unsigned int start, unsigned int end, int count, unsigned int type, const void* indices) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) return;
    if (g_orig_glDrawRangeElements) g_orig_glDrawRangeElements(mode, start, end, count, type, indices);
}

void WINAPI hook_glDrawArraysInstanced(unsigned int mode, int first, int count, int instancecount) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) return;
    if (g_orig_glDrawArraysInstanced) g_orig_glDrawArraysInstanced(mode, first, count, instancecount);
}

void WINAPI hook_glDrawElementsInstanced(unsigned int mode, int count, unsigned int type, const void* indices, int instancecount) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) return;
    if (g_orig_glDrawElementsInstanced) g_orig_glDrawElementsInstanced(mode, count, type, indices, instancecount);
}

void WINAPI hook_glMultiDrawArrays(unsigned int mode, const int* first, const int* count, int drawcount) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) return;
    if (g_orig_glMultiDrawArrays) g_orig_glMultiDrawArrays(mode, first, count, drawcount);
}

void WINAPI hook_glMultiDrawElements(unsigned int mode, const int* count, unsigned int type, const void* const* indices, int drawcount) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) return;
    if (g_orig_glMultiDrawElements) g_orig_glMultiDrawElements(mode, count, type, indices, drawcount);
}

void WINAPI hook_glBlitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1, unsigned int mask, unsigned int filter) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) return;
    if (g_orig_glBlitFramebuffer) g_orig_glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
}

// 对已知扩展函数安装 hook（通过 wglGetProcAddress 获取地址）
static void hookKnownExtFunc(HMODULE opengl32) {
    if (!opengl32) return;
    // 获取 wglGetProcAddress 的原始地址
    void* wglGetProcAddr = (void*)GetProcAddress(opengl32, "wglGetProcAddress");
    if (!wglGetProcAddr) return;

    // 已知扩展绘制函数名列表
    static const char* extFuncNames[] = {
        "glDrawRangeElements",
        "glDrawArraysInstanced",
        "glDrawElementsInstanced",
        "glMultiDrawArrays",
        "glMultiDrawElements",
        "glBlitFramebuffer",
        "glDrawRangeElementsBaseVertex",
        "glDrawElementsBaseVertex",
        "glDrawArraysInstancedBaseInstance",
        "glDrawElementsInstancedBaseInstance",
        "glDrawElementsInstancedBaseVertex",
        "glDrawElementsInstancedBaseVertexBaseInstance",
        "glDrawArraysIndirect",
        "glDrawElementsIndirect",
        "glMultiDrawArraysIndirect",
        "glMultiDrawElementsIndirect"
    };

    for (const char* name : extFuncNames) {
        // 通过 wglGetProcAddress 获取扩展函数地址
        typedef void* (WINAPI *WglGetProcFn)(const char*);
        WglGetProcFn wglGet = (WglGetProcFn)wglGetProcAddr;
        void* addr = wglGet(name);
        if (!addr) continue;
        if (g_hookedExtAddrs.find(addr) != g_hookedExtAddrs.end()) continue; // 已 hook

        // 根据函数名选择对应的 hook 函数和原始指针
        void* hookFn = nullptr;
        void** origPtr = nullptr;

        if (std::strcmp(name, "glDrawRangeElements") == 0) {
            hookFn = (void*)&hook_glDrawRangeElements;
            origPtr = (void**)&g_orig_glDrawRangeElements;
        } else if (std::strcmp(name, "glDrawArraysInstanced") == 0) {
            hookFn = (void*)&hook_glDrawArraysInstanced;
            origPtr = (void**)&g_orig_glDrawArraysInstanced;
        } else if (std::strcmp(name, "glDrawElementsInstanced") == 0) {
            hookFn = (void*)&hook_glDrawElementsInstanced;
            origPtr = (void**)&g_orig_glDrawElementsInstanced;
        } else if (std::strcmp(name, "glMultiDrawArrays") == 0) {
            hookFn = (void*)&hook_glMultiDrawArrays;
            origPtr = (void**)&g_orig_glMultiDrawArrays;
        } else if (std::strcmp(name, "glMultiDrawElements") == 0) {
            hookFn = (void*)&hook_glMultiDrawElements;
            origPtr = (void**)&g_orig_glMultiDrawElements;
        } else if (std::strcmp(name, "glBlitFramebuffer") == 0) {
            hookFn = (void*)&hook_glBlitFramebuffer;
            origPtr = (void**)&g_orig_glBlitFramebuffer;
        } else {
            // 对于未实现专门 hook 的函数，使用通用的"返回空"hook
            // 这些函数都是 void 返回类型，可以用 glFinish 的 hook（返回 void，无参数）
            // 但签名不同，直接 hook 会崩溃。跳过这些函数。
            continue;
        }

        if (MH_CreateHook(addr, hookFn, origPtr) == MH_OK) {
            MH_EnableHook(addr);
            g_hookedExtAddrs[addr] = true;
            fprintf(stderr, "[LOS] SetRenderGuard: hooked ext func %s at %p\n", name, addr);
        }
    }
}

// ==================== glfwSwapBuffers Hook（融合 taichi_hook.c）====================
// 对方在 glfwSwapBuffers 之前调用 TaiChiRenderBridge.beforeSwap() 渲染
// 我们 hook glfwSwapBuffers，不调用 trampoline（跳过对方的 hook），而是：
// 1. 通过 JNI 调用对方的 beforeSwap()（让对方渲染，被 GL hook 拦截）
// 2. 通过 JNI 调用 restoreFramebuffer()（恢复 framebuffer，覆盖污染）
// 3. 调用原始 glfwSwapBuffers（swap，显示恢复后的内容）
static HMODULE findGlfwModule(); // 前向声明
typedef void (WINAPI *glfwSwapBuffersFn)(void* window);
static glfwSwapBuffersFn g_orig_glfwSwapBuffers = nullptr;

// 保存 glfwSwapBuffers 的原始字节（在对方 hook 之前保存）
static BYTE* g_glfwSwapBuffersAddr = nullptr;
static BYTE g_glfwSwapBuffersOriginalBytes[14];
static bool g_glfwSwapBuffersSaved = false;

// 调用原始 glfwSwapBuffers（恢复原始字节，调用，重新安装 hook）
static void callOriginalGlfwSwapBuffers(void* window) {
    if (!g_glfwSwapBuffersSaved || !g_glfwSwapBuffersAddr) return;

    // 保存当前字节（我们的 hook + 对方的 hook）
    BYTE currentBytes[14];
    memcpy(currentBytes, g_glfwSwapBuffersAddr, 14);

    // 恢复原始字节（跳过我们的 hook 和对方的 hook）
    DWORD oldProtect;
    VirtualProtect(g_glfwSwapBuffersAddr, 14, PAGE_EXECUTE_READWRITE, &oldProtect);
    memcpy(g_glfwSwapBuffersAddr, g_glfwSwapBuffersOriginalBytes, 14);
    VirtualProtect(g_glfwSwapBuffersAddr, 14, oldProtect, &oldProtect);

    // 调用原始 glfwSwapBuffers
    typedef void (WINAPI *glfwSwapBuffersFn)(void*);
    ((glfwSwapBuffersFn)g_glfwSwapBuffersAddr)(window);

    // 恢复我们的 hook
    VirtualProtect(g_glfwSwapBuffersAddr, 14, PAGE_EXECUTE_READWRITE, &oldProtect);
    memcpy(g_glfwSwapBuffersAddr, currentBytes, 14);
    VirtualProtect(g_glfwSwapBuffersAddr, 14, oldProtect, &oldProtect);
}

// 保存 glfwSwapBuffers 的原始字节（在对方 hook 之前调用）
static void saveGlfwSwapBuffersBytes() {
    if (g_glfwSwapBuffersSaved) return;
    HMODULE hGlfw = findGlfwModule();
    if (!hGlfw) return;
    void* addr = (void*)GetProcAddress(hGlfw, "glfwSwapBuffers");
    if (!addr) return;
    g_glfwSwapBuffersAddr = (BYTE*)addr;
    memcpy(g_glfwSwapBuffersOriginalBytes, g_glfwSwapBuffersAddr, 14);
    g_glfwSwapBuffersSaved = true;
    fprintf(stderr, "[LOS] saveGlfwSwapBuffersBytes: saved original bytes at %p\n", addr);
}

void WINAPI hook_glfwSwapBuffers(void* window) {
    if (g_renderGuardEnabled && !g_inNormalRender && g_jvm && g_glfwSwapBuffersSaved) {
        // 通过 JNI 调用对方的 beforeSwap() 和 restoreFramebuffer()
        JNIEnv* env = nullptr;
        bool attached = false;
        jint status = g_jvm->GetEnv((void**)&env, JNI_VERSION_1_8);
        if (status == JNI_EDETACHED) {
            if (g_jvm->AttachCurrentThread((void**)&env, nullptr) == JNI_OK) {
                attached = true;
            }
        }

        if (env) {
            // 1. 调用对方的 TaiChiRenderBridge.beforeSwap()（让对方渲染，被 GL hook 拦截）
            jclass bridgeClass = env->FindClass("com/ryjs/reflection/client/render/TaiChiRenderBridge");
            if (bridgeClass) {
                jmethodID beforeSwap = env->GetStaticMethodID(bridgeClass, "beforeSwap", "()V");
                if (beforeSwap) {
                    env->CallStaticVoidMethod(bridgeClass, beforeSwap);
                    if (env->ExceptionCheck()) env->ExceptionClear();
                }
                env->DeleteLocalRef(bridgeClass);
            }

            // 2. 调用 LxEntityRenderer.restoreFramebuffer()（恢复 framebuffer，覆盖污染）
            jclass rendererClass = env->FindClass("com/lx/loveofszh/renderer/LxEntityRenderer");
            if (rendererClass) {
                jmethodID restore = env->GetStaticMethodID(rendererClass, "restoreFramebuffer", "()V");
                if (restore) {
                    env->CallStaticVoidMethod(rendererClass, restore);
                    if (env->ExceptionCheck()) env->ExceptionClear();
                }
                env->DeleteLocalRef(rendererClass);
            }
        }

        if (attached) {
            g_jvm->DetachCurrentThread();
        }

        // 3. 调用原始 glfwSwapBuffers（swap，显示恢复后的内容）
        callOriginalGlfwSwapBuffers(window);
    } else {
        // 非防御状态：直接调用 trampoline（对方的 hook 会执行 beforeSwap() 和 swap）
        if (g_orig_glfwSwapBuffers) {
            g_orig_glfwSwapBuffers(window);
        }
    }

    // 确保标志被重置
    g_inLosRender = false;
}

// 查找 GLFW 模块（glfw.dll / glfw3.dll / lwjgl_glfw.dll）
static HMODULE findGlfwModule() {
    HMODULE hGlfw = GetModuleHandleA("glfw.dll");
    if (!hGlfw) hGlfw = GetModuleHandleA("glfw3.dll");
    if (!hGlfw) hGlfw = GetModuleHandleA("lwjgl_glfw.dll");
    if (!hGlfw) {
        // 枚举进程模块查找 GLFW
        HMODULE mods[512];
        DWORD cb;
        if (K32EnumProcessModules(GetCurrentProcess(), mods, sizeof(mods), &cb)) {
            for (DWORD i = 0; i < cb / sizeof(HMODULE); i++) {
                char name[MAX_PATH];
                if (GetModuleFileNameA(mods[i], name, MAX_PATH)) {
                    if (strstr(name, "glfw") || strstr(name, "GLFW")) {
                        hGlfw = mods[i];
                        break;
                    }
                }
            }
        }
    }
    return hGlfw;
}

// hook wglGetProcAddress — 动态拦截对方获取的扩展函数
void* WINAPI hook_wglGetProcAddress(const char* name) {
    if (!g_orig_wglGetProcAddress) return nullptr;
    void* addr = g_orig_wglGetProcAddress(name);
    if (!addr) return nullptr;

    // 检查是否已 hook
    if (g_hookedExtAddrs.find(addr) != g_hookedExtAddrs.end()) {
        return addr; // 已 hook，返回地址（对方调用时会触发我们的 hook）
    }

    // 对已知的绘制函数安装 hook
    void* hookFn = nullptr;
    void** origPtr = nullptr;

    if (std::strcmp(name, "glDrawRangeElements") == 0) {
        hookFn = (void*)&hook_glDrawRangeElements;
        origPtr = (void**)&g_orig_glDrawRangeElements;
    } else if (std::strcmp(name, "glDrawArraysInstanced") == 0) {
        hookFn = (void*)&hook_glDrawArraysInstanced;
        origPtr = (void**)&g_orig_glDrawArraysInstanced;
    } else if (std::strcmp(name, "glDrawElementsInstanced") == 0) {
        hookFn = (void*)&hook_glDrawElementsInstanced;
        origPtr = (void**)&g_orig_glDrawElementsInstanced;
    } else if (std::strcmp(name, "glMultiDrawArrays") == 0) {
        hookFn = (void*)&hook_glMultiDrawArrays;
        origPtr = (void**)&g_orig_glMultiDrawArrays;
    } else if (std::strcmp(name, "glMultiDrawElements") == 0) {
        hookFn = (void*)&hook_glMultiDrawElements;
        origPtr = (void**)&g_orig_glMultiDrawElements;
    } else if (std::strcmp(name, "glBlitFramebuffer") == 0) {
        hookFn = (void*)&hook_glBlitFramebuffer;
        origPtr = (void**)&g_orig_glBlitFramebuffer;
    }

    if (hookFn && origPtr) {
        if (MH_CreateHook(addr, hookFn, origPtr) == MH_OK) {
            MH_EnableHook(addr);
            g_hookedExtAddrs[addr] = true;
            fprintf(stderr, "[LOS] wglGetProcAddress hook: %s at %p\n", name, addr);
        }
    }

    return addr;
}

/**
 * SetRenderGuard — 开关 OutOfScreen 渲染防御（Native hook 方式）。
 * args[0] = Boolean (true=开启, false=关闭)
 *
 * 启用时用 MinHook hook OpenGL 的 glClear 函数。
 * 配合 SetNormalRender 使用：正常渲染管线中设置 g_inNormalRender=true，
 * OutOfScreen 渲染时 g_inNormalRender=false，glClear 被跳过。
 */
static void jsni_handle_SetRenderGuard(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    jclass boolCls = env->GetObjectClass(valObj);
    jmethodID boolValue = boolCls ? env->GetMethodID(boolCls, "booleanValue", "()Z") : nullptr;
    bool enable = false;
    if (boolValue) {
        enable = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
    }
    env->DeleteLocalRef(valObj);
    if (boolCls) env->DeleteLocalRef(boolCls);
    if (env->ExceptionCheck()) env->ExceptionClear();

    HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
    if (!opengl32) {
        fprintf(stderr, "[LOS] SetRenderGuard: opengl32.dll not loaded\n");
        return;
    }

    if (enable && !g_renderGuardEnabled) {
        if (MH_Initialize() != MH_OK && MH_Initialize() != MH_ERROR_ALREADY_INITIALIZED) {
            fprintf(stderr, "[LOS] SetRenderGuard: MH_Initialize failed\n");
            return;
        }

        // Hook glClear
        void* glClearAddr = (void*)GetProcAddress(opengl32, "glClear");
        if (!glClearAddr) {
            fprintf(stderr, "[LOS] SetRenderGuard: glClear not found\n");
            return;
        }
        BYTE glClearPristine[16];
        std::memcpy(glClearPristine, (BYTE*)glClearAddr, 16);
        if (MH_CreateHook(glClearAddr, &hook_glClear, (LPVOID*)&g_orig_glClear) != MH_OK) {
            fprintf(stderr, "[LOS] SetRenderGuard: MH_CreateHook glClear failed\n");
            return;
        }
        if (MH_EnableHook(glClearAddr) != MH_OK) {
            fprintf(stderr, "[LOS] SetRenderGuard: MH_EnableHook glClear failed\n");
            return;
        }
        guard_register_hook("glClear", glClearAddr, glClearPristine, 16, true);

        // Hook glDrawElements
        void* glDrawElementsAddr = (void*)GetProcAddress(opengl32, "glDrawElements");
        if (glDrawElementsAddr) {
            if (MH_CreateHook(glDrawElementsAddr, &hook_glDrawElements, (LPVOID*)&g_orig_glDrawElements) == MH_OK) {
                MH_EnableHook(glDrawElementsAddr);
            }
        }

        // Hook glDrawArrays
        void* glDrawArraysAddr = (void*)GetProcAddress(opengl32, "glDrawArrays");
        if (glDrawArraysAddr) {
            if (MH_CreateHook(glDrawArraysAddr, &hook_glDrawArrays, (LPVOID*)&g_orig_glDrawArrays) == MH_OK) {
                MH_EnableHook(glDrawArraysAddr);
            }
        }

        // Hook glFlush — 拦截最终 GPU 提交（无论对方是否 NativeHook glDraw*）
        void* glFlushAddr = (void*)GetProcAddress(opengl32, "glFlush");
        if (glFlushAddr) {
            if (MH_CreateHook(glFlushAddr, &hook_glFlush, (LPVOID*)&g_orig_glFlush) == MH_OK) {
                MH_EnableHook(glFlushAddr);
            }
        }

        // Hook glFinish — 拦截最终 GPU 提交（备用）
        void* glFinishAddr = (void*)GetProcAddress(opengl32, "glFinish");
        if (glFinishAddr) {
            if (MH_CreateHook(glFinishAddr, &hook_glFinish, (LPVOID*)&g_orig_glFinish) == MH_OK) {
                MH_EnableHook(glFinishAddr);
            }
        }

        // Hook wglGetProcAddress — 动态拦截对方获取的扩展函数
        void* wglGetProcAddr = (void*)GetProcAddress(opengl32, "wglGetProcAddress");
        if (wglGetProcAddr) {
            if (MH_CreateHook(wglGetProcAddr, &hook_wglGetProcAddress, (LPVOID*)&g_orig_wglGetProcAddress) == MH_OK) {
                MH_EnableHook(wglGetProcAddr);
            }
        }

        // 主动 hook 已知的扩展绘制函数（通过 wglGetProcAddress 获取地址）
        // 注意：此时 g_renderGuardEnabled=false，wglGetProcAddress hook 不会拦截
        // 但 hookKnownExtFunc 直接调用原始 wglGetProcAddress，不经过 hook
        hookKnownExtFunc(opengl32);

        // Hook glfwSwapBuffers — 融合 taichi_hook.c 的功能
        // 对方在 glfwSwapBuffers 之前调用 beforeSwap() 渲染
        // 我们 hook 确保标志重置，配合 Mixin 在 beforeSwap() RETURN 时恢复 framebuffer
        saveGlfwSwapBuffersBytes(); // 确保 GLFW 已加载时保存原始字节
        HMODULE hGlfw = findGlfwModule();
        if (hGlfw) {
            void* glfwSwapBuffersAddr = (void*)GetProcAddress(hGlfw, "glfwSwapBuffers");
            if (glfwSwapBuffersAddr) {
                if (MH_CreateHook(glfwSwapBuffersAddr, &hook_glfwSwapBuffers, (LPVOID*)&g_orig_glfwSwapBuffers) == MH_OK) {
                    MH_EnableHook(glfwSwapBuffersAddr);
                    if (g_glfwSwapBuffersSaved && g_glfwSwapBuffersAddr == (BYTE*)glfwSwapBuffersAddr) {
                        // 原始字节 = 首次加载时 saveGlfwSwapBuffersBytes 抓的真原始（敌方 hook 之前）
                        guard_register_hook("glfwSwapBuffers", glfwSwapBuffersAddr,
                                            g_glfwSwapBuffersOriginalBytes, 14, true);
                    }
                    fprintf(stderr, "[LOS] SetRenderGuard: glfwSwapBuffers hooked at %p\n", glfwSwapBuffersAddr);
                }
            }
        }

        g_renderGuardEnabled = true;
        fprintf(stderr, "[LOS] SetRenderGuard: enabled, GL 1.1 + ext + wglGetProcAddress + glfwSwapBuffers hooked\n");
    } else if (!enable && g_renderGuardEnabled) {
        // 合法解除：GuardCore 自愈必须停手（否则会把 hook 重装回来）
        guard_hook_set_armed("glClear", false);
        guard_hook_set_armed("glfwSwapBuffers", false);
        void* glClearAddr = (void*)GetProcAddress(opengl32, "glClear");
        if (glClearAddr) MH_DisableHook(glClearAddr);
        void* glDrawElementsAddr = (void*)GetProcAddress(opengl32, "glDrawElements");
        if (glDrawElementsAddr) MH_DisableHook(glDrawElementsAddr);
        void* glDrawArraysAddr = (void*)GetProcAddress(opengl32, "glDrawArrays");
        if (glDrawArraysAddr) MH_DisableHook(glDrawArraysAddr);
        void* glFlushAddr = (void*)GetProcAddress(opengl32, "glFlush");
        if (glFlushAddr) MH_DisableHook(glFlushAddr);
        void* glFinishAddr = (void*)GetProcAddress(opengl32, "glFinish");
        if (glFinishAddr) MH_DisableHook(glFinishAddr);
        // 恢复 wglGetProcAddress
        void* wglGetProcAddr = (void*)GetProcAddress(opengl32, "wglGetProcAddress");
        if (wglGetProcAddr) MH_DisableHook(wglGetProcAddr);
        // 恢复 glfwSwapBuffers
        HMODULE hGlfw = findGlfwModule();
        if (hGlfw) {
            void* glfwSwapBuffersAddr = (void*)GetProcAddress(hGlfw, "glfwSwapBuffers");
            if (glfwSwapBuffersAddr) MH_DisableHook(glfwSwapBuffersAddr);
        }
        g_orig_glfwSwapBuffers = nullptr;
        // 恢复所有已 hook 的扩展函数
        for (auto& pair : g_hookedExtAddrs) {
            MH_DisableHook(pair.first);
        }
        g_hookedExtAddrs.clear();
        // 清空原始指针
        g_orig_glDrawRangeElements = nullptr;
        g_orig_glDrawArraysInstanced = nullptr;
        g_orig_glDrawElementsInstanced = nullptr;
        g_orig_glMultiDrawArrays = nullptr;
        g_orig_glMultiDrawElements = nullptr;
        g_orig_glBlitFramebuffer = nullptr;
        g_renderGuardEnabled = false;
        fprintf(stderr, "[LOS] SetRenderGuard: disabled, all OpenGL hooks removed\n");
    }

    if (g_jsniClass) {
        jclass boolCls2 = env->FindClass("java/lang/Boolean");
        if (boolCls2 && !env->ExceptionCheck()) {
            jfieldID trueField = env->GetStaticFieldID(boolCls2, "TRUE", "Ljava/lang/Boolean;");
            if (trueField) {
                jobject trueVal = env->GetStaticObjectField(boolCls2, trueField);
                env->SetStaticObjectField(g_jsniClass, g_jsni_result, trueVal);
                env->DeleteLocalRef(trueVal);
            }
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

/**
 * SetNormalRender — 设置正常渲染管线标志。
 * args[0] = Boolean (true=正常渲染中, false=非正常渲染)
 *
 * 在 LevelRenderer.renderLevel 开始时设置 true，结束时设置 false。
 * 配合 SetRenderGuard 使用：当 g_inNormalRender=false 时，glClear 被跳过。
 */
static void jsni_handle_SetNormalRender(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    jclass boolCls = env->GetObjectClass(valObj);
    jmethodID boolValue = boolCls ? env->GetMethodID(boolCls, "booleanValue", "()Z") : nullptr;
    bool inNormal = false;
    if (boolValue) {
        inNormal = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
    }
    env->DeleteLocalRef(valObj);
    if (boolCls) env->DeleteLocalRef(boolCls);
    if (env->ExceptionCheck()) env->ExceptionClear();

    g_inNormalRender = inNormal;
}

/**
 * NativeGlClear — 直接调用原始 glClear，绕过 hook 拦截。
 * args[0] = Integer (GL clear mask, e.g. 256 = GL_DEPTH_BUFFER_BIT)
 *
 * 供 LOS 自身的 OutOfScreen 渲染使用：当 SetRenderGuard 开启后，外部 Java 层
 * 的 RenderSystem.clear 会被 hook_glClear 拦截，但 LOS 通过此命令直接调用
 * g_orig_glClear，确保 LxEntity 的 OutOfScreen 渲染不受影响。
 */
static void jsni_handle_NativeGlClear(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    jclass intCls = env->GetObjectClass(valObj);
    jmethodID intValue = intCls ? env->GetMethodID(intCls, "intValue", "()I") : nullptr;
    unsigned int mask = 0;
    if (intValue) {
        mask = (unsigned int) env->CallIntMethod(valObj, intValue);
    }
    env->DeleteLocalRef(valObj);
    if (intCls) env->DeleteLocalRef(intCls);
    if (env->ExceptionCheck()) env->ExceptionClear();

    // 直接调用原始 glClear（绕过 hook_glClear 拦截）
    if (g_orig_glClear) {
        g_orig_glClear(mask);
    } else {
        // hook 未安装时，直接从 opengl32.dll 获取并调用
        HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
        if (opengl32) {
            typedef void (WINAPI *glClearFn)(unsigned int);
            glClearFn fn = (glClearFn)GetProcAddress(opengl32, "glClear");
            if (fn) fn(mask);
        }
    }
}

/**
 * BeginLosRender — 标记 LOS 自身 OutOfScreen 渲染开始。
 *
 * 仅设置 g_inLosRender=true，使 hook 放行 LOS 的 glClear/glDrawElements/glDrawArrays。
 * 不在 native 端调用 glClear — poller 线程无 OpenGL context，调用会抛异常。
 * 由 Java 端调用 RenderSystem.clear，hook 会因 g_inLosRender=true 而放行。
 *
 * 调用序列：BeginLosRender → RenderSystem.clear → renderer.render() → EndLosRender
 */
static void jsni_handle_BeginLosRender(JNIEnv* env, jobjectArray args, jint argCount) {
    g_inLosRender = true;
}

/**
 * EndLosRender — 标记 LOS 自身 OutOfScreen 渲染结束。
 *
 * 设置 g_inLosRender=false，恢复 hook 拦截状态。
 * 必须在 BeginLosRender 之后、renderer.render() 之后调用。
 */
static void jsni_handle_EndLosRender(JNIEnv* env, jobjectArray args, jint argCount) {
    g_inLosRender = false;
}

/**
 * NativeGlFlush — LOS 渲染完成后 flush 到 GPU。
 *
 * 在 g_inLosRender=true 时调用，hook_glFlush 会放行。
 * 确保 LOS 的渲染内容在 EndLosRender 之前被提交到 GPU。
 */
static void jsni_handle_NativeGlFlush(JNIEnv* env, jobjectArray args, jint argCount) {
    if (g_orig_glFlush) {
        g_orig_glFlush();
    }
}

// ==================== LxEntity Native GL 直接渲染实现 ====================
// GDI+ 用于 PNG 解码（windows.h 已在文件头部包含）
#ifdef min
#undef min
#endif
#ifdef max
#undef max
#endif
#include <gdiplus.h>
#pragma comment(lib, "gdiplus.lib")
#pragma comment(lib, "ole32.lib")
#include <cmath>
#include <cstdint>

// ---- OpenGL 常量（自行定义，避免引入 GL/gl.h）----
#define LX_GL_ARRAY_BUFFER                 0x8892u
#define LX_GL_ELEMENT_ARRAY_BUFFER         0x8893u
#define LX_GL_STATIC_DRAW                  0x88E4u
#define LX_GL_FLOAT                        0x1406u
#define LX_GL_TRIANGLES                    0x0004u
#define LX_GL_DEPTH_TEST                   0x0B71u
#define LX_GL_BLEND                        0x0BE2u
#define LX_GL_TEXTURE_2D                   0x0DE1u
#define LX_GL_TEXTURE0                     0x84C0u
#define LX_GL_ACTIVE_TEXTURE               0x84E0u
#define LX_GL_RGBA                         0x1908u
#define LX_GL_UNSIGNED_BYTE                0x1401u
#define LX_GL_UNSIGNED_INT                 0x1405u
#define LX_GL_NEAREST                      0x2600u
#define LX_GL_TEXTURE_MIN_FILTER           0x2801u
#define LX_GL_TEXTURE_MAG_FILTER           0x2800u
#define LX_GL_TEXTURE_WRAP_S               0x2802u
#define LX_GL_TEXTURE_WRAP_T               0x2803u
#define LX_GL_CLAMP_TO_EDGE                0x812Fu
#define LX_GL_COMPILE_STATUS               0x8B81u
#define LX_GL_LINK_STATUS                  0x8B82u
#define LX_GL_VERTEX_SHADER                0x8B31u
#define LX_GL_FRAGMENT_SHADER              0x8B30u
#define LX_GL_CURRENT_PROGRAM              0x8B8Du
#define LX_GL_ARRAY_BUFFER_BINDING         0x8894u
#define LX_GL_VERTEX_ARRAY_BINDING         0x85B5u
#define LX_GL_TEXTURE_BINDING_2D           0x8069u
#define LX_GL_VIEWPORT                     0x0BA2u
#define LX_GL_SCISSOR_TEST                 0x0C11u
#define LX_GL_CULL_FACE                    0x0B44u
#define LX_GL_DEPTH_WRITEMASK              0x0B72u   // GL_DEPTH_WRITEMASK（此前 0x88ED 非法 → GL_INVALID_ENUM）
#define LX_GL_SRC_ALPHA                    0x0302u
#define LX_GL_ONE_MINUS_SRC_ALPHA          0x0303u
#define LX_GL_BLEND_SRC_RGB                0x80C1u   // GL_BLEND_SRC_RGB（此前 0x80C0 实为 DST）
#define LX_GL_BLEND_DST_RGB                0x80C0u   // GL_BLEND_DST_RGB（此前 0x80C8 非法 → GL_INVALID_ENUM）
#define LX_GL_DRAW_BUFFER                  0x0C01u
#define LX_GL_FRONT                        0x0404u
#define LX_GL_BACK                         0x0405u

// ---- OpenGL 函数指针类型 ----
typedef void (WINAPI *PFN_lxGenVertexArrays)(LxGLuint, LxGLuint*);
typedef void (WINAPI *PFN_lxBindVertexArray)(LxGLuint);
typedef void (WINAPI *PFN_lxGenBuffers)(LxGLuint, LxGLuint*);
typedef void (WINAPI *PFN_lxBindBuffer)(LxGLuint, LxGLuint);
typedef void (WINAPI *PFN_lxBufferData)(LxGLuint, LxGLsizeiptr, const void*, LxGLuint);
typedef LxGLuint (WINAPI *PFN_lxCreateShader)(LxGLuint);
typedef void (WINAPI *PFN_lxShaderSource)(LxGLuint, LxGLsizei, const LxGLchar* const*, const LxGLint*);
typedef void (WINAPI *PFN_lxCompileShader)(LxGLuint);
typedef void (WINAPI *PFN_lxGetShaderiv)(LxGLuint, LxGLuint, LxGLint*);
typedef void (WINAPI *PFN_lxGetShaderInfoLog)(LxGLuint, LxGLsizei, LxGLsizei*, LxGLchar*);
typedef void (WINAPI *PFN_lxDeleteShader)(LxGLuint);
typedef LxGLuint (WINAPI *PFN_lxCreateProgram)(void);
typedef void (WINAPI *PFN_lxAttachShader)(LxGLuint, LxGLuint);
typedef void (WINAPI *PFN_lxLinkProgram)(LxGLuint);
typedef void (WINAPI *PFN_lxGetProgramiv)(LxGLuint, LxGLuint, LxGLint*);
typedef void (WINAPI *PFN_lxGetProgramInfoLog)(LxGLuint, LxGLsizei, LxGLsizei*, LxGLchar*);
typedef void (WINAPI *PFN_lxUseProgram)(LxGLuint);
typedef LxGLint (WINAPI *PFN_lxGetUniformLocation)(LxGLuint, const LxGLchar*);
typedef void (WINAPI *PFN_lxUniformMatrix4fv)(LxGLint, LxGLsizei, LxGLboolean, const LxGLfloat*);
typedef void (WINAPI *PFN_lxUniform1i)(LxGLint, LxGLint);
typedef void (WINAPI *PFN_lxEnableVertexAttribArray)(LxGLuint);
typedef void (WINAPI *PFN_lxVertexAttribPointer)(LxGLuint, LxGLint, LxGLuint, LxGLboolean, LxGLsizei, const void*);
typedef void (WINAPI *PFN_lxDisableVertexAttribArray)(LxGLuint);
typedef void (WINAPI *PFN_lxActiveTexture)(LxGLuint);
// GL 1.0/1.1（opengl32.dll 直接导出）
typedef void (WINAPI *PFN_lxGetIntegerv)(LxGLuint, LxGLint*);
typedef void (WINAPI *PFN_lxGetBooleanv)(LxGLuint, LxGLboolean*);
typedef LxGLboolean (WINAPI *PFN_lxIsEnabled)(LxGLuint);
typedef void (WINAPI *PFN_lxEnable)(LxGLuint);
typedef void (WINAPI *PFN_lxDisable)(LxGLuint);
typedef void (WINAPI *PFN_lxViewport)(LxGLint, LxGLint, LxGLsizei, LxGLsizei);
typedef void (WINAPI *PFN_lxGenTextures)(LxGLsizei, LxGLuint*);
typedef void (WINAPI *PFN_lxBindTexture)(LxGLuint, LxGLuint);
typedef void (WINAPI *PFN_lxTexImage2D)(LxGLuint, LxGLint, LxGLint, LxGLsizei, LxGLsizei, LxGLint, LxGLuint, LxGLuint, const void*);
typedef void (WINAPI *PFN_lxTexParameteri)(LxGLuint, LxGLuint, LxGLint);
typedef void (WINAPI *PFN_lxDrawElements)(LxGLuint, LxGLsizei, LxGLuint, const void*);
typedef void (WINAPI *PFN_lxDrawElementsInstanced)(LxGLuint, LxGLsizei, LxGLuint, const void*, LxGLsizei);
typedef void (WINAPI *PFN_lxDrawRangeElements)(LxGLuint, LxGLuint, LxGLuint, LxGLsizei, LxGLuint, const void*);
typedef void (WINAPI *PFN_lxDrawArrays)(LxGLuint, LxGLint, LxGLsizei);
typedef void (WINAPI *PFN_lxBlendFunc)(LxGLuint, LxGLuint);
typedef void (WINAPI *PFN_lxDepthMask)(LxGLboolean);
typedef void (WINAPI *PFN_lxDrawBuffer)(LxGLuint);
typedef LxGLuint (WINAPI *PFN_lxGetError)(void);

// ---- OpenGL 函数指针全局缓存 ----
static PFN_lxGenVertexArrays lxGenVertexArrays = nullptr;
static PFN_lxBindVertexArray lxBindVertexArray = nullptr;
static PFN_lxGenBuffers lxGenBuffers = nullptr;
static PFN_lxBindBuffer lxBindBuffer = nullptr;
static PFN_lxBufferData lxBufferData = nullptr;
static PFN_lxCreateShader lxCreateShader = nullptr;
static PFN_lxShaderSource lxShaderSource = nullptr;
static PFN_lxCompileShader lxCompileShader = nullptr;
static PFN_lxGetShaderiv lxGetShaderiv = nullptr;
static PFN_lxGetShaderInfoLog lxGetShaderInfoLog = nullptr;
static PFN_lxDeleteShader lxDeleteShader = nullptr;
static PFN_lxCreateProgram lxCreateProgram = nullptr;
static PFN_lxAttachShader lxAttachShader = nullptr;
static PFN_lxLinkProgram lxLinkProgram = nullptr;
static PFN_lxGetProgramiv lxGetProgramiv = nullptr;
static PFN_lxGetProgramInfoLog lxGetProgramInfoLog = nullptr;
static PFN_lxUseProgram lxUseProgram = nullptr;
static PFN_lxGetUniformLocation lxGetUniformLocation = nullptr;
static PFN_lxUniformMatrix4fv lxUniformMatrix4fv = nullptr;
static PFN_lxUniform1i lxUniform1i = nullptr;
static PFN_lxEnableVertexAttribArray lxEnableVertexAttribArray = nullptr;
static PFN_lxVertexAttribPointer lxVertexAttribPointer = nullptr;
static PFN_lxDisableVertexAttribArray lxDisableVertexAttribArray = nullptr;
static PFN_lxActiveTexture lxActiveTexture = nullptr;
static PFN_lxGetIntegerv lxGetIntegerv = nullptr;
static PFN_lxGetBooleanv lxGetBooleanv = nullptr;
static PFN_lxIsEnabled lxIsEnabled = nullptr;
static PFN_lxEnable lxEnable = nullptr;
static PFN_lxDisable lxDisable = nullptr;
static PFN_lxViewport lxViewport = nullptr;
static PFN_lxGenTextures lxGenTextures = nullptr;
static PFN_lxBindTexture lxBindTexture = nullptr;
static PFN_lxTexImage2D lxTexImage2D = nullptr;
static PFN_lxTexParameteri lxTexParameteri = nullptr;
static PFN_lxDrawElements lxDrawElements = nullptr;
// 敌方 taichi_hook 会 hook opengl32!glDrawElements 并按返回地址在 LOS DLL 拦截，
// 因此额外解析 glDrawElementsInstanced / glDrawRangeElements / glDrawArrays（驱动层真实指针），
// 绘制时优先用这些变体绕过拦截。
static PFN_lxDrawElementsInstanced lxDrawElementsInstanced = nullptr;
static PFN_lxDrawRangeElements lxDrawRangeElements = nullptr;
static PFN_lxDrawArrays lxDrawArrays = nullptr;
static PFN_lxBlendFunc lxBlendFunc = nullptr;
static PFN_lxDepthMask lxDepthMask = nullptr;
static PFN_lxDrawBuffer lxDrawBuffer = nullptr;
static PFN_lxGetError lxGetError = nullptr;
static bool g_lxGlFuncsLoaded = false;

// wglGetProcAddress 的安全包装：对不支持的函数返回 1/2/3（非法指针），
// 直接使用会导致调用无效指针产生 GL_INVALID_ENUM 甚至驱动崩溃。
// 统一过滤 < 0x1000 的返回值，并回退到 opengl32.dll 导出（仅对 GL 1.1 有效）。
typedef void* (WINAPI *LxWglGetProcFn)(const char*);
static void* lxWglSafe(LxWglGetProcFn wglGet, const char* name) {
    void* p = wglGet(name);
    if (p == nullptr || (uintptr_t)p <= 0xFFF) return nullptr;
    return p;
}

// 加载所有需要的 OpenGL 函数指针（仅加载一次，必须在渲染线程调用）
static void lxEnsureGlFuncs() {
    if (g_lxGlFuncsLoaded) return;
    g_lxGlFuncsLoaded = true;

    HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
    if (!opengl32) {
        fprintf(stderr, "[LOS] lxEnsureGlFuncs: opengl32.dll 未加载\n");
        return;
    }

    // wglGetProcAddress — 用于获取 GL 1.2+ 函数（VAO/VBO/Shader 等）
    LxWglGetProcFn wglGet = (LxWglGetProcFn)GetProcAddress(opengl32, "wglGetProcAddress");
    if (!wglGet) {
        fprintf(stderr, "[LOS] lxEnsureGlFuncs: wglGetProcAddress 未找到\n");
        return;
    }

    // 所有 wglGetProcAddress 结果统一经过 lxWglSafe 过滤（< 0x1000 视为无效指针），
    // 避免拿到 1/2/3 这类非法指针后调用产生 GL_INVALID_ENUM / 驱动崩溃。
    lxGenVertexArrays          = (PFN_lxGenVertexArrays)lxWglSafe(wglGet, "glGenVertexArrays");
    lxBindVertexArray          = (PFN_lxBindVertexArray)lxWglSafe(wglGet, "glBindVertexArray");
    lxGenBuffers               = (PFN_lxGenBuffers)lxWglSafe(wglGet, "glGenBuffers");
    lxBindBuffer               = (PFN_lxBindBuffer)lxWglSafe(wglGet, "glBindBuffer");
    lxBufferData               = (PFN_lxBufferData)lxWglSafe(wglGet, "glBufferData");
    lxCreateShader             = (PFN_lxCreateShader)lxWglSafe(wglGet, "glCreateShader");
    lxShaderSource             = (PFN_lxShaderSource)lxWglSafe(wglGet, "glShaderSource");
    lxCompileShader            = (PFN_lxCompileShader)lxWglSafe(wglGet, "glCompileShader");
    lxGetShaderiv              = (PFN_lxGetShaderiv)lxWglSafe(wglGet, "glGetShaderiv");
    lxGetShaderInfoLog         = (PFN_lxGetShaderInfoLog)lxWglSafe(wglGet, "glGetShaderInfoLog");
    lxDeleteShader             = (PFN_lxDeleteShader)lxWglSafe(wglGet, "glDeleteShader");
    lxCreateProgram            = (PFN_lxCreateProgram)lxWglSafe(wglGet, "glCreateProgram");
    lxAttachShader             = (PFN_lxAttachShader)lxWglSafe(wglGet, "glAttachShader");
    lxLinkProgram              = (PFN_lxLinkProgram)lxWglSafe(wglGet, "glLinkProgram");
    lxGetProgramiv             = (PFN_lxGetProgramiv)lxWglSafe(wglGet, "glGetProgramiv");
    lxGetProgramInfoLog        = (PFN_lxGetProgramInfoLog)lxWglSafe(wglGet, "glGetProgramInfoLog");
    lxUseProgram               = (PFN_lxUseProgram)lxWglSafe(wglGet, "glUseProgram");
    lxGetUniformLocation       = (PFN_lxGetUniformLocation)lxWglSafe(wglGet, "glGetUniformLocation");
    lxUniformMatrix4fv         = (PFN_lxUniformMatrix4fv)lxWglSafe(wglGet, "glUniformMatrix4fv");
    lxUniform1i                = (PFN_lxUniform1i)lxWglSafe(wglGet, "glUniform1i");
    lxEnableVertexAttribArray  = (PFN_lxEnableVertexAttribArray)lxWglSafe(wglGet, "glEnableVertexAttribArray");
    lxVertexAttribPointer      = (PFN_lxVertexAttribPointer)lxWglSafe(wglGet, "glVertexAttribPointer");
    lxDisableVertexAttribArray = (PFN_lxDisableVertexAttribArray)lxWglSafe(wglGet, "glDisableVertexAttribArray");
    lxActiveTexture            = (PFN_lxActiveTexture)lxWglSafe(wglGet, "glActiveTexture");

    // GL 1.0/1.1 — 优先从驱动层 wglGetProcAddress 获取（绕过 opengl32.dll 导出表 hook）。
    // 敌方 hook opengl32.dll 导出函数（glGetIntegerv/glEnable/glIsEnabled 等），
    // 这些 hook 可能在转发前篡改参数或污染 GL 状态，产生 GL_INVALID_ENUM。
    // 现代 NVIDIA/AMD 驱动完全支持通过 wglGetProcAddress 返回这些函数，即使规范只说
    // wglGetProcAddress 用于 ext 函数。若 wglGetProcAddress 返回 <0x1000 则回退到 opengl32 导出。
#define LX_WGL_OR_EXPORT2(fn, name, type) \
    do { \
        void* _p = wglGet(name); \
        if (_p == nullptr || (uintptr_t)_p <= 0xFFF) { \
            _p = (void*)GetProcAddress(opengl32, name); \
        } \
        fn = (type)_p; \
    } while (0)
    LX_WGL_OR_EXPORT2(lxGetIntegerv,     "glGetIntegerv",     PFN_lxGetIntegerv);
    LX_WGL_OR_EXPORT2(lxGetBooleanv,     "glGetBooleanv",     PFN_lxGetBooleanv);
    LX_WGL_OR_EXPORT2(lxIsEnabled,       "glIsEnabled",       PFN_lxIsEnabled);
    LX_WGL_OR_EXPORT2(lxEnable,          "glEnable",          PFN_lxEnable);
    LX_WGL_OR_EXPORT2(lxDisable,         "glDisable",         PFN_lxDisable);
    LX_WGL_OR_EXPORT2(lxViewport,        "glViewport",        PFN_lxViewport);
    LX_WGL_OR_EXPORT2(lxGenTextures,     "glGenTextures",     PFN_lxGenTextures);
    LX_WGL_OR_EXPORT2(lxBindTexture,     "glBindTexture",     PFN_lxBindTexture);
    LX_WGL_OR_EXPORT2(lxTexImage2D,      "glTexImage2D",      PFN_lxTexImage2D);
    LX_WGL_OR_EXPORT2(lxTexParameteri,   "glTexParameteri",   PFN_lxTexParameteri);
    LX_WGL_OR_EXPORT2(lxBlendFunc,       "glBlendFunc",       PFN_lxBlendFunc);
    LX_WGL_OR_EXPORT2(lxDepthMask,       "glDepthMask",       PFN_lxDepthMask);
    LX_WGL_OR_EXPORT2(lxDrawBuffer,      "glDrawBuffer",      PFN_lxDrawBuffer);
    LX_WGL_OR_EXPORT2(lxGetError,        "glGetError",        PFN_lxGetError);
#undef LX_WGL_OR_EXPORT2

    // ---- 反拦截：绘制函数改用驱动层真实指针（wglGetProcAddress）----
    // taichi_hook 等敌方 hook opengl32!glDrawElements 并按返回地址在 LOS DLL 拦截，
    // 这里优先拿 ICD 驱动函数指针（绕过 opengl32 导出表 hook），并同时解析绘制变体
    // （glDrawElementsInstanced / glDrawRangeElements / glDrawArrays）用于多重兜底。
    // 状态/查询函数（glEnable/glGetIntegerv 等）维持 opengl32 导出，减少变更风险。
    // wglGetProcAddress 对不支持的函数可能返回 0/1/2/3（无效指针），用阈值过滤。
#define LX_WGL_OR_EXPORT(fn, name, type) \
    do { \
        void* _p = wglGet(name); \
        if (_p == nullptr || (uintptr_t)_p <= 0xFFF) { \
            _p = (void*)GetProcAddress(opengl32, name); \
        } \
        fn = (type)_p; \
    } while (0)

    LX_WGL_OR_EXPORT(lxDrawElements,        "glDrawElements",        PFN_lxDrawElements);
    LX_WGL_OR_EXPORT(lxDrawElementsInstanced, "glDrawElementsInstanced", PFN_lxDrawElementsInstanced);
    LX_WGL_OR_EXPORT(lxDrawRangeElements,   "glDrawRangeElements",   PFN_lxDrawRangeElements);
    LX_WGL_OR_EXPORT(lxDrawArrays,          "glDrawArrays",          PFN_lxDrawArrays);
#undef LX_WGL_OR_EXPORT

    // ---- 诊断：打印关键函数解析来源（判断是否被敌方 hook 影响）----
    void* _wglExported = (void*)GetProcAddress(opengl32, "wglGetProcAddress");
    fprintf(stderr,
        "[LOS] GL func source: wglGetProcAddress=%p opengl32Export=%p (same=%d)\n"
        "[LOS] GL func source: glGetIntegerv=%p glIsEnabled=%p glEnable=%p glGetError=%p glDrawElements=%p\n",
        (void*)wglGet, _wglExported, (wglGet == _wglExported) ? 1 : 0,
        (void*)lxGetIntegerv, (void*)lxIsEnabled, (void*)lxEnable, (void*)lxGetError, (void*)lxDrawElements);

    // ---- 诊断：打印关键函数首字节（判断是否被 jmp 头 hook 补丁覆盖）----
    auto dumpHead = [](const char* tag, const void* fn) {
        if (!fn) { fprintf(stderr, "[LOS] GL head %-14s: NULL\n", tag); return; }
        const unsigned char* p = (const unsigned char*)fn;
        fprintf(stderr, "[LOS] GL head %-14s: %02X %02X %02X %02X %02X %02X %02X %02X\n",
                tag, p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7]);
    };
    dumpHead("wglGetProcAddr", (const void*)wglGet);
    dumpHead("glGetIntegerv", (const void*)lxGetIntegerv);
    dumpHead("glIsEnabled", (const void*)lxIsEnabled);
    dumpHead("glEnable", (const void*)lxEnable);
    dumpHead("glDisable", (const void*)lxDisable);
    dumpHead("glGetError", (const void*)lxGetError);
    dumpHead("glDrawElements", (const void*)lxDrawElements);
    dumpHead("glBindTexture", (const void*)lxBindTexture);

    // ---- 诊断：打印绘制目标所在模块名（判断是否为驱动 vs 敌方 DLL）----
    if (lxDrawElements) {
        HMODULE m = nullptr;
        if (GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                              (LPCSTR)lxDrawElements, &m) && m) {
            char mbuf[260] = {0};
            GetModuleFileNameA(m, mbuf, (DWORD)sizeof(mbuf));
            fprintf(stderr, "[LOS] GL draw target module: %s\n", mbuf[0] ? mbuf : "?");
        } else {
            fprintf(stderr, "[LOS] GL draw target module: UNKNOWN\n");
        }
    }
}

// ---- 大端序读取（Java ByteBuffer 默认 BIG_ENDIAN）----
static int lxReadIntBE(const unsigned char* p) {
    return ((int)p[0] << 24) | ((int)p[1] << 16) | ((int)p[2] << 8) | (int)p[3];
}
static float lxReadFloatBE(const unsigned char* p) {
    int i = lxReadIntBE(p);
    float f;
    std::memcpy(&f, &i, sizeof(float));
    return f;
}

// ---- 读取 java.nio.ByteBuffer 到内存缓冲 ----
// 支持 heap-backed（ByteBuffer.allocate）和 direct 两种，Java 端用 allocate（大端序）
static std::vector<unsigned char> lxReadByteBuffer(JNIEnv* env, jobject bbObj) {
    std::vector<unsigned char> result;
    if (!bbObj) return result;

    // 先尝试 DirectByteBuffer
    void* addr = env->GetDirectBufferAddress(bbObj);
    if (addr) {
        jlong cap = env->GetDirectBufferCapacity(bbObj);
        jclass bbCls = env->GetObjectClass(bbObj);
        jmethodID posMID = bbCls ? env->GetMethodID(bbCls, "position", "()I") : nullptr;
        jmethodID limMID = bbCls ? env->GetMethodID(bbCls, "limit", "()I") : nullptr;
        jint pos = posMID ? env->CallIntMethod(bbObj, posMID) : 0;
        jint lim = limMID ? env->CallIntMethod(bbObj, limMID) : (jint)cap;
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (bbCls) env->DeleteLocalRef(bbCls);
        int len = lim - pos;
        if (len > 0) {
            result.resize(len);
            std::memcpy(result.data(), (unsigned char*)addr + pos, len);
        }
        return result;
    }

    // Heap-backed ByteBuffer：调用 array() 获取 backing byte[]
    jclass bbCls = env->GetObjectClass(bbObj);
    if (!bbCls) return result;
    jmethodID arrayMID = env->GetMethodID(bbCls, "array", "()[B");
    jmethodID posMID = env->GetMethodID(bbCls, "position", "()I");
    jmethodID limMID = env->GetMethodID(bbCls, "limit", "()I");
    jmethodID offMID = env->GetMethodID(bbCls, "arrayOffset", "()I");
    if (arrayMID) {
        jbyteArray arr = (jbyteArray)env->CallObjectMethod(bbObj, arrayMID);
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (arr) {
            jint pos = posMID ? env->CallIntMethod(bbObj, posMID) : 0;
            jint lim = limMID ? env->CallIntMethod(bbObj, limMID) : 0;
            jint off = offMID ? env->CallIntMethod(bbObj, offMID) : 0;
            if (env->ExceptionCheck()) env->ExceptionClear();
            int start = off + pos;
            int len = lim - pos;
            if (len > 0) {
                jbyte* data = env->GetByteArrayElements(arr, nullptr);
                if (data) {
                    result.resize(len);
                    std::memcpy(result.data(), data + start, len);
                    env->ReleaseByteArrayElements(arr, data, JNI_ABORT);
                }
            }
            env->DeleteLocalRef(arr);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(bbCls);
    return result;
}

// ---- 列优先 4x4 矩阵运算（OpenGL 约定，不依赖 GLM）----
static void lxMatIdentity(float* m) {
    std::memset(m, 0, 16 * sizeof(float));
    m[0] = m[5] = m[10] = m[15] = 1.0f;
}
// C = A * B（列优先：out[c*4+r] = sum_k a[k*4+r]*b[c*4+k]）
static void lxMatMultiply(float* out, const float* a, const float* b) {
    float tmp[16];
    for (int c = 0; c < 4; c++) {
        for (int r = 0; r < 4; r++) {
            float sum = 0.0f;
            for (int k = 0; k < 4; k++) {
                sum += a[k * 4 + r] * b[c * 4 + k];
            }
            tmp[c * 4 + r] = sum;
        }
    }
    std::memcpy(out, tmp, 16 * sizeof(float));
}
static void lxMatTranslate(float* m, float x, float y, float z) {
    lxMatIdentity(m);
    m[12] = x; m[13] = y; m[14] = z;
}
static void lxMatRotateY(float* m, float rad) {
    float c = cosf(rad), s = sinf(rad);
    lxMatIdentity(m);
    m[0] = c;  m[2] = -s;
    m[8] = s;  m[10] = c;
}
static void lxMatRotateX(float* m, float rad) {
    float c = cosf(rad), s = sinf(rad);
    lxMatIdentity(m);
    m[5] = c;  m[6] = s;
    m[9] = -s; m[10] = c;
}
static void lxMatScale(float* m, float x, float y, float z) {
    lxMatIdentity(m);
    m[0] = x; m[5] = y; m[10] = z;
}

// ---- GDI+ PNG 解码 ----
static ULONG_PTR g_lxGdiplusToken = 0;
static bool g_lxGdiplusInit = false;

static void lxEnsureGdiplus() {
    if (!g_lxGdiplusInit) {
        Gdiplus::GdiplusStartupInput input;
        Gdiplus::GdiplusStartup(&g_lxGdiplusToken, &input, nullptr);
        g_lxGdiplusInit = true;
    }
}

// 解码 PNG 内存数据为 RGBA，输出宽高。GDI+ 32bppARGB 字节序为 BGRA，需交换为 RGBA
static std::vector<unsigned char> lxDecodePngToRgba(const unsigned char* pngData, int pngLen, int* outW, int* outH) {
    std::vector<unsigned char> result;
    *outW = 0; *outH = 0;
    if (!pngData || pngLen <= 0) return result;
    lxEnsureGdiplus();

    HGLOBAL hMem = GlobalAlloc(GMEM_MOVEABLE, (SIZE_T)pngLen);
    if (!hMem) return result;
    void* pMem = GlobalLock(hMem);
    std::memcpy(pMem, pngData, pngLen);
    GlobalUnlock(hMem);

    IStream* stream = nullptr;
    if (CreateStreamOnHGlobal(hMem, FALSE, &stream) != S_OK || !stream) {
        GlobalFree(hMem);
        return result;
    }

    Gdiplus::Bitmap* bmp = Gdiplus::Bitmap::FromStream(stream);
    if (!bmp) {
        stream->Release();
        GlobalFree(hMem);
        return result;
    }

    int w = bmp->GetWidth();
    int h = bmp->GetHeight();
    if (w <= 0 || h <= 0 || bmp->GetLastStatus() != Gdiplus::Ok) {
        delete bmp;
        stream->Release();
        GlobalFree(hMem);
        return result;
    }
    *outW = w; *outH = h;

    Gdiplus::BitmapData bd;
    Gdiplus::Rect rect(0, 0, w, h);
    if (bmp->LockBits(&rect, Gdiplus::ImageLockModeRead, PixelFormat32bppARGB, &bd) == Gdiplus::Ok) {
        result.resize((size_t)w * h * 4);
        unsigned char* src = (unsigned char*)bd.Scan0;
        for (int i = 0; i < w * h; i++) {
            unsigned char b = src[i * 4 + 0];
            unsigned char g = src[i * 4 + 1];
            unsigned char r = src[i * 4 + 2];
            unsigned char a = src[i * 4 + 3];
            result[i * 4 + 0] = r;
            result[i * 4 + 1] = g;
            result[i * 4 + 2] = b;
            result[i * 4 + 3] = a;
        }
        bmp->UnlockBits(&bd);
    }

    delete bmp;
    stream->Release();
    GlobalFree(hMem);
    return result;
}

// ---- 着色器源码 ----
static const char* lxVertShaderSrc = R"GLSL(#version 330 core
layout (location = 0) in vec3 aPos;
layout (location = 1) in vec2 aUV;
layout (location = 2) in vec3 aNormal;
uniform mat4 uProjection;
uniform mat4 uView;
uniform mat4 uModel;
out vec2 vUV;
out vec3 vNormal;
void main() {
    gl_Position = uProjection * uView * uModel * vec4(aPos, 1.0);
    vUV = aUV;
    vNormal = mat3(uModel) * aNormal;
}
)GLSL";

static const char* lxFragShaderSrc = R"GLSL(#version 330 core
in vec2 vUV;
in vec3 vNormal;
out vec4 FragColor;
uniform sampler2D uTexture;
void main() {
    vec4 texColor = texture(uTexture, vUV);
    float light = max(dot(normalize(vNormal), normalize(vec3(0.5, 1.0, 0.3))), 0.2);
    FragColor = vec4(texColor.rgb * light, texColor.a);
}
)GLSL";

// 编译单个着色器，失败时输出日志到 stderr
static LxGLuint lxBuildShader(LxGLuint type, const char* source) {
    if (!lxCreateShader || !lxShaderSource || !lxCompileShader) return 0;
    LxGLuint shader = lxCreateShader(type);
    if (!shader) return 0;
    const char* src = source;
    LxGLint len = (LxGLint)std::strlen(source);
    lxShaderSource(shader, 1, &src, &len);
    lxCompileShader(shader);
    LxGLint success = 0;
    if (lxGetShaderiv) lxGetShaderiv(shader, LX_GL_COMPILE_STATUS, &success);
    if (!success) {
        char infoLog[1024];
        if (lxGetShaderInfoLog) {
            lxGetShaderInfoLog(shader, sizeof(infoLog), nullptr, infoLog);
            fprintf(stderr, "[LOS] LxEntity 着色器编译失败 (%s):\n%s\n",
                    type == LX_GL_VERTEX_SHADER ? "vertex" : "fragment", infoLog);
        }
        if (lxDeleteShader) lxDeleteShader(shader);
        return 0;
    }
    return shader;
}

// 创建并链接着色器程序
static LxGLuint lxCreateShaderProgram() {
    LxGLuint vs = lxBuildShader(LX_GL_VERTEX_SHADER, lxVertShaderSrc);
    LxGLuint fs = lxBuildShader(LX_GL_FRAGMENT_SHADER, lxFragShaderSrc);
    if (!vs || !fs) {
        if (vs && lxDeleteShader) lxDeleteShader(vs);
        if (fs && lxDeleteShader) lxDeleteShader(fs);
        return 0;
    }
    LxGLuint program = lxCreateProgram ? lxCreateProgram() : 0;
    if (!program) {
        if (lxDeleteShader) { lxDeleteShader(vs); lxDeleteShader(fs); }
        return 0;
    }
    if (lxAttachShader) { lxAttachShader(program, vs); lxAttachShader(program, fs); }
    if (lxLinkProgram) lxLinkProgram(program);
    LxGLint success = 0;
    if (lxGetProgramiv) lxGetProgramiv(program, LX_GL_LINK_STATUS, &success);
    if (!success) {
        char infoLog[1024];
        if (lxGetProgramInfoLog) {
            lxGetProgramInfoLog(program, sizeof(infoLog), nullptr, infoLog);
            fprintf(stderr, "[LOS] LxEntity 着色器链接失败:\n%s\n", infoLog);
        }
    }
    if (lxDeleteShader) { lxDeleteShader(vs); lxDeleteShader(fs); }
    return program;
}

// 将暂存数据上传到 GPU（创建 VBO/IBO/纹理/着色器），仅在渲染线程调用
static bool lxUploadModelToGpu() {
    if (!lxGenBuffers || !lxBindBuffer || !lxBufferData) return false;

    g_lxModelParts.clear();
    g_lxModelParts.reserve(g_lxPartStaging.size());

    // 创建全局 VAO（用于纹理/着色器初始化时的 GL 状态）
    if (lxGenVertexArrays) lxGenVertexArrays(1, &g_lxVao);

    // 为每个部件创建 VBO/IBO/VAO — VAO 在创建时立即绑定并设置好所有顶点属性
    for (const auto& s : g_lxPartStaging) {
        LxModelPart part;
        part.name = s.name;
        std::memcpy(part.matrix, s.matrix, sizeof(part.matrix));
        part.indexCount = (int)s.indices.size();

        // 创建 VAO 并立即绑定，使后续 VBO/IBO/属性设置都被 VAO 记录
        part.vao = 0;
        if (lxGenVertexArrays) lxGenVertexArrays(1, &part.vao);
        if (lxBindVertexArray && part.vao) lxBindVertexArray(part.vao);

        LxGLuint vbo = 0, ibo = 0;
        lxGenBuffers(1, &vbo);
        lxBindBuffer(LX_GL_ARRAY_BUFFER, vbo);
        lxBufferData(LX_GL_ARRAY_BUFFER,
                     (LxGLsizeiptr)(s.vertices.size() * sizeof(float)),
                     s.vertices.data(), LX_GL_STATIC_DRAW);
        part.vbo = vbo;

        // 设置顶点属性（每顶点 8 float: x,y,z,u,v,nx,ny,nz）
        if (lxVertexAttribPointer && lxEnableVertexAttribArray) {
            lxVertexAttribPointer(0, 3, LX_GL_FLOAT, (LxGLboolean)0, 8 * sizeof(float), (const void*)0);
            lxEnableVertexAttribArray(0);
            lxVertexAttribPointer(1, 2, LX_GL_FLOAT, (LxGLboolean)0, 8 * sizeof(float), (const void*)(3 * sizeof(float)));
            lxEnableVertexAttribArray(1);
            lxVertexAttribPointer(2, 3, LX_GL_FLOAT, (LxGLboolean)0, 8 * sizeof(float), (const void*)(5 * sizeof(float)));
            lxEnableVertexAttribArray(2);
        }

        lxGenBuffers(1, &ibo);
        lxBindBuffer(LX_GL_ELEMENT_ARRAY_BUFFER, ibo);
        lxBufferData(LX_GL_ELEMENT_ARRAY_BUFFER,
                     (LxGLsizeiptr)(s.indices.size() * sizeof(int)),
                     s.indices.data(), LX_GL_STATIC_DRAW);
        part.ibo = ibo;

        // 解绑 VAO（IBO 绑定会被 VAO 记录）
        if (lxBindVertexArray) lxBindVertexArray(0);

        g_lxModelParts.push_back(part);
    }
    lxBindBuffer(LX_GL_ARRAY_BUFFER, 0);
    lxBindBuffer(LX_GL_ELEMENT_ARRAY_BUFFER, 0);

    // 解码 PNG 并创建纹理
    if (!g_lxTextureStaging.empty() && lxGenTextures && lxBindTexture && lxTexImage2D) {
        int texW = 0, texH = 0;
        std::vector<unsigned char> rgba = lxDecodePngToRgba(
            g_lxTextureStaging.data(), (int)g_lxTextureStaging.size(), &texW, &texH);
        if (!rgba.empty() && texW > 0 && texH > 0) {
            lxGenTextures(1, &g_lxTexture);
            lxBindTexture(LX_GL_TEXTURE_2D, g_lxTexture);
            lxTexImage2D(LX_GL_TEXTURE_2D, 0, (LxGLint)0x8058 /*GL_RGBA8*/,
                         texW, texH, 0, LX_GL_RGBA, LX_GL_UNSIGNED_BYTE, rgba.data());
            if (lxTexParameteri) {
                lxTexParameteri(LX_GL_TEXTURE_2D, LX_GL_TEXTURE_MIN_FILTER, (LxGLint)LX_GL_NEAREST);
                lxTexParameteri(LX_GL_TEXTURE_2D, LX_GL_TEXTURE_MAG_FILTER, (LxGLint)LX_GL_NEAREST);
                lxTexParameteri(LX_GL_TEXTURE_2D, LX_GL_TEXTURE_WRAP_S, (LxGLint)LX_GL_CLAMP_TO_EDGE);
                lxTexParameteri(LX_GL_TEXTURE_2D, LX_GL_TEXTURE_WRAP_T, (LxGLint)LX_GL_CLAMP_TO_EDGE);
            }
            lxBindTexture(LX_GL_TEXTURE_2D, 0);
        } else {
            fprintf(stderr, "[LOS] LxEntity: PNG 解码失败\n");
        }
    }

    // 编译着色器程序
    g_lxShaderProgram = lxCreateShaderProgram();
    if (!g_lxShaderProgram) {
        fprintf(stderr, "[LOS] LxEntity: 着色器程序创建失败\n");
        return false;
    }
    return true;
}

/**
 * 解析共享模型数据（JSNI.lxModelData 大端序 byte[]）到本实例的 staging。
 * 格式：partCount | (partIndex | nameLen | name | matrix[16] | vertCount | vertices | idxCount | indices)* | texLen | texBytes
 * 每个 DLL 实例各自完整解析一份，保证双实例都有完整模型。
 */
static void lxParseSharedModelData() {
    if (g_lxSharedParsed || !g_lxSharedModelDone) return;
    g_lxSharedParsed = true;

    const std::vector<unsigned char>& data = g_lxSharedModelData;
    size_t off = 0;
    if (data.size() < 4) return;
    int partCount = lxReadIntBE(&data[off]); off += 4;
    if (partCount < 0 || partCount > 64) return;

    for (int p = 0; p < partCount; p++) {
        if (off + 8 > data.size()) return;
        int partIndex = lxReadIntBE(&data[off]); off += 4;
        int nameLen = lxReadIntBE(&data[off]); off += 4;
        if (nameLen < 0 || off + (size_t)nameLen > data.size()) return;
        std::string name((const char*)&data[off], nameLen);
        off += nameLen;

        if (off + 16 * 4 > data.size()) return;
        LxModelPartStaging s;
        for (int i = 0; i < 16; i++) {
            s.matrix[i] = lxReadFloatBE(&data[off]);
            off += 4;
        }

        if (off + 4 > data.size()) return;
        int vertCount = lxReadIntBE(&data[off]); off += 4;
        if (vertCount < 0 || off + (size_t)vertCount * 4 > data.size()) return;
        s.vertices.resize(vertCount);
        for (int i = 0; i < vertCount; i++) {
            s.vertices[i] = lxReadFloatBE(&data[off]);
            off += 4;
        }

        if (off + 4 > data.size()) return;
        int idxCount = lxReadIntBE(&data[off]); off += 4;
        if (idxCount < 0 || off + (size_t)idxCount * 4 > data.size()) return;
        s.indices.resize(idxCount);
        for (int i = 0; i < idxCount; i++) {
            s.indices[i] = lxReadIntBE(&data[off]);
            off += 4;
        }

        s.name = name;
        AcquireSRWLockExclusive(&g_lxStateLock);
        g_lxPartStaging.push_back(std::move(s));
        ReleaseSRWLockExclusive(&g_lxStateLock);
    }

    // 贴图数据
    if (off + 4 <= data.size()) {
        int texLen = lxReadIntBE(&data[off]); off += 4;
        if (texLen > 0 && off + (size_t)texLen <= data.size()) {
            AcquireSRWLockExclusive(&g_lxStateLock);
            g_lxTextureStaging.assign(data.begin() + off, data.begin() + off + texLen);
            ReleaseSRWLockExclusive(&g_lxStateLock);
        }
    }

    AcquireSRWLockExclusive(&g_lxStateLock);
    g_lxModelDataReady = true;
    ReleaseSRWLockExclusive(&g_lxStateLock);
    fprintf(stderr, "[LOS] LxEntity: shared model parsed (%d parts, %zu tex bytes)\n",
            (int)g_lxPartStaging.size(), g_lxTextureStaging.size());
}

// ==================== JSNI handler 实现 ====================

/**
 * UploadLxModelPart — 上传单个部件顶点数据。
 * args[0] = ByteBuffer（大端序）：partIndex | nameLen | name | matrix[16] | vertCount | vertices | idxCount | indices
 *
 * 在 poller 线程调用，仅暂存数据；实际 GL 上传在渲染线程首次渲染时执行。
 */
static void jsni_handle_UploadLxModelPart(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject bbObj = env->GetObjectArrayElement(args, 0);
    if (!bbObj) return;
    std::vector<unsigned char> data = lxReadByteBuffer(env, bbObj);
    env->DeleteLocalRef(bbObj);
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (data.size() < 8) return;

    size_t off = 0;
    int partIndex = lxReadIntBE(&data[off]); off += 4;
    int nameLen = lxReadIntBE(&data[off]); off += 4;
    if (nameLen < 0 || off + (size_t)nameLen > data.size()) return;
    std::string name((const char*)&data[off], nameLen);
    off += nameLen;

    if (off + 16 * 4 > data.size()) return;
    LxModelPartStaging s;
    for (int i = 0; i < 16; i++) {
        s.matrix[i] = lxReadFloatBE(&data[off]);
        off += 4;
    }

    if (off + 4 > data.size()) return;
    int vertCount = lxReadIntBE(&data[off]); off += 4;
    if (vertCount < 0 || off + (size_t)vertCount * 4 > data.size()) return;
    s.vertices.resize(vertCount);
    for (int i = 0; i < vertCount; i++) {
        s.vertices[i] = lxReadFloatBE(&data[off]);
        off += 4;
    }

    if (off + 4 > data.size()) return;
    int idxCount = lxReadIntBE(&data[off]); off += 4;
    if (idxCount < 0 || off + (size_t)idxCount * 4 > data.size()) return;
    s.indices.resize(idxCount);
    for (int i = 0; i < idxCount; i++) {
        s.indices[i] = lxReadIntBE(&data[off]);
        off += 4;
    }

    s.name = name;
    AcquireSRWLockExclusive(&g_lxStateLock);
    g_lxPartStaging.push_back(s);
    ReleaseSRWLockExclusive(&g_lxStateLock);
    (void)partIndex;
}

/**
 * UploadLxTexture — 上传 PNG 贴图数据。
 * args[0] = ByteBuffer（PNG 原始数据）
 * args[1] = Integer（数据长度，可选，以 ByteBuffer 实际数据为准）
 *
 * 在 poller 线程调用，仅暂存；渲染线程首次渲染时用 GDI+ 解码并上传为 GL 纹理。
 */
static void jsni_handle_UploadLxTexture(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject bbObj = env->GetObjectArrayElement(args, 0);
    if (!bbObj) return;
    std::vector<unsigned char> data = lxReadByteBuffer(env, bbObj);
    env->DeleteLocalRef(bbObj);
    if (env->ExceptionCheck()) env->ExceptionClear();
    AcquireSRWLockExclusive(&g_lxStateLock);
    g_lxTextureStaging = data;
    ReleaseSRWLockExclusive(&g_lxStateLock);
}

/**
 * UploadLxModelDone — 标记所有部件上传完成。
 * 后续渲染线程首次渲染时会将暂存数据上传 GPU。
 */
static void jsni_handle_UploadLxModelDone(JNIEnv* env, jobjectArray args, jint argCount) {
    AcquireSRWLockExclusive(&g_lxStateLock);
    g_lxModelDataReady = true;
    ReleaseSRWLockExclusive(&g_lxStateLock);
}

/**
 * UploadLxEntityState — 每帧上传实体状态。
 * args[0] = ByteBuffer（大端序）：projection[16] | view[16] | entityX,Y,Z | entityYaw | bodyRot | headRot | walkSpeed | walkPos | attackAnim
 */
static void jsni_handle_UploadLxEntityState(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject bbObj = env->GetObjectArrayElement(args, 0);
    if (!bbObj) return;
    std::vector<unsigned char> data = lxReadByteBuffer(env, bbObj);
    env->DeleteLocalRef(bbObj);
    if (env->ExceptionCheck()) env->ExceptionClear();
    // projection(16) + view(16) + 3 位置 + 6 状态 = 41 floats
    if (data.size() < 41 * 4) return;
    size_t off = 0;
    AcquireSRWLockExclusive(&g_lxStateLock);
    for (int i = 0; i < 16; i++) { g_lxProjection[i] = lxReadFloatBE(&data[off]); off += 4; }
    for (int i = 0; i < 16; i++) { g_lxView[i] = lxReadFloatBE(&data[off]); off += 4; }
    g_lxEntityX = lxReadFloatBE(&data[off]); off += 4;
    g_lxEntityY = lxReadFloatBE(&data[off]); off += 4;
    g_lxEntityZ = lxReadFloatBE(&data[off]); off += 4;
    g_lxEntityYaw = lxReadFloatBE(&data[off]); off += 4;
    g_lxBodyRot = lxReadFloatBE(&data[off]); off += 4;
    g_lxHeadRot = lxReadFloatBE(&data[off]); off += 4;
    g_lxWalkSpeed = lxReadFloatBE(&data[off]); off += 4;
    g_lxWalkPos = lxReadFloatBE(&data[off]); off += 4;
    g_lxAttackAnim = lxReadFloatBE(&data[off]); off += 4;
    ReleaseSRWLockExclusive(&g_lxStateLock);
}

/**
 * RenderLxEntityNative — 触发渲染（设置标志，在 hooked_wglSwapBuffers swap 后实际绘制）。
 */
static void jsni_handle_RenderLxEntityNative(JNIEnv* env, jobjectArray args, jint argCount) {
    AcquireSRWLockExclusive(&g_lxStateLock);
    g_lxRenderRequested = true;
    ReleaseSRWLockExclusive(&g_lxStateLock);
    lxOverlayWake();
}

// ---- 反栈检测 trampoline ----
// taichi_hook 等敌方 hook GL 绘制函数后，按返回地址所在模块名（los_klass_guard）拦截。
// 这里把绘制调用转发到一个匿名 RWX 内存桩：桩内 `call [目标]`，使真实 glDraw* 的
// 返回地址落在匿名内存（非 LOS DLL 模块），敌方栈检测（按模块名）即失效。
//
// x64 ABI 两个约束必须同时满足：
// 1) 对齐：函数入口 rsp ≡ 8 (mod 16)（call 压入返回地址后）。桩额外多一层 call，
//    必须先 sub rsp,8 使 rsp ≡ 0，再 call，返回后再 add rsp,8，否则驱动内 movaps
//    等对齐 SSE 指令会因栈未对齐崩溃（ACCESS_VIOLATION）。
// 2) 栈参数：sub rsp,8 会整体下移 8 字节，导致第 5+ 个参数（在栈上）位置错位。
//    因此必须把栈参数从旧位置 [rsp+0x30+8i] 复制到新位置 [rsp+0x20+8i]，
//    否则驱动读到垃圾参数（如 glDrawElementsInstanced 的 instancecount）崩溃。
//
// 桩机器码（x64，总长 28 + 16*N 字节，N=栈参数个数）：
//   48 83 EC 08              sub rsp, 8
//   (对每个栈参数 i)：
//   48 8B 84 24 <disp32>     mov rax, [rsp + 0x30 + 8*i]   ; 源（旧位置）
//   48 89 84 24 <disp32>     mov [rsp + 0x20 + 8*i], rax   ; 目标（新位置）
//   FF 15 <disp32>           call qword ptr [rip+10-2N]    ; 读取 20+16N 处目标地址
//   48 83 C4 08              add rsp, 8
//   C3                       ret
//   90 ...                   padding（凑到目标地址位置）
//   <8 字节目标地址>
struct LxDrawStub {
    unsigned char* code = nullptr;
    void* target = nullptr;
    int stackArgs = 0;
};
static LxDrawStub g_drawStub;
static volatile bool g_drawStubDisabled = false;

static bool lxBuildDrawStub(void* target, int stackArgs) {
    if (!target) return false;
    if (stackArgs < 0) stackArgs = 0;
    if (g_drawStub.code && g_drawStub.target == target && g_drawStub.stackArgs == stackArgs) return true;

    int n = stackArgs;
    int total = 28 + 16 * n;
    std::vector<unsigned char> code(total, 0x90);
    int off = 0;
    // sub rsp, 8
    code[off++] = 0x48; code[off++] = 0x83; code[off++] = 0xEC; code[off++] = 0x08;
    // 复制栈参数：旧位置 [rsp+0x30+8i] -> 新位置 [rsp+0x20+8i]
    for (int i = 0; i < n; i++) {
        code[off++] = 0x48; code[off++] = 0x8B; code[off++] = 0x84; code[off++] = 0x24;
        int src = 0x30 + 8 * i;
        for (int b = 0; b < 4; b++) code[off++] = (unsigned char)((src >> (8 * b)) & 0xFF);
        code[off++] = 0x48; code[off++] = 0x89; code[off++] = 0x84; code[off++] = 0x24;
        int dst = 0x20 + 8 * i;
        for (int b = 0; b < 4; b++) code[off++] = (unsigned char)((dst >> (8 * b)) & 0xFF);
    }
    // call [rip+disp]
    // disp 必须 = 10 - 2*N：
    //   call 指令位于 offset 4+16N，结束于 10+16N，读取 (10+16N)+disp；
    //   目标地址存放在 20+16N。令两者相等 → disp = 10（与 N 无关）。
    code[off++] = 0xFF; code[off++] = 0x15;
    int disp = 10;
    code[off++] = (unsigned char)(disp & 0xFF);
    code[off++] = (unsigned char)((disp >> 8) & 0xFF);
    code[off++] = (unsigned char)((disp >> 16) & 0xFF);
    code[off++] = (unsigned char)((disp >> 24) & 0xFF);
    // add rsp, 8
    code[off++] = 0x48; code[off++] = 0x83; code[off++] = 0xC4; code[off++] = 0x08;
    // ret
    code[off++] = 0xC3;
    // 剩余 0x90 padding，写入目标地址 @ 20+14N
    int targetPos = 20 + 16 * n;
    uintptr_t t = (uintptr_t)target;
    for (int i = 0; i < 8; i++) code[targetPos + i] = (unsigned char)((t >> (8 * i)) & 0xFF);

    void* mem = VirtualAlloc(nullptr, (SIZE_T)total, MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
    if (!mem) return false;
    std::memcpy(mem, code.data(), (size_t)total);
    g_drawStub.code = (unsigned char*)mem;
    g_drawStub.target = target;
    g_drawStub.stackArgs = stackArgs;
    fprintf(stderr, "[LOS] LxEntity draw: anti-stackcheck stub built at %p -> %p (stackArgs=%d, %d bytes)\n",
            mem, target, stackArgs, total);
    return true;
}

/**
 * lxDrawBoundIndexed — 绘制当前绑定 VAO 的索引几何。
 * 反拦截策略（多重冗余）：
 *   1. 优先 glDrawElementsInstanced（实例数=1，绘制结果等价），再 glDrawRangeElements，
 *      最后 glDrawElements —— 用敌方未 hook 的变体。
 *   2. 函数指针优先取驱动层（wglGetProcAddress），绕过 opengl32 导出表 hook。
 *   3. 通过匿名 RWX 桩调用，隐藏返回地址所在模块，规避敌方按模块名的栈检测。
 */
static void lxDrawBoundIndexed(LxGLsizei count) {
    if (count <= 0) return;
    // 一次性日志：首次绘制完成后打印，用于确认绘制调用本身没有崩溃
    static bool s_drawOnceLogged = false;
    auto logOnce = [&]() {
        if (!s_drawOnceLogged) {
            s_drawOnceLogged = true;
            fprintf(stderr, "[LOS] LxEntity draw: draw call returned OK (count=%d)\n", (int)count);
        }
    };

    // 1) 直接调用 glDrawElements。
    //    NVIDIA 的 wglGetProcAddress 返回值是驱动 dispatch/thunk，不能再套手写 RWX trampoline；
    //    trampoline 的返回/间接跳转链会在驱动 thunk 内丢失，最终把 RIP 跳到 0x24。
    //    直接调用保留正确的 Windows x64 ABI 和 OpenGL dispatch 上下文。
    if (lxDrawElements) {
        __try {
            lxDrawElements(LX_GL_TRIANGLES, count, LX_GL_UNSIGNED_INT, (const void*)0);
        } __except (EXCEPTION_EXECUTE_HANDLER) {
            g_drawStubDisabled = true;
            fprintf(stderr, "[LOS] LxEntity draw: direct glDrawElements exception 0x%08X, draw disabled\n", (unsigned)GetExceptionCode());
        }
        logOnce();
        return;
    }
    // 2) glDrawElementsInstanced（实例数=1，5参：第5参 instancecount 在栈上）
    if (lxDrawElementsInstanced) {
        if (lxBuildDrawStub((void*)lxDrawElementsInstanced, 1)) {
            ((PFN_lxDrawElementsInstanced)(void*)g_drawStub.code)(LX_GL_TRIANGLES, count, LX_GL_UNSIGNED_INT, (const void*)0, 1);
        } else {
            lxDrawElementsInstanced(LX_GL_TRIANGLES, count, LX_GL_UNSIGNED_INT, (const void*)0, 1);
        }
        logOnce();
        return;
    }
    // 3) glDrawRangeElements（6参：第5/6参 type/indices 在栈上）
    if (lxDrawRangeElements) {
        if (lxBuildDrawStub((void*)lxDrawRangeElements, 2)) {
            ((PFN_lxDrawRangeElements)(void*)g_drawStub.code)(LX_GL_TRIANGLES, 0, (LxGLuint)(count - 1), count, LX_GL_UNSIGNED_INT, (const void*)0);
        } else {
            lxDrawRangeElements(LX_GL_TRIANGLES, 0, (LxGLuint)(count - 1), count, LX_GL_UNSIGNED_INT, (const void*)0);
        }
        logOnce();
    }
}

/**
 * 诊断辅助：读取并记录 GL 错误（带阶段标记），用于定位 GL_INVALID_ENUM 等错误的来源。
 * glGetError 与 ARB_debug_output 回调可共存，消费错误标志不会抑制回调日志。
 */
static void lxLogGlError(const char* phase) {
    if (!lxGetError) return;
    LxGLuint err = lxGetError();
    if (err != 0) {
        fprintf(stderr, "[LOS] LxEntity GL error after %s: 0x%X\n", phase, (unsigned)err);
    }
}

/**
 * drawLxEntityNative — 在 wglSwapBuffers swap 后直接用 raw OpenGL 绘制 steve 模型。
 * 必须在渲染线程调用（GL context 当前）。首次调用时懒加载 GL 函数并上传模型到 GPU。
 */
static void drawLxEntityNative() {
    // 首次渲染：将暂存数据上传 GPU
    if (g_lxModelDataReady && !g_lxModelReady) {
        lxEnsureGlFuncs();
        fprintf(stderr, "[LOS] LxEntity draw: uploading model to GPU (staging=%zu parts, tex=%zu bytes)\n",
                g_lxPartStaging.size(), g_lxTextureStaging.size());
        if (lxUploadModelToGpu()) {
            g_lxModelReady = true;
            fprintf(stderr, "[LOS] LxEntity draw: model uploaded OK (parts=%zu, shader=%u, vao=%u, tex=%u)\n",
                    g_lxModelParts.size(), (unsigned)g_lxShaderProgram, (unsigned)g_lxVao, (unsigned)g_lxTexture);
            lxLogGlError("upload");
        } else {
            fprintf(stderr, "[LOS] LxEntity draw: GPU upload FAILED\n");
            return;
        }
    }
    if (!g_lxModelReady || g_lxModelParts.empty()) return;

    lxEnsureGlFuncs();
    if (!lxUseProgram || !lxBindVertexArray || !lxDrawElements) return;

    // ---- 保存当前 GL 状态 ----
    LxGLint prevViewport[4] = {0, 0, 0, 0};
    if (lxGetIntegerv) lxGetIntegerv(LX_GL_VIEWPORT, prevViewport);
    lxLogGlError("save/viewport");
    LxGLboolean prevBlend = lxIsEnabled ? lxIsEnabled(LX_GL_BLEND) : (LxGLboolean)0;
    lxLogGlError("save/isBlend");
    LxGLboolean prevDepth = lxIsEnabled ? lxIsEnabled(LX_GL_DEPTH_TEST) : (LxGLboolean)0;
    lxLogGlError("save/isDepth");
    LxGLboolean prevCull = lxIsEnabled ? lxIsEnabled(LX_GL_CULL_FACE) : (LxGLboolean)0;
    lxLogGlError("save/isCull");
    LxGLboolean prevScissor = lxIsEnabled ? lxIsEnabled(LX_GL_SCISSOR_TEST) : (LxGLboolean)0;
    lxLogGlError("save/isScissor");
    LxGLint prevProgram = 0;
    if (lxGetIntegerv) lxGetIntegerv(LX_GL_CURRENT_PROGRAM, &prevProgram);
    lxLogGlError("save/program");
    LxGLint prevVao = 0;
    if (lxGetIntegerv) lxGetIntegerv(LX_GL_VERTEX_ARRAY_BINDING, &prevVao);
    lxLogGlError("save/vao");
    LxGLint prevArrayBuffer = 0;
    if (lxGetIntegerv) lxGetIntegerv(LX_GL_ARRAY_BUFFER_BINDING, &prevArrayBuffer);
    lxLogGlError("save/arraybuf");
    LxGLint prevTex2D = 0;
    if (lxGetIntegerv) lxGetIntegerv(LX_GL_TEXTURE_BINDING_2D, &prevTex2D);
    lxLogGlError("save/tex2d");
    LxGLboolean prevDepthMask = (LxGLboolean)1;
    if (lxGetBooleanv) lxGetBooleanv(LX_GL_DEPTH_WRITEMASK, &prevDepthMask);
    lxLogGlError("save/depthmask");
    LxGLint prevBlendSrc = 0, prevBlendDst = 0;
    if (lxGetIntegerv) {
        lxGetIntegerv(LX_GL_BLEND_SRC_RGB, &prevBlendSrc);
        lxLogGlError("save/blendSrc");
        lxGetIntegerv(LX_GL_BLEND_DST_RGB, &prevBlendDst);
        lxLogGlError("save/blendDst");
    }
    LxGLint prevActiveTex = (LxGLint)LX_GL_TEXTURE0;
    if (lxGetIntegerv) lxGetIntegerv(LX_GL_ACTIVE_TEXTURE, &prevActiveTex);
    lxLogGlError("save/activeTex");
    // 诊断：state-save 阶段单独读一次 GL 错误（此前 0x500 即来自此处的非法枚举查询）
    lxLogGlError("state-save");

    // ---- 设置渲染状态 ----
    if (lxEnable) lxEnable(LX_GL_BLEND);
    if (lxBlendFunc) lxBlendFunc(LX_GL_SRC_ALPHA, LX_GL_ONE_MINUS_SRC_ALPHA);
    if (lxDisable) lxDisable(LX_GL_CULL_FACE);
    if (lxDisable) lxDisable(LX_GL_DEPTH_TEST); // 端外实体始终可见，不被场景深度遮挡
    if (lxDepthMask) lxDepthMask((LxGLboolean)0);

    // ---- 使用着色器 ----
    lxUseProgram(g_lxShaderProgram);
    LxGLint locProj = lxGetUniformLocation ? lxGetUniformLocation(g_lxShaderProgram, "uProjection") : -1;
    LxGLint locView = lxGetUniformLocation ? lxGetUniformLocation(g_lxShaderProgram, "uView") : -1;
    LxGLint locModel = lxGetUniformLocation ? lxGetUniformLocation(g_lxShaderProgram, "uModel") : -1;
    LxGLint locTex = lxGetUniformLocation ? lxGetUniformLocation(g_lxShaderProgram, "uTexture") : -1;

    if (locProj >= 0 && lxUniformMatrix4fv) lxUniformMatrix4fv(locProj, 1, (LxGLboolean)0, g_lxProjection);
    if (locView >= 0 && lxUniformMatrix4fv) lxUniformMatrix4fv(locView, 1, (LxGLboolean)0, g_lxView);
    if (locTex >= 0 && lxUniform1i) lxUniform1i(locTex, 0);

    // 绑定贴图
    if (lxActiveTexture) lxActiveTexture(LX_GL_TEXTURE0);
    if (lxBindTexture) lxBindTexture(LX_GL_TEXTURE_2D, g_lxTexture);

    // 绑定 VAO
    if (lxBindVertexArray) lxBindVertexArray(g_lxVao);
    lxLogGlError("state-setup");

    // 设置 LOS 渲染标志，绕过 hook 拦截（glDrawElements 等）
    bool prevInLos = g_inLosRender;
    g_inLosRender = true;

    // 计算实体基础矩阵：translate(pos) * rotateY(yaw) * scale(-1,-1,1) * translate(0,-1.5,0)
    const float LX_PI = 3.14159265358979323846f;
    float yawRad = g_lxEntityYaw * LX_PI / 180.0f;
    float t1[16], t2[16], t3[16], t4[16];
    lxMatTranslate(t1, g_lxEntityX, g_lxEntityY, g_lxEntityZ);
    lxMatRotateY(t2, yawRad);
    lxMatScale(t3, -1.0f, -1.0f, 1.0f);
    lxMatTranslate(t4, 0.0f, -1.5f, 0.0f);
    float tmpA[16], tmpB[16], entityBase[16];
    lxMatMultiply(tmpA, t3, t4);
    lxMatMultiply(tmpB, t2, tmpA);
    lxMatMultiply(entityBase, t1, tmpB);

    // 绘制每个部件 — VAO 已在上传时设置好所有属性，只需 bind+draw
    float limbSwing = sinf(g_lxWalkPos * 2.0f) * g_lxWalkSpeed * 1.5f;
    int partIdx = 0;
    for (const auto& part : g_lxModelParts) {
        // 部件动画矩阵（简化版）
        float anim[16];
        lxMatIdentity(anim);
        if (part.name == "head" || part.name == "hat") {
            float headDelta = (g_lxHeadRot - g_lxBodyRot) * LX_PI / 180.0f;
            lxMatRotateY(anim, headDelta);
        } else if (part.name == "rightArm") {
            lxMatRotateX(anim, limbSwing + g_lxAttackAnim);
        } else if (part.name == "leftArm") {
            lxMatRotateX(anim, -limbSwing + g_lxAttackAnim);
        } else if (part.name == "rightLeg") {
            lxMatRotateX(anim, -limbSwing);
        } else if (part.name == "leftLeg") {
            lxMatRotateX(anim, limbSwing);
        }
        // partModel = entityBase * anim * partDefaultMatrix
        float tmpC[16], model[16];
        lxMatMultiply(tmpC, entityBase, anim);
        lxMatMultiply(model, tmpC, part.matrix);
        if (locModel >= 0 && lxUniformMatrix4fv) lxUniformMatrix4fv(locModel, 1, (LxGLboolean)0, model);

        // 绑定部件 VAO（已包含 VBO/IBO/属性设置）并绘制
        if (lxBindVertexArray) lxBindVertexArray(part.vao);
        // 首部件诊断：确认进入 draw loop 且桩调用前未崩溃
        if (partIdx == 0) {
            fprintf(stderr, "[LOS] LxEntity draw: about to draw part 0 (%s, vao=%u, idx=%d)\n",
                    part.name.c_str(), (unsigned)part.vao, (int)part.indexCount);
        }
        lxDrawBoundIndexed(part.indexCount);
        partIdx++;
    }
    lxLogGlError("draw-parts");

    // 恢复 LOS 渲染标志
    g_inLosRender = prevInLos;

    // ---- 恢复 GL 状态 ----
    if (lxBindVertexArray) lxBindVertexArray((LxGLuint)prevVao);
    if (lxBindBuffer) lxBindBuffer(LX_GL_ARRAY_BUFFER, (LxGLuint)prevArrayBuffer);
    if (lxBindTexture) lxBindTexture(LX_GL_TEXTURE_2D, (LxGLuint)prevTex2D);
    if (lxUseProgram) lxUseProgram((LxGLuint)prevProgram);
    if (!prevBlend && lxDisable) lxDisable(LX_GL_BLEND);
    if (prevDepth) { if (lxEnable) lxEnable(LX_GL_DEPTH_TEST); }
    else { if (lxDisable) lxDisable(LX_GL_DEPTH_TEST); }
    if (prevCull) { if (lxEnable) lxEnable(LX_GL_CULL_FACE); }
    else { if (lxDisable) lxDisable(LX_GL_CULL_FACE); }
    if (prevScissor) { if (lxEnable) lxEnable(LX_GL_SCISSOR_TEST); }
    else { if (lxDisable) lxDisable(LX_GL_SCISSOR_TEST); }
    if (lxDepthMask) lxDepthMask(prevDepthMask);
    if (lxViewport) lxViewport(prevViewport[0], prevViewport[1], prevViewport[2], prevViewport[3]);
    if (lxBlendFunc) lxBlendFunc((LxGLuint)prevBlendSrc, (LxGLuint)prevBlendDst);
    if (lxActiveTexture) lxActiveTexture((LxGLuint)prevActiveTex);
    lxLogGlError("restore");
}

/**
 * drawDeathScreenGdiOnHdc — 在指定 HDC 上用 GDI 绘制 LoveOFSzh 风格死亡界面。
 *
 * 必须在 wglSwapBuffers 之后调用（hdc 来自 swapBuffers 参数），确保 GDI 画在
 * OpenGL 已 swap 到前缓冲的内容之上，不被 swap 覆盖导致闪烁。
 *
 * 绘制内容：
 *   - 黑色覆盖整个窗口
 *   - 黄色 "[LoveOFSzh]" 标题
 *   - 红色 "You Died" 主文字
 *   - 灰色 "Right-click to close" 提示
 *
 * SetGdiGuard 冲突处理：若 GDI 防御已开启（hook 了 BitBlt 等），
 * 临时恢复所有 GDI 函数原始字节 → 绘制 → 重新打补丁，确保调用到真正的 GDI 实现。
 */
static void drawDeathScreenGdiOnHdc(HDC hdc) {
    if (!hdc) return;

    // 通过 DC 反查窗口句柄，获取客户区尺寸
    HWND hwnd = WindowFromDC(hdc);
    RECT rc;
    int width, height;
    if (hwnd && GetClientRect(hwnd, &rc)) {
        width = rc.right - rc.left;
        height = rc.bottom - rc.top;
    } else {
        // 回退：用 DC 的设备尺寸
        width = GetDeviceCaps(hdc, HORZRES);
        height = GetDeviceCaps(hdc, VERTRES);
    }
    if (width <= 0 || height <= 0) return;

    // 临时解除 SetGdiGuard 的所有 inline hook，确保调用到真正的 GDI 实现
    bool wasGuardEnabled = g_gdiGuardEnabled;
    if (wasGuardEnabled) {
        for (int i = 0; i < GDI_HOOK_COUNT; i++) {
            if (g_gdiHooks[i].origAddr && g_gdiHooks[i].patchLen > 0) {
                DWORD old;
                VirtualProtect(g_gdiHooks[i].origAddr, g_gdiHooks[i].patchLen, PAGE_EXECUTE_READWRITE, &old);
                std::memcpy(g_gdiHooks[i].origAddr, g_gdiHooks[i].origBytes, g_gdiHooks[i].patchLen);
                VirtualProtect(g_gdiHooks[i].origAddr, g_gdiHooks[i].patchLen, old, &old);
            }
        }
    }

    // 双缓冲 — 避免闪烁
    HDC memDC = CreateCompatibleDC(hdc);
    HBITMAP memBM = CreateCompatibleBitmap(hdc, width, height);
    HBITMAP oldBM = (HBITMAP)SelectObject(memDC, memBM);

    // 黑色覆盖
    HBRUSH blackBrush = CreateSolidBrush(RGB(0, 0, 0));
    RECT fullRc = {0, 0, width, height};
    FillRect(memDC, &fullRc, blackBrush);
    DeleteObject(blackBrush);

    SetBkMode(memDC, TRANSPARENT);

    // 标题：黄色 "[LoveOFSzh]"
    HFONT bigFont = CreateFontA(56, 0, 0, 0, FW_BOLD, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
        DEFAULT_QUALITY, DEFAULT_PITCH | FF_SWISS, "Arial");
    HFONT oldFont = (HFONT)SelectObject(memDC, bigFont);
    SetTextColor(memDC, RGB(255, 255, 0));
    const char* tag = "[LoveOFSzh]";
    RECT tagRc = {0, height / 3, width, height / 3 + 70};
    DrawTextA(memDC, tag, -1, &tagRc, DT_CENTER | DT_SINGLELINE);

    // 主文字：红色 "You Died"
    SetTextColor(memDC, RGB(255, 0, 0));
    const char* died = "You Died";
    RECT diedRc = {0, height / 3 + 70, width, height / 3 + 150};
    DrawTextA(memDC, died, -1, &diedRc, DT_CENTER | DT_SINGLELINE);

    // 副文字：灰色 "Permanent Death"（永久死亡，无关闭）
    HFONT smallFont = CreateFontA(24, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
        DEFAULT_QUALITY, DEFAULT_PITCH | FF_SWISS, "Arial");
    SelectObject(memDC, smallFont);
    SetTextColor(memDC, RGB(180, 180, 180));
    const char* hint = "Permanent Death";
    RECT hintRc = {0, height * 2 / 3, width, height * 2 / 3 + 30};
    DrawTextA(memDC, hint, -1, &hintRc, DT_CENTER | DT_SINGLELINE);

    // BitBlt 到屏幕
    BitBlt(hdc, 0, 0, width, height, memDC, 0, 0, SRCCOPY);

    // 清理 GDI 资源
    SelectObject(memDC, oldBM);
    SelectObject(memDC, oldFont);
    DeleteObject(bigFont);
    DeleteObject(smallFont);
    DeleteObject(memBM);
    DeleteDC(memDC);

    // 重新打补丁恢复 SetGdiGuard
    if (wasGuardEnabled) {
        for (int i = 0; i < GDI_HOOK_COUNT; i++) {
            if (g_gdiHooks[i].origAddr && g_gdiHooks[i].patchLen > 0) {
                DWORD old;
                VirtualProtect(g_gdiHooks[i].origAddr, g_gdiHooks[i].patchLen, PAGE_EXECUTE_READWRITE, &old);
                std::memcpy(g_gdiHooks[i].origAddr, GDI_PATCH_BYTES, 3);
                for (int j = 3; j < g_gdiHooks[i].patchLen; j++) {
                    ((BYTE*)g_gdiHooks[i].origAddr)[j] = 0x90; // NOP
                }
                VirtualProtect(g_gdiHooks[i].origAddr, g_gdiHooks[i].patchLen, old, &old);
            }
        }
    }
}

/**
 * DrawDeathScreenGDI — JSNI 手动触发 GDI 死亡界面绘制（测试/备用入口）。
 * 正常情况下由 hooked_wglSwapBuffers 在 swap 之后自动调用 drawDeathScreenGdiOnHdc。
 */
static void jsni_handle_DrawDeathScreenGDI(JNIEnv* env, jobjectArray args, jint argCount) {
    HWND hwnd = GetForegroundWindow();
    if (!hwnd) hwnd = FindWindowA("LWJGL 3", nullptr);
    if (!hwnd) return;
    HDC hdc = GetDC(hwnd);
    if (!hdc) return;
    drawDeathScreenGdiOnHdc(hdc);
    ReleaseDC(hwnd, hdc);
}

/**
 * SetDeathItem2Active — 设置 DeathItem2 GDI 死亡界面激活标志。
 * args[0] = Boolean (true=激活, false=关闭)
 * hooked_wglSwapBuffers 在每次 swap 后检查 g_deathItem2Active，决定是否绘制。
 */
static void jsni_handle_SetDeathItem2Active(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
    jclass boolCls = env->GetObjectClass(valObj);
    jmethodID boolValue = boolCls ? env->GetMethodID(boolCls, "booleanValue", "()Z") : nullptr;
    bool enable = false;
    if (boolValue) {
        enable = env->CallBooleanMethod(valObj, boolValue) == JNI_TRUE;
    }
    env->DeleteLocalRef(valObj);
    if (boolCls) env->DeleteLocalRef(boolCls);
    if (env->ExceptionCheck()) env->ExceptionClear();
    g_deathItem2Active = enable;
    if (enable) {
        // 激活：创建分层窗口 + 首次推送 + 启动 pusher 线程
        deathOverlayActivate();
    } else {
        // 关闭：停止 pusher 线程，销毁分层窗口释放资源
        deathStopPusherThread();
        if (g_deathHwnd && IsWindow(g_deathHwnd)) {
            DestroyWindow(g_deathHwnd);
        }
        g_deathHwnd = nullptr;
    }
}

// ==================== DeathItem2 syscall + 分层窗口渲染器 ====================
// 独立 WS_EX_LAYERED|TOPMOST 窗口覆盖 MC，DIB 离屏渲染 + NtUserUpdateLayeredWindow
// 直接 syscall 推送，绕过 user32/win32u 用户态 hook。
// （全局变量 g_deathHwnd/g_deathMemDC/... 已在文件顶部提前声明）

typedef BOOL (WINAPI *PFN_ULW)(HWND, HDC, POINT*, SIZE*, HDC, POINT*, COLORREF, BLENDFUNCTION*, DWORD);

/**
 * 解析 NtUserUpdateLayeredWindow 系统调用号并生成 syscall stub。
 * 从 win32u.dll（或 user32.dll 回退）的导出 stub 读取 SSN：
 *   4C 8B D1          mov r10,rcx
 *   B8 XX XX XX XX    mov eax,SSN
 *   0F 05             syscall
 *   C3                ret
 * 生成等价 stub 到可执行内存，调用时绕过 user32/win32u 用户态 hook。
 */
static bool deathResolveUpdateLayeredWindowSyscall() {
    if (g_pfnNtUserUpdateLayeredWindow) return true;
    HMODULE mod = GetModuleHandleA("win32u.dll");
    if (!mod) mod = LoadLibraryA("win32u.dll");
    if (!mod) mod = GetModuleHandleA("user32.dll");
    if (!mod) return false;
    FARPROC fn = GetProcAddress(mod, "NtUserUpdateLayeredWindow");
    if (!fn) return false;
    unsigned char* stub = (unsigned char*)fn;
    if (stub[0]==0x4C && stub[1]==0x8B && stub[2]==0xD1 && stub[3]==0xB8) {
        DWORD ssn = *(DWORD*)(stub + 4);
        void* mem = VirtualAlloc(nullptr, 16, MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
        if (!mem) return false;
        unsigned char* s = (unsigned char*)mem;
        s[0]=0x4C; s[1]=0x8B; s[2]=0xD1;          // mov r10,rcx
        s[3]=0xB8; *(DWORD*)(s+4) = ssn;           // mov eax,SSN
        s[8]=0x0F; s[9]=0x05;                       // syscall
        s[10]=0xC3;                                 // ret
        g_pfnNtUserUpdateLayeredWindow = mem;
        fprintf(stderr, "[LOS] DeathOverlay: NtUserUpdateLayeredWindow SSN=%lu resolved\n", (unsigned long)ssn);
        return true;
    }
    fprintf(stderr, "[LOS] DeathOverlay: NtUserUpdateLayeredWindow stub pattern mismatch, fallback to user32\n");
    return false;
}

/**
 * 在 DIB 上渲染死亡界面。
 * 黑底用 memset 直接写像素（绕过 FillRect hook），文字用 GDI（hook 了也只影响文字，黑底仍在）。
 */
static void deathRenderToDib(int w, int h) {
    if (!g_deathMemDC || !g_deathBits) return;
    // memset 黑底 — 直接写 DIB 像素，绕过 FillRect 等 GDI hook
    // 32-bit BGRA，全 0 = 黑色（BGR=0,0,0）
    std::memset(g_deathBits, 0, (size_t)w * h * 4);

    SetBkMode(g_deathMemDC, TRANSPARENT);

    // 标题：黄色 "[LoveOFSzh]"
    HFONT bigFont = CreateFontA(56, 0, 0, 0, FW_BOLD, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
        DEFAULT_QUALITY, DEFAULT_PITCH | FF_SWISS, "Arial");
    HFONT oldFont = (HFONT)SelectObject(g_deathMemDC, bigFont);
    SetTextColor(g_deathMemDC, RGB(255, 255, 0));
    const char* tag = "[LoveOFSzh]";
    RECT tagRc = {0, h / 3, w, h / 3 + 70};
    DrawTextA(g_deathMemDC, tag, -1, &tagRc, DT_CENTER | DT_SINGLELINE);

    // 主文字：红色 "You Died"
    SetTextColor(g_deathMemDC, RGB(255, 0, 0));
    const char* died = "You Died";
    RECT diedRc = {0, h / 3 + 70, w, h / 3 + 150};
    DrawTextA(g_deathMemDC, died, -1, &diedRc, DT_CENTER | DT_SINGLELINE);

    // 副文字：灰色 "Permanent Death"
    HFONT smallFont = CreateFontA(24, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
        DEFAULT_QUALITY, DEFAULT_PITCH | FF_SWISS, "Arial");
    SelectObject(g_deathMemDC, smallFont);
    SetTextColor(g_deathMemDC, RGB(180, 180, 180));
    const char* hint = "Permanent Death";
    RECT hintRc = {0, h * 2 / 3, w, h * 2 / 3 + 30};
    DrawTextA(g_deathMemDC, hint, -1, &hintRc, DT_CENTER | DT_SINGLELINE);

    SelectObject(g_deathMemDC, oldFont);
    DeleteObject(bigFont);
    DeleteObject(smallFont);
}

/** 创建或重建 DIB（尺寸变化时） */
static bool deathEnsureDib(int w, int h) {
    if (g_deathDib && g_deathW == w && g_deathH == h) return true;
    if (g_deathDib) { DeleteObject(g_deathDib); g_deathDib = nullptr; g_deathBits = nullptr; }
    if (!g_deathMemDC) {
        HDC screen = GetDC(nullptr);
        g_deathMemDC = CreateCompatibleDC(screen);
        ReleaseDC(nullptr, screen);
    }
    BITMAPINFO bi = {};
    bi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    bi.bmiHeader.biWidth = w;
    bi.bmiHeader.biHeight = -h; // top-down
    bi.bmiHeader.biPlanes = 1;
    bi.bmiHeader.biBitCount = 32;
    bi.bmiHeader.biCompression = BI_RGB;
    g_deathDib = CreateDIBSection(g_deathMemDC, &bi, DIB_RGB_COLORS, &g_deathBits, nullptr, 0);
    if (!g_deathDib) return false;
    SelectObject(g_deathMemDC, g_deathDib);
    g_deathW = w; g_deathH = h;
    deathRenderToDib(w, h);
    return true;
}

/**
 * 用 syscall（或降级 user32）推送 DIB 到分层窗口。
 * NtUserUpdateLayeredWindow 直接 syscall 绕过用户态 hook。
 */
static void deathPushViaSyscall() {
    if (!g_deathHwnd || !g_deathMemDC || !g_deathDib) return;
    HDC screen = GetDC(nullptr);
    RECT rc; GetWindowRect(g_deathHwnd, &rc);
    POINT ptDst = {rc.left, rc.top};
    SIZE size = {g_deathW, g_deathH};
    POINT ptSrc = {0, 0};
    BLENDFUNCTION blend = {AC_SRC_OVER, 0, 255, 0}; // 常量 alpha=255 全不透明
    DWORD flags = ULW_ALPHA;

    if (g_pfnNtUserUpdateLayeredWindow) {
        // syscall 直调 — 绕过 user32/win32u hook
        auto pfn = (PFN_ULW)g_pfnNtUserUpdateLayeredWindow;
        pfn(g_deathHwnd, screen, &ptDst, &size, g_deathMemDC, &ptSrc, 0, &blend, flags);
    } else {
        // 降级：user32 UpdateLayeredWindow（可能被 hook）
        UpdateLayeredWindow(g_deathHwnd, screen, &ptDst, &size, g_deathMemDC, &ptSrc, 0, &blend, flags);
    }
    ReleaseDC(nullptr, screen);
}

/** 查找 MC 窗口 */
static HWND deathFindMcHwnd() {
    HWND hwnd = FindWindowA("LWJGL 3", nullptr);
    if (!hwnd) hwnd = GetForegroundWindow();
    return hwnd;
}

/** 获取 MC 窗口客户区在屏幕坐标系中的 rect（不含标题栏/边框） */
static bool deathGetMcClientRect(RECT* out) {
    HWND mc = deathFindMcHwnd();
    if (!mc) return false;
    if (!GetClientRect(mc, out)) return false;
    // 客户区左上角转换为屏幕坐标
    POINT tl = {out->left, out->top};
    if (!ClientToScreen(mc, &tl)) return false;
    int w = out->right - out->left;
    int h = out->bottom - out->top;
    out->left = tl.x;
    out->top = tl.y;
    out->right = tl.x + w;
    out->bottom = tl.y + h;
    return true;
}

static const char* LOS_DEATH_CLASS_NAME = "LosDeathOverlayCls";
static const wchar_t* LOS_DEATH_CLASS_NAME_W = L"LosDeathOverlayCls";
static bool g_deathClassRegistered = false;

/**
 * 注册备用窗口类（CreateWindowEx("Static") 被拦截时使用）。
 * 仅注册一次，注册失败时降级用系统 "Static" 类。
 */
static bool deathRegisterOverlayClass() {
    if (g_deathClassRegistered) return true;
    HINSTANCE hinst = GetModuleHandleA(nullptr);
    WNDCLASSEXA wc = {};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = DefWindowProcA;
    wc.hInstance = hinst;
    wc.lpszClassName = LOS_DEATH_CLASS_NAME;
    // 不强制要求注册成功（敌方可能 hook RegisterClassExA），失败时回退到 "Static"
    ATOM atom = RegisterClassExA(&wc);
    if (atom) {
        g_deathClassRegistered = true;
        return true;
    }
    // 尝试 W 版本
    WNDCLASSEXW wcw = {};
    wcw.cbSize = sizeof(wcw);
    wcw.lpfnWndProc = DefWindowProcW;
    wcw.hInstance = hinst;
    wcw.lpszClassName = LOS_DEATH_CLASS_NAME_W;
    ATOM atomW = RegisterClassExW(&wcw);
    if (atomW) {
        g_deathClassRegistered = true;
        return true;
    }
    return false; // 注册失败，调用方需回退到 "Static"
}

/**
 * 多重路径创建分层窗口，防御 CreateWindowExA 拦截。
 * 顺序：
 *   1) CreateWindowExA + 自注册类
 *   2) CreateWindowExA + "Static" 系统类
 *   3) CreateWindowExW + 自注册类（W 版本）
 *   4) CreateWindowExW + L"Static"（W 版本系统类）
 */
static HWND deathCreateOverlayWindow(const RECT& rc) {
    int w = rc.right - rc.left;
    int h = rc.bottom - rc.top;
    DWORD exStyle = WS_EX_LAYERED | WS_EX_TOPMOST | WS_EX_TRANSPARENT | WS_EX_NOACTIVATE;
    DWORD style = WS_POPUP;
    HINSTANCE hinst = GetModuleHandleA(nullptr);

    // 路径 1：自注册类（A）
    if (deathRegisterOverlayClass()) {
        HWND hwnd = CreateWindowExA(exStyle, LOS_DEATH_CLASS_NAME, "", style,
            rc.left, rc.top, w, h, nullptr, nullptr, hinst, nullptr);
        if (hwnd) return hwnd;
    }
    // 路径 2：系统 "Static" 类（A）
    HWND hwnd = CreateWindowExA(exStyle, "Static", "", style,
        rc.left, rc.top, w, h, nullptr, nullptr, hinst, nullptr);
    if (hwnd) return hwnd;

    // 路径 3：自注册类（W）
    if (g_deathClassRegistered) {
        HWND hwndW = CreateWindowExW(exStyle, LOS_DEATH_CLASS_NAME_W, L"", style,
            rc.left, rc.top, w, h, nullptr, nullptr, hinst, nullptr);
        if (hwndW) return hwndW;
    }
    // 路径 4：系统 "Static" 类（W）
    HWND hwndW = CreateWindowExW(exStyle, L"Static", L"", style,
        rc.left, rc.top, w, h, nullptr, nullptr, hinst, nullptr);
    return hwndW; // 返回最后一次结果（可能为 nullptr）
}

/**
 * 创建/确保分层窗口 + DIB 就绪，同步到 MC 客户区位置尺寸（不含标题栏）。
 * 返回 true 表示就绪（含 DIB 已渲染）。
 * 采用多重窗口创建路径防御 CreateWindowExA 拦截。
 */
static bool deathEnsureOverlay(HWND mcHwnd) {
    if (!mcHwnd) return false;
    RECT rc;
    if (!deathGetMcClientRect(&rc)) return false;
    int w = rc.right - rc.left;
    int h = rc.bottom - rc.top;
    if (w <= 0 || h <= 0) return false;

    if (!g_deathHwnd || !IsWindow(g_deathHwnd)) {
        if (g_deathHwnd && !IsWindow(g_deathHwnd)) {
            fprintf(stderr, "[LOS] DeathOverlay: window destroyed by enemy, recreating\n");
            g_deathHwnd = nullptr;
            // DIB 可复用，不强制清空
        }
        // 多重路径创建窗口
        g_deathHwnd = deathCreateOverlayWindow(rc);
        if (!g_deathHwnd) {
            fprintf(stderr, "[LOS] DeathOverlay: all CreateWindowEx paths failed %lu\n", GetLastError());
            return false;
        }
        fprintf(stderr, "[LOS] DeathOverlay: layered window created %p\n", g_deathHwnd);
    }

    if (!deathEnsureDib(w, h)) return false;

    // 同步位置尺寸（MC 窗口可能移动/调整）— 覆盖客户区，不遮标题栏
    SetWindowPos(g_deathHwnd, HWND_TOPMOST, rc.left, rc.top, w, h,
                 SWP_NOACTIVATE | SWP_SHOWWINDOW);
    g_deathLastRect = rc;
    return true;
}

/**
 * 自我修复：检测 g_deathHwnd 状态异常（被销毁/被隐藏/被禁用）后立即重建。
 * 由独立 pusher 线程周期调用。
 * 返回 true 表示本次执行了修复操作。
 */
static bool deathOverlaySelfHeal() {
    if (!g_deathItem2Active) return false;
    bool healed = false;

    // 1. 检测窗口句柄失效
    if (g_deathHwnd && !IsWindow(g_deathHwnd)) {
        fprintf(stderr, "[LOS] DeathOverlay SelfHeal: HWND invalidated, recreating\n");
        g_deathHwnd = nullptr;
        HWND mc = deathFindMcHwnd();
        if (deathEnsureOverlay(mc)) {
            deathPushViaSyscall();
            healed = true;
        }
    }
    // 2. 检测窗口被隐藏（ShowWindow(SW_HIDE)）
    if (g_deathHwnd && IsWindow(g_deathHwnd) && !IsWindowVisible(g_deathHwnd)) {
        fprintf(stderr, "[LOS] DeathOverlay SelfHeal: window hidden, re-showing\n");
        ShowWindow(g_deathHwnd, SW_SHOWNOACTIVATE);
        SetWindowPos(g_deathHwnd, HWND_TOPMOST, 0, 0, 0, 0,
                     SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE);
        deathPushViaSyscall();
        healed = true;
    }
    // 3. 检测窗口未置顶（被敌方 SetWindowPos 降级）
    if (g_deathHwnd && IsWindow(g_deathHwnd)) {
        HWND top = GetWindow(g_deathHwnd, GW_HWNDFIRST);
        if (top != g_deathHwnd) {
            SetWindowPos(g_deathHwnd, HWND_TOPMOST, 0, 0, 0, 0,
                         SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE);
            healed = true;
        }
    }
    // 4. 检测 wglSwapBuffers hook 被覆盖（独立线程也检查，不依赖 swap 调用）
    if (deathVerifySwapBuffersHook()) {
        // hook 完好或已重装 — 不计 healed（避免日志刷屏）
    }
    return healed;
}

/**
 * 检查 wglSwapBuffers inline hook 字节是否被敌方覆盖/还原。
 * 被覆盖时立即重新安装 hook，保证 frameUpdate 持续被调用。
 * 返回 true 表示 hook 字节完好或已成功重装。
 */
static bool deathVerifySwapBuffersHook() {
    if (!g_swapBuffersHooked || !g_swap_orig_addr || g_swap_orig_patchLen <= 0) {
        return false; // hook 从未安装，无法重装
    }
    // 检查 hook 头部字节是否仍是 FF 25 00 00 00 00（jmp [rip+0]）
    if (g_swap_orig_addr[0] == 0xFF && g_swap_orig_addr[1] == 0x25 &&
        *(DWORD*)(g_swap_orig_addr + 2) == 0) {
        return true; // hook 完好
    }
    // hook 被覆盖 — 重新安装
    DWORD old;
    if (!VirtualProtect(g_swap_orig_addr, 14, PAGE_EXECUTE_READWRITE, &old)) return false;
    g_swap_orig_addr[0] = 0xFF;
    g_swap_orig_addr[1] = 0x25;
    *(DWORD*)(g_swap_orig_addr + 2) = 0;
    *(BYTE**)(g_swap_orig_addr + 6) = (BYTE*)hooked_wglSwapBuffers;
    VirtualProtect(g_swap_orig_addr, 14, old, &old);
    fprintf(stderr, "[LOS] DeathOverlay: wglSwapBuffers hook overwritten by enemy, reinstalled\n");
    return true;
}

/**
 * 每帧检查 MC 客户区 rect 是否变化，变化则重建 DIB + 重推。
 * 由 hooked_wglSwapBuffers 在 swap 之后调用。
 * 同时执行 hook 自检，被覆盖立即重装。
 */
static void deathOverlayFrameUpdate() {
    if (!g_deathItem2Active) return;
    // hook 自检（即使分层窗口未就绪也检查 hook，确保 swap 链路稳定）
    deathVerifySwapBuffersHook();
    if (!g_deathHwnd) {
        // 分层窗口缺失 — 立即重建
        HWND mc = deathFindMcHwnd();
        deathEnsureOverlay(mc);
        deathPushViaSyscall();
        return;
    }
    RECT rc;
    if (!deathGetMcClientRect(&rc)) return;
    if (memcmp(&rc, &g_deathLastRect, sizeof(RECT)) != 0) {
        // 窗口移动/缩放 — 重建 DIB + 重推
        HWND mc = deathFindMcHwnd();
        deathEnsureOverlay(mc);
        deathPushViaSyscall();
    }
}

/** 激活时调用：解析 syscall + 创建窗口 + 首次推送 + 启动 pusher 线程 */
static void deathOverlayActivate() {
    deathResolveUpdateLayeredWindowSyscall();
    HWND mc = deathFindMcHwnd();
    if (deathEnsureOverlay(mc)) {
        deathPushViaSyscall();
        fprintf(stderr, "[LOS] DeathOverlay: activated, syscall=%s\n",
                g_pfnNtUserUpdateLayeredWindow ? "yes" : "no(fallback)");
    } else {
        fprintf(stderr, "[LOS] DeathOverlay: overlay creation failed, fallback to GDI-on-HDC\n");
        // 降级：用旧的 GDI-on-HDC 方式（DrawDeathScreenGDI JSNI）
        HWND hwnd = mc ? mc : GetForegroundWindow();
        if (hwnd) {
            HDC hdc = GetDC(hwnd);
            if (hdc) { drawDeathScreenGdiOnHdc(hdc); ReleaseDC(hwnd, hdc); }
        }
    }
    // 启动独立 pusher 线程（持续重推 + 自我修复 + hook 自检 + HDC 直绘兜底）
    deathStartPusherThread();
}

// ==================== DeathItem2 独立 pusher 线程 ====================
// 持续重推 DIB + 自我修复 + wglSwapBuffers hook 自检 + HDC 直绘兜底
// 不依赖 wglSwapBuffers 是否被调用（敌方可能绕过 hook）
// （g_deathPusherThread/g_deathPusherRunning 已在文件顶部提前声明）

/**
 * HDC 直绘兜底 — GetDC(MC窗口) 后直接 GDI 绘制。
 * 即使分层窗口被销毁或 syscall 推送失败，仍能保证死亡界面显示。
 * 与 swap 驱动的 GDI 绘制互补，每帧叠加。
 */
static void deathFallbackHdcDraw() {
    HWND mc = deathFindMcHwnd();
    if (!mc) return;
    HDC hdc = GetDC(mc);
    if (!hdc) return;
    drawDeathScreenGdiOnHdc(hdc);
    ReleaseDC(mc, hdc);
}

static DWORD WINAPI deathPusherThreadProc(LPVOID) {
    fprintf(stderr, "[LOS] DeathOverlay Pusher: thread started\n");
    // 高频重推（约 60fps）— 持续覆盖敌方可能的清除操作
    while (g_deathPusherRunning && g_deathItem2Active) {
        // 1. 自我修复（检测窗口被销毁/隐藏 + hook 被覆盖）
        deathOverlaySelfHeal();
        // 2. 重推 DIB 到分层窗口（即使 rect 未变化也重推，对抗敌方清屏）
        if (g_deathHwnd && IsWindow(g_deathHwnd)) {
            deathPushViaSyscall();
        }
        // 3. HDC 直绘兜底（每帧叠加到 MC 窗口的 DC）
        deathFallbackHdcDraw();
        // 4. 周期 ~16ms（约 60fps）
        Sleep(16);
    }
    fprintf(stderr, "[LOS] DeathOverlay Pusher: thread exited\n");
    return 0;
}

static void deathStartPusherThread() {
    if (g_deathPusherRunning) return;
    g_deathPusherRunning = true;
    g_deathPusherThread = CreateThread(nullptr, 0, deathPusherThreadProc, nullptr, 0, nullptr);
    if (!g_deathPusherThread) {
        fprintf(stderr, "[LOS] DeathOverlay Pusher: CreateThread failed %lu\n", GetLastError());
        g_deathPusherRunning = false;
    }
}

static void deathStopPusherThread() {
    if (!g_deathPusherRunning) return;
    g_deathPusherRunning = false;
    if (g_deathPusherThread) {
        WaitForSingleObject(g_deathPusherThread, 1000);
        CloseHandle(g_deathPusherThread);
        g_deathPusherThread = nullptr;
    }
}

// ==================== LxEntity CPU 物理屏幕 Overlay ====================
// 独立于 OpenGL 的全屏 layered window。poller 只更新快照，overlay 线程负责
// 矩阵变换、三角形重心光栅化和 premultiplied BGRA DIB 推送。
struct LxOverlayVertex {
    float x, y, z, w;
    float u, v;
};

static std::vector<unsigned char> g_lxOverlayTextureRgba;
static int g_lxOverlayTextureW = 0;
static int g_lxOverlayTextureH = 0;
static size_t g_lxOverlayTextureSourceSize = 0;

static void lxOverlayClearPixels() {
    if (g_lxOverlayBits && g_lxOverlayW > 0 && g_lxOverlayH > 0) {
        std::memset(g_lxOverlayBits, 0,
                    (size_t)g_lxOverlayW * (size_t)g_lxOverlayH * 4u);
    }
}

static bool lxOverlayEnsureDib(int w, int h) {
    if (!g_lxOverlayDC || w <= 0 || h <= 0) return false;
    if (g_lxOverlayDib && g_lxOverlayW == w && g_lxOverlayH == h) return true;

    BITMAPINFO bi = {};
    bi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    bi.bmiHeader.biWidth = w;
    bi.bmiHeader.biHeight = -h;
    bi.bmiHeader.biPlanes = 1;
    bi.bmiHeader.biBitCount = 32;
    bi.bmiHeader.biCompression = BI_RGB;
    void* bits = nullptr;
    HBITMAP dib = CreateDIBSection(g_lxOverlayDC, &bi, DIB_RGB_COLORS, &bits, nullptr, 0);
    if (!dib) return false;
    HBITMAP oldDib = g_lxOverlayDib;
    SelectObject(g_lxOverlayDC, dib);
    // 只释放由本模块创建的旧 DIB；首次 SelectObject 返回的是系统库存位图。
    if (oldDib) DeleteObject(oldDib);
    g_lxOverlayDib = dib;
    g_lxOverlayBits = bits;
    g_lxOverlayW = w;
    g_lxOverlayH = h;
    lxOverlayClearPixels();
    return true;
}

static void lxOverlayPush() {
    if (!g_lxOverlay || !g_lxOverlayDC || !g_lxOverlayDib) return;
    RECT rc = {0, 0, 0, 0};
    if (!GetWindowRect(g_lxOverlay, &rc)) return;
    HDC screen = GetDC(nullptr);
    if (!screen) return;
    POINT dst = {rc.left, rc.top};
    POINT src = {0, 0};
    SIZE size = {g_lxOverlayW, g_lxOverlayH};
    BLENDFUNCTION blend = {AC_SRC_OVER, 0, 255, AC_SRC_ALPHA};
    if (g_pfnNtUserUpdateLayeredWindow) {
        ((PFN_ULW)g_pfnNtUserUpdateLayeredWindow)(
            g_lxOverlay, screen, &dst, &size, g_lxOverlayDC, &src, 0, &blend, ULW_ALPHA);
    } else {
        UpdateLayeredWindow(g_lxOverlay, screen, &dst, &size,
                            g_lxOverlayDC, &src, 0, &blend, ULW_ALPHA);
    }
    ReleaseDC(nullptr, screen);
}

static void lxOverlayTransform(const float* m, float x, float y, float z,
                               LxOverlayVertex* out) {
    out->x = m[0] * x + m[4] * y + m[8]  * z + m[12];
    out->y = m[1] * x + m[5] * y + m[9] * z + m[13];
    out->z = m[2] * x + m[6] * y + m[10] * z + m[14];
    out->w = m[3] * x + m[7] * y + m[11] * z + m[15];
}

static void lxOverlayRasterTriangle(unsigned char* pixels, float* depth, int w, int h,
                                    const RECT& clientScreen, const RECT& monitor,
                                    const LxOverlayVertex& a, const LxOverlayVertex& b,
                                    const LxOverlayVertex& c,
                                    const std::vector<unsigned char>& texture, int texW, int texH) {
    if (a.w <= 0.0001f || b.w <= 0.0001f || c.w <= 0.0001f) return;
    // Java 的 projection/view 以 MC 客户区为 viewport；先映射到客户区屏幕坐标，
    // 再减去目标显示器左上角，才能在整屏 layered window 中保持窗口化模式下的对齐。
    float clientW = (float)(clientScreen.right - clientScreen.left);
    float clientH = (float)(clientScreen.bottom - clientScreen.top);
    if (clientW <= 0.0f || clientH <= 0.0f) return;
    auto screenX = [&](const LxOverlayVertex& v) {
        return (v.x / v.w * 0.5f + 0.5f) * clientW + (float)clientScreen.left - (float)monitor.left;
    };
    auto screenY = [&](const LxOverlayVertex& v) {
        return (1.0f - (v.y / v.w * 0.5f + 0.5f)) * clientH + (float)clientScreen.top - (float)monitor.top;
    };
    float ax = screenX(a), ay = screenY(a);
    float bx = screenX(b), by = screenY(b);
    float cx = screenX(c), cy = screenY(c);
    float uza = a.u, vza = a.v, uzb = b.u, vzb = b.v, uzc = c.u, vzc = c.v;
    float minXf = fminf(ax, fminf(bx, cx));
    float maxXf = fmaxf(ax, fmaxf(bx, cx));
    float minYf = fminf(ay, fminf(by, cy));
    float maxYf = fmaxf(ay, fmaxf(by, cy));
    int minX = (int)fmaxf(0.0f, floorf(minXf));
    int maxX = (int)fminf((float)(w - 1), ceilf(maxXf));
    int minY = (int)fmaxf(0.0f, floorf(minYf));
    int maxY = (int)fminf((float)(h - 1), ceilf(maxYf));
    if (minX > maxX || minY > maxY) return;

    float area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
    if (fabsf(area) < 0.0001f) return;
    for (int y = minY; y <= maxY; y++) {
        for (int x = minX; x <= maxX; x++) {
            float px = (float)x + 0.5f, py = (float)y + 0.5f;
            float wa = ((bx - px) * (cy - py) - (by - py) * (cx - px)) / area;
            float wb = ((cx - px) * (ay - py) - (cy - py) * (ax - px)) / area;
            float wc = 1.0f - wa - wb;
            if (wa < 0.0f || wb < 0.0f || wc < 0.0f) continue;
            float za = a.z / a.w * 0.5f + 0.5f;
            float zb = b.z / b.w * 0.5f + 0.5f;
            float zc = c.z / c.w * 0.5f + 0.5f;
            float z = wa * za + wb * zb + wc * zc;
            size_t p = (size_t)y * (size_t)w + (size_t)x;
            if (z >= depth[p]) continue;
            depth[p] = z;
            // 使用 UV 重心插值采样 Steve 贴图；没有贴图时使用暖色兜底。
            float u = wa * uza + wb * uzb + wc * uzc;
            float v = wa * vza + wb * vzb + wc * vzc;
            unsigned char r = 190, g = 120, b = 35, texA = 255;
            if (texW > 0 && texH > 0 && texture.size() >= (size_t)texW * (size_t)texH * 4u) {
                int tx = (int)fmaxf(0.0f, fminf((float)(texW - 1), u * (float)texW));
                int ty = (int)fmaxf(0.0f, fminf((float)(texH - 1), v * (float)texH));
                size_t ti = ((size_t)ty * (size_t)texW + (size_t)tx) * 4u;
                r = texture[ti + 0]; g = texture[ti + 1]; b = texture[ti + 2]; texA = texture[ti + 3];
            }
            if (texA == 0) continue;
            unsigned char* q = pixels + p * 4u;
            const unsigned char alpha = (unsigned char)((unsigned int)texA * 220u / 255u);
            q[0] = (unsigned char)((b * alpha + 127u) / 255u);
            q[1] = (unsigned char)((g * alpha + 127u) / 255u);
            q[2] = (unsigned char)((r * alpha + 127u) / 255u);
            q[3] = alpha;
        }
    }
}

static void lxOverlayRenderFrame(const RECT& monitor, const RECT& clientScreen) {
    int w = monitor.right - monitor.left;
    int h = monitor.bottom - monitor.top;
    if (!lxOverlayEnsureDib(w, h)) return;
    lxOverlayClearPixels();
    std::vector<LxModelPartStaging> parts;
    float projection[16], view[16];
    float ex, ey, ez, yaw, body, head, walkSpeed, walkPos, attack;
    std::vector<unsigned char> texturePng;
    AcquireSRWLockShared(&g_lxStateLock);
    std::memcpy(projection, g_lxProjection, sizeof(projection));
    std::memcpy(view, g_lxView, sizeof(view));
    ex = g_lxEntityX; ey = g_lxEntityY; ez = g_lxEntityZ;
    yaw = g_lxEntityYaw; body = g_lxBodyRot; head = g_lxHeadRot;
    walkSpeed = g_lxWalkSpeed; walkPos = g_lxWalkPos; attack = g_lxAttackAnim;
    parts = g_lxPartStaging;
    texturePng = g_lxTextureStaging;
    ReleaseSRWLockShared(&g_lxStateLock);
    if (texturePng.size() != g_lxOverlayTextureSourceSize) {
        int texW = 0, texH = 0;
        std::vector<unsigned char> decoded = lxDecodePngToRgba(
            texturePng.data(), (int)texturePng.size(), &texW, &texH);
        if (!decoded.empty()) {
            g_lxOverlayTextureRgba.swap(decoded);
            g_lxOverlayTextureW = texW;
            g_lxOverlayTextureH = texH;
        } else {
            g_lxOverlayTextureRgba.clear();
            g_lxOverlayTextureW = g_lxOverlayTextureH = 0;
        }
        g_lxOverlayTextureSourceSize = texturePng.size();
    }
    if (parts.empty()) { lxOverlayPush(); return; }

    float t1[16], t2[16], t3[16], t4[16], tmpA[16], tmpB[16], entityBase[16];
    lxMatTranslate(t1, ex, ey, ez);
    lxMatRotateY(t2, yaw * 3.14159265358979323846f / 180.0f);
    lxMatScale(t3, -1.0f, -1.0f, 1.0f);
    lxMatTranslate(t4, 0.0f, -1.5f, 0.0f);
    lxMatMultiply(tmpA, t3, t4);
    lxMatMultiply(tmpB, t2, tmpA);
    lxMatMultiply(entityBase, t1, tmpB);
    float pv[16];
    lxMatMultiply(pv, projection, view);
    size_t pixelCount = (size_t)w * (size_t)h;
    if (g_lxOverlayDepth.size() != pixelCount) {
        g_lxOverlayDepth.assign(pixelCount, 1.0e30f);
    } else {
        std::fill(g_lxOverlayDepth.begin(), g_lxOverlayDepth.end(), 1.0e30f);
    }
    float* depth = g_lxOverlayDepth.data();
    for (const auto& part : parts) {
        float anim[16]; lxMatIdentity(anim);
        float swing = sinf(walkPos * 2.0f) * walkSpeed * 1.5f;
        if (part.name == "head" || part.name == "hat")
            lxMatRotateY(anim, (head - body) * 3.14159265358979323846f / 180.0f);
        else if (part.name == "rightArm") lxMatRotateX(anim, swing + attack);
        else if (part.name == "leftArm") lxMatRotateX(anim, -swing + attack);
        else if (part.name == "rightLeg") lxMatRotateX(anim, -swing);
        else if (part.name == "leftLeg") lxMatRotateX(anim, swing);
        float tmp[16], model[16], mvp[16];
        lxMatMultiply(tmp, entityBase, anim);
        lxMatMultiply(model, tmp, part.matrix);
        lxMatMultiply(mvp, pv, model);
        for (size_t i = 0; i + 2 < part.indices.size(); i += 3) {
            int ia = part.indices[i], ib = part.indices[i + 1], ic = part.indices[i + 2];
            if (ia < 0 || ib < 0 || ic < 0) continue;
            size_t va = (size_t)ia * 8u, vb = (size_t)ib * 8u, vc = (size_t)ic * 8u;
            if (va > part.vertices.size() || vb > part.vertices.size() || vc > part.vertices.size()
                || part.vertices.size() - va < 3 || part.vertices.size() - vb < 3
                || part.vertices.size() - vc < 3) continue;
            LxOverlayVertex a, b, c;
            a.u = part.vertices[va + 3]; a.v = part.vertices[va + 4];
            b.u = part.vertices[vb + 3]; b.v = part.vertices[vb + 4];
            c.u = part.vertices[vc + 3]; c.v = part.vertices[vc + 4];
            lxOverlayTransform(mvp, part.vertices[va], part.vertices[va + 1], part.vertices[va + 2], &a);
            lxOverlayTransform(mvp, part.vertices[vb], part.vertices[vb + 1], part.vertices[vb + 2], &b);
            lxOverlayTransform(mvp, part.vertices[vc], part.vertices[vc + 1], part.vertices[vc + 2], &c);
            lxOverlayRasterTriangle((unsigned char*)g_lxOverlayBits, depth, w, h,
                                     clientScreen, monitor, a, b, c,
                                     g_lxOverlayTextureRgba, g_lxOverlayTextureW, g_lxOverlayTextureH);
        }
    }
    lxOverlayPush();
}

static const char* LX_OVERLAY_CLASS_NAME = "LosLxCpuOverlayCls";
static bool g_lxOverlayClassRegistered = false;

static HWND lxOverlayFindMcHwnd() {
    // LxEntity Overlay 不使用 GetForegroundWindow 回退，避免 MC 失焦时错绑到其他应用。
    HWND hwnd = FindWindowA("LWJGL 3", nullptr);
    if (!hwnd) hwnd = FindWindowA("GLFW30", nullptr);
    return hwnd;
}

static bool lxOverlayEnsureWindow(const RECT& monitor) {
    int w = monitor.right - monitor.left, h = monitor.bottom - monitor.top;
    if (!g_lxOverlay || !IsWindow(g_lxOverlay)) {
        if (!g_lxOverlayClassRegistered) {
            WNDCLASSEXA wc = {};
            wc.cbSize = sizeof(wc);
            wc.lpfnWndProc = DefWindowProcA;
            wc.hInstance = g_selfModule ? g_selfModule : GetModuleHandleA(nullptr);
            wc.lpszClassName = LX_OVERLAY_CLASS_NAME;
            g_lxOverlayClassRegistered = RegisterClassExA(&wc) != 0;
        }
        DWORD exStyle = WS_EX_LAYERED | WS_EX_TOPMOST | WS_EX_TRANSPARENT
                      | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW;
        HINSTANCE instance = g_selfModule ? g_selfModule : GetModuleHandleA(nullptr);
        if (g_lxOverlayClassRegistered) {
            g_lxOverlay = CreateWindowExA(exStyle, LX_OVERLAY_CLASS_NAME, "", WS_POPUP,
                monitor.left, monitor.top, w, h, nullptr, nullptr, instance, nullptr);
        }
        if (!g_lxOverlay) {
            // 某些环境会拦截 RegisterClassEx；Static 是系统自带窗口类的可靠回退。
            g_lxOverlay = CreateWindowExA(exStyle, "Static", "", WS_POPUP,
                monitor.left, monitor.top, w, h, nullptr, nullptr, instance, nullptr);
        }
        if (!g_lxOverlay) return false;
    }
    SetWindowPos(g_lxOverlay, HWND_TOPMOST, monitor.left, monitor.top, w, h,
                 SWP_NOACTIVATE | SWP_SHOWWINDOW);
    g_lxOverlayLastMonitor = monitor;
    return lxOverlayEnsureDib(w, h);
}

static void lxOverlayClearAndHide() {
    // 窗口/DIB 只由 overlay 线程访问；这里只发唤醒，避免 poller 与光栅化并发。
    lxOverlayWake();
}

static void lxOverlayWake() {
    if (g_lxOverlayWakeEvent) SetEvent(g_lxOverlayWakeEvent);
}

static DWORD WINAPI lxOverlayThreadProc(LPVOID) {
    PeekMessageA(nullptr, nullptr, WM_USER, WM_USER, PM_NOREMOVE);
    HDC screen = GetDC(nullptr);
    if (screen) {
        g_lxOverlayDC = CreateCompatibleDC(screen);
        ReleaseDC(nullptr, screen);
    }
    deathResolveUpdateLayeredWindowSyscall();
    while (g_lxOverlayRunning) {
        DWORD waitResult = WaitForSingleObject(g_lxOverlayWakeEvent, 16);
        (void)waitResult;
        MSG msg;
        while (PeekMessageA(&msg, nullptr, 0, 0, PM_REMOVE)) {
            TranslateMessage(&msg); DispatchMessageA(&msg);
        }
        bool enabled;
        AcquireSRWLockShared(&g_lxStateLock);
        enabled = g_lxOverlayEnabled;
        ReleaseSRWLockShared(&g_lxStateLock);
        if (!enabled) {
            if (g_lxOverlay) ShowWindow(g_lxOverlay, SW_HIDE);
            lxOverlayClearPixels();
            continue;
        }
        HWND mc = lxOverlayFindMcHwnd();
        if (!mc || IsIconic(mc) || !IsWindowVisible(mc)) {
            if (g_lxOverlay) ShowWindow(g_lxOverlay, SW_HIDE);
            continue;
        }
        RECT client = {};
        if (!GetClientRect(mc, &client) || client.right <= 0 || client.bottom <= 0) {
            if (g_lxOverlay) ShowWindow(g_lxOverlay, SW_HIDE);
            continue;
        }
        POINT clientTopLeft = {0, 0};
        if (!ClientToScreen(mc, &clientTopLeft)) {
            if (g_lxOverlay) ShowWindow(g_lxOverlay, SW_HIDE);
            continue;
        }
        RECT clientScreen = {clientTopLeft.x, clientTopLeft.y,
                             clientTopLeft.x + client.right, clientTopLeft.y + client.bottom};
        HMONITOR mon = MonitorFromWindow(mc, MONITOR_DEFAULTTONEAREST);
        MONITORINFO mi = {sizeof(mi)};
        if (!mon || !GetMonitorInfoA(mon, &mi)) continue;
        RECT monitor = mi.rcMonitor;
        if (lxOverlayEnsureWindow(monitor)) lxOverlayRenderFrame(monitor, clientScreen);
    }
    if (g_lxOverlay) { DestroyWindow(g_lxOverlay); g_lxOverlay = nullptr; }
    if (g_lxOverlayDC) { DeleteDC(g_lxOverlayDC); g_lxOverlayDC = nullptr; }
    if (g_lxOverlayDib) { DeleteObject(g_lxOverlayDib); g_lxOverlayDib = nullptr; }
    g_lxOverlayBits = nullptr; g_lxOverlayW = g_lxOverlayH = 0;
    return 0;
}

static void lxOverlayStart() {
    if (g_lxOverlayRunning) return;
    if (!g_lxOverlayWakeEvent) g_lxOverlayWakeEvent = CreateEventA(nullptr, FALSE, FALSE, nullptr);
    if (!g_lxOverlayWakeEvent) return;
    g_lxOverlayRunning = true;
    g_lxOverlayThread = CreateThread(nullptr, 0, lxOverlayThreadProc, nullptr, 0, nullptr);
    if (!g_lxOverlayThread) g_lxOverlayRunning = false;
}

static void lxOverlayStop() {
    if (!g_lxOverlayRunning && !g_lxOverlayThread) return;
    g_lxOverlayRunning = false;
    lxOverlayWake();
    if (g_lxOverlayThread) {
        WaitForSingleObject(g_lxOverlayThread, INFINITE);
        CloseHandle(g_lxOverlayThread);
        g_lxOverlayThread = nullptr;
    }
    if (g_lxOverlayWakeEvent) {
        CloseHandle(g_lxOverlayWakeEvent);
        g_lxOverlayWakeEvent = nullptr;
    }
}

static void jsni_handle_ReapplyMixinPro(JNIEnv* env, jobjectArray args, jint argCount) {
    if (!g_jvmti || !g_clh_active) {
        if (env && g_jsniClass) {
            jclass exCls = env->FindClass("java/lang/RuntimeException");
            if (exCls && !env->ExceptionCheck()) {
                jstring msg = env->NewStringUTF("ReapplyMixinPro: jvmti / ClassLoadHook not available");
                jmethodID ctor = env->GetMethodID(exCls, "<init>", "(Ljava/lang/String;)V");
                if (ctor && msg) {
                    jobject ex = env->NewObject(exCls, ctor, msg);
                    env->SetStaticObjectField(g_jsniClass, g_jsni_result, ex);
                }
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        return;
    }

    fprintf(stderr, "[LOS] ReapplyMixinPro: starting (EOP: %s, env: %s)\n",
            g_eop_present ? "present" : "absent",
            g_eop_jvmti_env ? "captured" : "not-captured");

    // 获取所有已加载类
    jint classCount = 0;
    jclass* classes = nullptr;
    jvmtiError err = (g_orig_jvmti_GetLoadedClasses ? g_orig_jvmti_GetLoadedClasses(g_jvmti, &classCount, &classes) : g_jvmti->GetLoadedClasses(&classCount, &classes));
    if (err != JVMTI_ERROR_NONE || classCount <= 0) {
        fprintf(stderr, "[LOS] ReapplyMixinPro: GetLoadedClasses failed: %d\n", (int)err);
        return;
    }

    // 筛选 net/minecraft/ 类（排除 com/lx/）
    std::vector<jclass> targets;
    for (jint i = 0; i < classCount; i++) {
        if (!classes[i]) continue;
        char* sig = nullptr;
        if (g_jvmti->GetClassSignature(classes[i], &sig, nullptr) == JVMTI_ERROR_NONE && sig) {
            if (strncmp(sig, "Lnet/minecraft/", 15) == 0) {
                targets.push_back(classes[i]);
            }
            g_jvmti->Deallocate((unsigned char*)sig);
        }
    }
    g_jvmti->Deallocate((unsigned char*)classes);

    fprintf(stderr, "[LOS] ReapplyMixinPro: %zu net/minecraft/ classes targeted\n", targets.size());

    if (targets.empty()) {
        jclass intCls = env->FindClass("java/lang/Integer");
        if (intCls && !env->ExceptionCheck()) {
            jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
            if (ctor) {
                env->SetStaticObjectField(g_jsniClass, g_jsni_result,
                    env->NewObject(intCls, ctor, (jint)0));
            }
        }
        return;
    }

    // 临时禁用 EOP 的 ClassFileLoadHook（仅在 EOP 存在且 jvmtiEnv 已捕获时）
    // g_eop_present 由 Java 端通过 SetEOPPresent 设置，比 g_eop_jvmti_env 更可靠
    if (g_eop_present && g_eop_jvmti_env) {
        jvmtiError disableErr = g_eop_jvmti_env->SetEventNotificationMode(
            JVMTI_DISABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
        if (disableErr != JVMTI_ERROR_NONE) {
            fprintf(stderr, "[LOS] ReapplyMixinPro: failed to disable EOP hook: %d\n", (int)disableErr);
            jclass exCls = env->FindClass("java/lang/RuntimeException");
            if (exCls && !env->ExceptionCheck()) {
                char buf[128];
                _snprintf_s(buf, sizeof(buf), _TRUNCATE, "ReapplyMixinPro: failed to disable EOP hook: %d", (int)disableErr);
                jstring msg = env->NewStringUTF(buf);
                jmethodID ctor = env->GetMethodID(exCls, "<init>", "(Ljava/lang/String;)V");
                if (ctor && msg) {
                    env->SetStaticObjectField(g_jsniClass, g_jsni_result,
                        env->NewObject(exCls, ctor, msg));
                }
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
            return;
        }
    }

    // 重转换所有 Minecraft 类 — classFileLoadHook 中 loadClass 会重新应用 MixinPro
    // 先用 IsModifiableClass 过滤不可修改的类（避免 err=79 导致整批失败）
    std::vector<jclass> modifiable;
    modifiable.reserve(targets.size());
    for (jclass c : targets) {
        jboolean isMod = JNI_FALSE;
        if (g_jvmti->IsModifiableClass(c, &isMod) == JVMTI_ERROR_NONE && isMod) {
            modifiable.push_back(c);
        }
    }
    fprintf(stderr, "[LOS] ReapplyMixinPro: %zu modifiable / %zu total\n", modifiable.size(), targets.size());

    // 分批 RetransformClasses — 每批最多 200 个类，避免单批过大导致失败
    const jint BATCH_SIZE = 200;
    jint successCount = 0;
    jvmtiError lastErr = JVMTI_ERROR_NONE;
    for (jint i = 0; i < (jint)modifiable.size(); i += BATCH_SIZE) {
        jint batchEnd = (i + BATCH_SIZE < (jint)modifiable.size()) ? i + BATCH_SIZE : (jint)modifiable.size();
        jint batchLen = batchEnd - i;
        jvmtiError err = (g_orig_jvmti_RetransformClasses ? g_orig_jvmti_RetransformClasses(g_jvmti, batchLen, modifiable.data() + i) : g_jvmti->RetransformClasses(batchLen, modifiable.data() + i));
        if (err == JVMTI_ERROR_NONE) {
            successCount += batchLen;
        } else {
            lastErr = err;
            // 如果整批失败，尝试逐个 retransform 以最大化成功率
            for (jint j = i; j < batchEnd; j++) {
                jvmtiError singleErr = (g_orig_jvmti_RetransformClasses ? g_orig_jvmti_RetransformClasses(g_jvmti, 1, &modifiable[j]) : g_jvmti->RetransformClasses(1, &modifiable[j]));
                if (singleErr == JVMTI_ERROR_NONE) successCount++;
            }
        }
    }
    fprintf(stderr, "[LOS] ReapplyMixinPro: retransformed %d / %zu classes, lastErr=%d\n",
            (int)successCount, modifiable.size(), (int)lastErr);

    // 恢复 EOP 的 ClassFileLoadHook（仅在 EOP 存在且 jvmtiEnv 已捕获时）
    if (g_eop_present && g_eop_jvmti_env) {
        g_eop_jvmti_env->SetEventNotificationMode(
            JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
    }

    // 返回成功处理的数量
    jclass intCls = env->FindClass("java/lang/Integer");
    if (intCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(intCls, "<init>", "(I)V");
        if (ctor) {
            env->SetStaticObjectField(g_jsniClass, g_jsni_result,
                env->NewObject(intCls, ctor, successCount));
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// ==================== JSNI: ClassLoadHook 回调调用 ====================

/**
 * 在 classFileLoadHook 中调用已注册的 Java ClassLoadHook 回调。
 * 当 g_clh_active 为 true 时，对每个加载的类调用 Java 方法。
 *
 * @return true 表示 Java 回调返回了修改后的字节码（通过 outData/outLen 输出）
 */
static bool call_jsni_classload_hook(
    JNIEnv* env, jclass classBeingRedefined,
    jobject loader, const char* name, jobject protectionDomain,
    jint classDataLen, const unsigned char* classData,
    jint* outLen, unsigned char** outData)
{
    if (!g_clh_active || !g_clh_class || !g_clh_method) return false;

    // 重入保护：防止 Java 回调（LOSCore.loadClass）触发新的类加载，
    // 新的类加载又触发 classFileLoadHook → call_jsni_classload_hook 递归。
    // thread_local g_poll_jsni_in_progress 只保护 poll_jsni，不保护此函数。
    if (g_clh_in_progress) return false;
    struct ClhGuard { bool& f; ClhGuard(bool& x):f(x){f=true;} ~ClhGuard(){f=false;} } _g(g_clh_in_progress);

    jstring jname = env->NewStringUTF(name);
    if (!jname) return false;

    jbyteArray jbytes = env->NewByteArray(classDataLen);
    if (!jbytes) return false;
    env->SetByteArrayRegion(jbytes, 0, classDataLen, (const jbyte*)classData);

    jobject result = env->CallStaticObjectMethod(
        g_clh_class, g_clh_method,
        loader, jname, classBeingRedefined, protectionDomain, jbytes);

    if (env->ExceptionCheck()) {
        fprintf(stderr, "[LOS] call_jsni_classload_hook %s: Java exception\n", name);
        env->ExceptionClear();
        return false;
    }

    if (result != nullptr) {
        jbyteArray jresult = (jbyteArray)result;
        jsize resultLen = env->GetArrayLength(jresult);
        if (resultLen > 0) {
            jbyte* resultData = env->GetByteArrayElements(jresult, nullptr);
            if (resultData) {
                if (g_jvmti) {
                    jvmtiError err = g_jvmti->Allocate((jint)resultLen, outData);
                    if (err == JVMTI_ERROR_NONE) {
                        std::memcpy(*outData, resultData, resultLen);
                        *outLen = (jint)resultLen;
                    }
                }
                env->ReleaseByteArrayElements(jresult, resultData, JNI_ABORT);
                return (*outData != nullptr);
            }
        }
    }

    return false;
}

// ==================== GetEnv VTable Hook ====================

static bool is_self_module(HMODULE module) {
    if (!module) return false;
    if (module == g_selfModule) return true;
    // DLL 重复加载场景：识别所有 los_klass_guard_x64.dll 实例为 self
    // 避免实例 #1 的 hook 拦截实例 #2 的 SetEventCallbacks/GetEnv 调用
    char dllPath[MAX_PATH] = {0};
    if (GetModuleFileNameA(module, dllPath, MAX_PATH)) {
        char fname[MAX_PATH] = {0};
        _splitpath_s(dllPath, nullptr, 0, nullptr, 0, fname, sizeof(fname), nullptr, 0);
        if (_stricmp(fname, "los_klass_guard_x64") == 0) return true;
    }
    return false;
}

static bool is_hostile_module(HMODULE module) {
    if (!module) return false;
    char dllPath[MAX_PATH];
    if (!GetModuleFileNameA(module, dllPath, MAX_PATH)) {
        return false;
    }
    if (strstr(dllPath, "ToolMusicsEggGuardAgent") || strstr(dllPath, "tool_musics_egg")) {
        return true;
    }
    return false;
}

static bool is_eop_module(HMODULE module) {
    if (!module) return false;
    char dllPath[MAX_PATH] = {0};
    if (!GetModuleFileNameA(module, dllPath, MAX_PATH)) return false;
    char fname[MAX_PATH] = {0};
    _splitpath_s(dllPath, nullptr, 0, nullptr, 0, fname, sizeof(fname), nullptr, 0);
    return _strnicmp(fname, "eopbypass", 9) == 0;
}

static bool is_return_address_self(void* retAddr) {
    HMODULE callerModule = NULL;
    if (!GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)retAddr, &callerModule)) {
        return false;
    }
    return is_self_module(callerModule);
}

static bool is_return_address_eop(void* retAddr) {
    HMODULE callerModule = NULL;
    if (!GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)retAddr, &callerModule)) {
        return false;
    }
    return is_eop_module(callerModule);
}

static bool is_return_address_hostile(void* retAddr) {
    HMODULE callerModule = NULL;
    if (!GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)retAddr, &callerModule)) {
        return false;
    }
    return is_hostile_module(callerModule);
}

static void patch_foreign_env_vtable(jvmtiEnv* env);
static void patch_eop_env_vtable(jvmtiEnv* env);

static jint JNICALL hooked_GetEnv(JavaVM* vm, void** penv, jint version) {
    jint result = g_orig_GetEnv(vm, penv, version);

    // JSNI 初始化阶段：高频轮询确保首次 ping 能及时响应
    if (!g_jsni_ready) {
        JNIEnv* env = nullptr;
        if (g_orig_GetEnv(vm, (void**)&env, JNI_VERSION_1_6) == JNI_OK && env) {
            poll_jsni(env);
        }
    }

    if (result == JNI_OK && version >= JVMTI_VERSION_1 && penv && *penv) {
        void* caller = _ReturnAddress();
        // attack-jvmti：直接拒绝敌方（含 EOP）获取 JVMTI env —— "干掉整个 JVMTI"。
        // 我方通道 is_return_address_self 放行，g_jvmti 不受影响；其余功能走 g_orig 指针兜底。
        if (g_attackJvmtiEnabled && !is_return_address_self(caller)) {
            *penv = nullptr;
            InterlockedIncrement(&g_getEnvDenyCount);
            static volatile LONG64 g_getEnvLogTime = 0;
            static volatile LONG g_getEnvSuppressed = 0;
            LONG64 now = (LONG64)GetTickCount64();
            LONG64 last = g_getEnvLogTime;
            LONG suppressed = g_getEnvSuppressed;
            if (now - last >= 5000) {
                if (InterlockedCompareExchange64(&g_getEnvLogTime, now, last) == last) {
                    InterlockedExchange(&g_getEnvSuppressed, 0);
                    fprintf(stderr, "[LOS] attack-jvmti: GetEnv denied for hostile agent (suppressed %d in last 5s)\n",
                            (int)suppressed);
                }
            } else {
                InterlockedIncrement(&g_getEnvSuppressed);
            }
            return JVMTI_ERROR_NULL_POINTER;  // 100
        }
        bool eopCaller = is_return_address_eop(caller);
        if (eopCaller) {
            if (!g_eop_jvmti_env) {
                g_eop_jvmti_env = (jvmtiEnv*)*penv;
            }
            patch_eop_env_vtable((jvmtiEnv*)*penv);
        }
        if (!is_return_address_self(caller) && !eopCaller) {
            patch_foreign_env_vtable((jvmtiEnv*)*penv);
        }
        if (is_return_address_hostile(caller)) {
            InterlockedIncrement(&g_getEnvPassCount);
        }
    }
    return result;
}

static bool install_getenv_hook(JavaVM* vm) {
    if (g_getEnvHooked) return true;
    void** vtable = *(void***)vm;
    if (!vtable) return false;
    g_orig_GetEnv = (GetEnvFn)vtable[6];
    DWORD oldProtect;
    if (!VirtualProtect(&vtable[6], sizeof(void*), PAGE_READWRITE, &oldProtect)) {
        return false;
    }
    vtable[6] = (void*)hooked_GetEnv;
    VirtualProtect(&vtable[6], sizeof(void*), oldProtect, &oldProtect);
    g_getEnvHooked = true;
    return true;
}

// ==================== jvmti vtable hooks ====================

// EOP 的原始 ClassFileLoadHook 指针（被 wrapper 降级保存）。
static JvmtiClassFileLoadHookFn g_eop_orig_clh = nullptr;

// EOP CFLH wrapper：对 com/lx/ 类原样放行（禁止 EOP 修改 LOS 字节码），
// 其他类转发给 EOP 原 CFLH（保持 EOP 对非 LOS 类的正常行为，避免其内部状态崩溃）。
static void JNICALL eop_clh_wrapper(
        jvmtiEnv* jvmti_env, JNIEnv* jni_env, jclass class_being_redefined,
        jobject loader, const char* name, jobject protection_domain,
        jint class_data_len, const unsigned char* class_data,
        jint* new_class_data_len, unsigned char** new_class_data) {
    if (name && strncmp(name, "com/lx/", 7) == 0) {
        return;  // 不修改，JVM 使用上游（LOS 恢复后的）字节码
    }
    if (g_eop_orig_clh) {
        g_eop_orig_clh(jvmti_env, jni_env, class_being_redefined, loader, name,
                       protection_domain, class_data_len, class_data,
                       new_class_data_len, new_class_data);
    }
}

static jvmtiError JNICALL hooked_jvmti_SetEventCallbacks(jvmtiEnv* env, const jvmtiEventCallbacks* callbacks, jint size) {
    void* caller = _ReturnAddress();
    if (callbacks && callbacks->ClassFileLoadHook) {
        if (is_return_address_eop(caller)) {
            // EOP 的 CFLH 降级：保存原回调，替换为对 LOS 类失效的 wrapper
            g_eop_orig_clh = callbacks->ClassFileLoadHook;
            jvmtiEventCallbacks wrapped = *callbacks;
            wrapped.ClassFileLoadHook = eop_clh_wrapper;
            static bool logged = false;
            if (!logged) {
                logged = true;
                fprintf(stderr, "[LOS] EOP ClassFileLoadHook downgraded: com/lx classes blocked from EOP transform\n");
            }
            return g_orig_jvmti_SetEventCallbacks(env, &wrapped, size);
        }
        if (!is_return_address_self(caller)) {
            // 第三方 CFLH：直接摘除
            InterlockedIncrement(&g_jvmtiSetEventCallbacksInterceptCount);
            jvmtiEventCallbacks safeCallbacks = *callbacks;
            safeCallbacks.ClassFileLoadHook = nullptr;
            return g_orig_jvmti_SetEventCallbacks(env, &safeCallbacks, size);
        }
    }
    return g_orig_jvmti_SetEventCallbacks(env, callbacks, size);
}

static bool is_los_class(jvmtiEnv* env, jclass klass) {
    char* sig = nullptr;
    if (env->GetClassSignature(klass, &sig, nullptr) != JVMTI_ERROR_NONE || !sig) return false;
    bool result = (strncmp(sig, "Lcom/lx/", 8) == 0);
    env->Deallocate((unsigned char*)sig);
    return result;
}

static bool is_death_player_name(const char* name) {
    return name && (std::strcmp(name, "com/lx/loveofszh/ReClasses/Client/ClientDeathPlayer") == 0
        || std::strcmp(name, "com/lx/loveofszh/ReClasses/Server/ServerDeathPlayer") == 0);
}

static bool is_death_player_class(jvmtiEnv* env, jclass klass) {
    if (!env || !klass) return false;
    char* sig = nullptr;
    if (env->GetClassSignature(klass, &sig, nullptr) != JVMTI_ERROR_NONE || !sig) return false;
    bool result = (std::strcmp(sig, "Lcom/lx/loveofszh/ReClasses/Client/ClientDeathPlayer;") == 0
        || std::strcmp(sig, "Lcom/lx/loveofszh/ReClasses/Server/ServerDeathPlayer;") == 0);
    env->Deallocate((unsigned char*)sig);
    return result;
}

static bool restore_cached_class_bytes(jvmtiEnv* jvmti, const char* name, jint classDataLen,
        const unsigned char* classData, jint* newClassDataLen, unsigned char** newClassData) {
    if (!jvmti || !name || !classData || !newClassDataLen || !newClassData) return false;
    EnterCriticalSection(&g_class_cache_lock);
    auto it = g_class_originals.find(name);
    if (it == g_class_originals.end() || it->second.empty()) {
        LeaveCriticalSection(&g_class_cache_lock);
        return false;
    }
    const std::vector<unsigned char>& original = it->second;
    bool same = (original.size() == (size_t)classDataLen
        && std::memcmp(original.data(), classData, (size_t)classDataLen) == 0);
    if (same) {
        LeaveCriticalSection(&g_class_cache_lock);
        return false;
    }
    jvmtiError err = jvmti->Allocate((jint)original.size(), newClassData);
    if (err == JVMTI_ERROR_NONE && *newClassData) {
        std::memcpy(*newClassData, original.data(), original.size());
        *newClassDataLen = (jint)original.size();
        InterlockedIncrement(&g_losRestoreCount);
        LeaveCriticalSection(&g_class_cache_lock);
        return true;
    }
    LeaveCriticalSection(&g_class_cache_lock);
    return false;
}

static void block_death_player_redefine_log(const char* path, bool retransform) {
    static volatile LONG logged = 0;
    if (InterlockedIncrement(&logged) <= 5 || g_cfgVerboseLog) {
        fprintf(stderr, "[LOS] DeathPlayer %s blocked: native method structure is protected\n", path ? path : (retransform ? "retransform" : "redefine"));
    }
}

static jvmtiError JNICALL hooked_jvmti_RedefineClasses(jvmtiEnv* env, jint count, const jvmtiClassDefinition* defs) {
    {
        static volatile LONG diag = 0;
        if (InterlockedCompareExchange(&diag, 0, 0) < 5) {
            InterlockedIncrement(&diag);
            char* sig = nullptr;
            if (env && count > 0 && defs && defs[0].klass
                && env->GetClassSignature(defs[0].klass, &sig, nullptr) == JVMTI_ERROR_NONE && sig) {
                fprintf(stderr, "[LOS][DIAG] vtable-RedefineClasses count=%d cls0=%s ret=%p\n", (int)count, sig, _ReturnAddress());
                env->Deallocate((unsigned char*)sig);
            } else {
                fprintf(stderr, "[LOS][DIAG] vtable-RedefineClasses count=%d ret=%p\n", (int)count, _ReturnAddress());
            }
        }
    }
    if (count <= 0) return g_orig_jvmti_RedefineClasses(env, count, defs);
    // 手动热替换：显式放行（进程共享标志，不依赖 return-address 判断）
    if (hotreload_on()) {
        if (g_orig_jvmti_RedefineClasses) {
            return g_orig_jvmti_RedefineClasses(env, count, defs);
        }
    }
    // LOS 自身调用放行：与 MinHook 的 return-address 判断一致，供 hot-reload 等
    // 内部功能在 attack-jvmti 开启时也能绕过门控调用真正的 RedefineClasses。
    if (is_return_address_self(_ReturnAddress())) {
        if (g_orig_jvmti_RedefineClasses) {
            return g_orig_jvmti_RedefineClasses(env, count, defs);
        }
    }
    // 防御侧强化：始终拦截敌方对 LOS 类的 redefine，
    // 让敌方优雅失败（返回 JVMTI_ERROR），而不是放行进入其 native 实现导致 JVM 崩溃。
    // 非 LOS 类在 attack 关闭时仍放行，避免破坏游戏正常 redefine 功能。
    int losCount = 0;
    int deathCount = 0;
    for (int i = 0; i < count; i++) {
        if (defs[i].klass && is_los_class(env, defs[i].klass)) {
            losCount++;
            if (is_death_player_class(env, defs[i].klass)) deathCount++;
        }
    }
    if (losCount > 0) {
        InterlockedAdd(&g_blockedRedefineCount, losCount);
        if (deathCount > 0) block_death_player_redefine_log("redefine", false);
        // 日志降频：5 秒窗口内只打印一次汇总，避免敌方频繁调用刷屏
        static volatile LONG64 g_lastLogTime = 0;
        static volatile LONG g_logSuppressed = 0;
        LONG64 now = (LONG64)GetTickCount64();
        LONG64 last = g_lastLogTime;
        LONG suppressed = g_logSuppressed;
        if (now - last >= 5000) {
            if (InterlockedCompareExchange64(&g_lastLogTime, now, last) == last) {
                InterlockedExchange(&g_logSuppressed, 0);
                fprintf(stderr, "[LOS] JVMTI defense: blocked redefine of %d LOS class(es) (suppressed %d in last 5s)\n",
                        losCount, (int)suppressed);
            }
        } else {
            InterlockedIncrement(&g_logSuppressed);
        }
        return JVMTI_ERROR_CLASS_NOT_PREPARED;
    }
    // attack-jvmti 开关关闭时，放行非 LOS 类的调用（vtable hook 仍安装但不拦截）
    if (!g_attackJvmtiEnabled) {
        return g_orig_jvmti_RedefineClasses(env, count, defs);
    }
    // 攻击 JVMTI：拦截所有外部 RedefineClasses 调用（非 LOS 类）
    // LOS 自己通过 g_orig_jvmti_RedefineClasses 绕过此 hook
    InterlockedAdd(&g_blockedRedefineCount, count);
    // 日志降频：5 秒窗口内只打印一次汇总，避免敌方频繁调用刷屏
    static volatile LONG64 g_lastLogTime = 0;
    static volatile LONG g_logSuppressed = 0;
    LONG64 now = (LONG64)GetTickCount64();
    LONG64 last = g_lastLogTime;
    LONG suppressed = g_logSuppressed;
    if (now - last >= 5000) {
        // 尝试更新时间窗口
        if (InterlockedCompareExchange64(&g_lastLogTime, now, last) == last) {
            InterlockedExchange(&g_logSuppressed, 0);
            fprintf(stderr, "[LOS] JVMTI attack: blocked RedefineClasses (suppressed %d in last 5s)\n",
                    (int)suppressed);
        }
    } else {
        InterlockedIncrement(&g_logSuppressed);
    }
    return JVMTI_ERROR_INTERNAL;
}

// ==================== jvm.dll 底层 RedefineClasses MinHook ====================
// vtable hook 只对通过标准 GetEnv 获取的 jvmtiEnv 生效。敌方若在 LOS hook 就位前
// 缓存自己的 env，或直接调用 jvm.dll 内部函数，会绕过 vtable hook。
// 因此直接对 jvm.dll 里 JVMTI RedefineClasses 的实现函数做 MinHook inline hook：
//   无论敌方通过哪个 env / 何种方式调用，只要执行到该实现函数即被拦截。
// LOS 自身调用（return address 在 LOS DLL 内）通过 trampoline 放行。
static volatile bool g_mhRedefineHooked = false;
static volatile bool g_mhRetransformHooked = false;

static jvmtiError JNICALL hook_jvmti_RedefineClasses_impl(jvmtiEnv* env, jint count, const jvmtiClassDefinition* defs) {
    {
        static volatile LONG diag = 0;
        if (InterlockedCompareExchange(&diag, 0, 0) < 5) {
            InterlockedIncrement(&diag);
            fprintf(stderr, "[LOS][DIAG] minhook-RedefineClasses count=%d ret=%p\n", (int)count, _ReturnAddress());
        }
    }
    // 手动热替换：显式放行（进程共享标志）
    if (hotreload_on()) {
        return g_trampoline_jvmti_RedefineClasses(env, count, defs);
    }
    // LOS 自身调用放行（通过 trampoline 执行真正的 redefine）
    if (is_return_address_self(_ReturnAddress())) {
        return g_trampoline_jvmti_RedefineClasses(env, count, defs);
    }
    if (count <= 0) return g_trampoline_jvmti_RedefineClasses(env, count, defs);
    // 敌方调用：拦截所有外部 RedefineClasses。
    // 注意：绝不能访问敌方传入的 env（其 vtable 可能被敌方伪造，访问即空指针崩溃），
    // 因此不做 is_los_class 检查，一律优雅拒绝。LOS 自身通过 return address 判断放行。
    InterlockedAdd(&g_blockedRedefineCount, count);
    static volatile LONG64 g_lastLogTime = 0;
    static volatile LONG g_logSuppressed = 0;
    LONG64 now = (LONG64)GetTickCount64();
    LONG64 last = g_lastLogTime;
    LONG suppressed = g_logSuppressed;
    if (now - last >= 5000) {
        if (InterlockedCompareExchange64(&g_lastLogTime, now, last) == last) {
            InterlockedExchange(&g_logSuppressed, 0);
            fprintf(stderr, "[LOS] MinHook: blocked redefine of %d class(es) (suppressed %d in last 5s)\n",
                    count, (int)suppressed);
        }
    } else {
        InterlockedIncrement(&g_logSuppressed);
    }
    return JVMTI_ERROR_CLASS_NOT_PREPARED;
}

static void install_mh_redefine_hook() {
    if (g_mhRedefineHooked || !g_orig_jvmti_RedefineClasses) return;
    if (MH_Initialize() != MH_OK && MH_Initialize() != MH_ERROR_ALREADY_INITIALIZED) {
        return;
    }
    BYTE pristine[16];
    std::memcpy(pristine, (BYTE*)g_orig_jvmti_RedefineClasses, 16);
    if (MH_CreateHook((LPVOID)g_orig_jvmti_RedefineClasses,
                      (LPVOID)&hook_jvmti_RedefineClasses_impl,
                      (LPVOID*)&g_trampoline_jvmti_RedefineClasses) == MH_OK) {
        if (MH_EnableHook((LPVOID)g_orig_jvmti_RedefineClasses) == MH_OK) {
            g_mhRedefineHooked = true;
            guard_register_hook("jvmRedefineClasses", (void*)g_orig_jvmti_RedefineClasses, pristine, 16, true);
            // klassPtr-guard 当前是 polling-only：保留 MinHook 拦截本身，
            // 不再额外启用 DR2/VEH/线程硬件断点，避免与 GuardCore 互相判定为篡改。
            g_hookWatchEnabled = false;
            fprintf(stderr, "[LOS] MinHook: hooked jvm.dll RedefineClasses (DR2 hook-watch disabled)\n");
        } else {
            fprintf(stderr, "[LOS] MinHook: MH_EnableHook RedefineClasses failed\n");
        }
    } else {
        fprintf(stderr, "[LOS] MinHook: MH_CreateHook RedefineClasses failed\n");
    }
}

// ==================== jvm.dll 底层 RetransformClasses MinHook ====================
// EOP 更新后走 retransformClasses（触发 ClassFileTransformer 改 LOS 字节码），
// 之前只 MinHook 了 RedefineClasses，RetransformClasses 完全无 inline hook 保护
// （vtable hook 被 instrument.dll 缓存指针绕过）。这里补齐。
static jvmtiError JNICALL hook_jvmti_RetransformClasses_impl(jvmtiEnv* env, jint count, const jclass* classes) {
    if (hotreload_on()) return g_trampoline_jvmti_RetransformClasses(env, count, classes);
    if (is_return_address_self(_ReturnAddress())) return g_trampoline_jvmti_RetransformClasses(env, count, classes);
    if (count <= 0) return g_trampoline_jvmti_RetransformClasses(env, count, classes);
    // 敌方调用：拦截所有外部 RetransformClasses（不能访问敌方 env，一律优雅拒绝）
    InterlockedAdd(&g_blockedRetransformCount, count);
    for (jint i = 0; i < count; i++) {
        if (classes[i] && is_death_player_class(g_jvmti, classes[i])) {
            block_death_player_redefine_log("retransform", true);
            break;
        }
    }
    static volatile LONG64 g_lastLogTime = 0;
    static volatile LONG g_logSuppressed = 0;
    LONG64 now = (LONG64)GetTickCount64();
    LONG64 last = g_lastLogTime;
    LONG suppressed = g_logSuppressed;
    if (now - last >= 5000) {
        if (InterlockedCompareExchange64(&g_lastLogTime, now, last) == last) {
            InterlockedExchange(&g_logSuppressed, 0);
            fprintf(stderr, "[LOS] MinHook: blocked retransform of %d class(es) (suppressed %d in last 5s)\n",
                    count, (int)suppressed);
        }
    } else {
        InterlockedIncrement(&g_logSuppressed);
    }
    return JVMTI_ERROR_CLASS_NOT_PREPARED;
}

static void install_mh_retransform_hook() {
    if (g_mhRetransformHooked || !g_orig_jvmti_RetransformClasses) return;
    if (MH_Initialize() != MH_OK && MH_Initialize() != MH_ERROR_ALREADY_INITIALIZED) {
        return;
    }
    BYTE pristine[16];
    std::memcpy(pristine, (BYTE*)g_orig_jvmti_RetransformClasses, 16);
    if (MH_CreateHook((LPVOID)g_orig_jvmti_RetransformClasses,
                      (LPVOID)&hook_jvmti_RetransformClasses_impl,
                      (LPVOID*)&g_trampoline_jvmti_RetransformClasses) == MH_OK) {
        if (MH_EnableHook((LPVOID)g_orig_jvmti_RetransformClasses) == MH_OK) {
            g_mhRetransformHooked = true;
            guard_register_hook("jvmRetransformClasses", (void*)g_orig_jvmti_RetransformClasses, pristine, 16, true);
            fprintf(stderr, "[LOS] MinHook: hooked jvm.dll RetransformClasses\n");
        } else {
            fprintf(stderr, "[LOS] MinHook: MH_EnableHook RetransformClasses failed\n");
        }
    } else {
        fprintf(stderr, "[LOS] MinHook: MH_CreateHook RetransformClasses failed\n");
    }
}

// ==================== Java Instrumentation 路径锁死（instrument.dll）====================
// EOP 更新后不再走 JVMTI vtable 的 Redefine/RetransformClasses，改走 sun.instrument
// InstrumentationImpl 的 native 入口（instrument.dll 导出的 redefineClasses0 /
// retransformClasses0）。这两个 JNI 入口绕过上面的 JVMTI vtable hook 和 jvm.dll MinHook。
// 这里直接 hook instrument.dll，对 com/lx 类拦截（叠加防御）。

static void JNICALL hooked_InstrumentRetransformClasses0(JNIEnv* env, jobject self, jlong impl, jobjectArray classes) {
    jvmtiEnv* jvmti = g_jvmti;
    if (!g_orig_InstrumentRetransformClasses0) return;
    if (!classes || !jvmti) { g_orig_InstrumentRetransformClasses0(env, self, impl, classes); return; }
    jsize n = env->GetArrayLength(classes);
    std::vector<jclass> nonLos;
    nonLos.reserve((size_t)n);
    bool hasLos = false;
    for (jsize i = 0; i < n; i++) {
        jclass c = (jclass)env->GetObjectArrayElement(classes, i);
        if (!c) continue;
        if (is_los_class(jvmti, c)) { hasLos = true; env->DeleteLocalRef(c); }
        else nonLos.push_back(c);
    }
    if (!hasLos) {
        for (jclass c : nonLos) env->DeleteLocalRef(c);
        g_orig_InstrumentRetransformClasses0(env, self, impl, classes);
        return;
    }
    InterlockedAdd(&g_blockedRetransformCount, 1);
    if (!nonLos.empty()) {
        jclass clsClass = env->FindClass("java/lang/Class");
        if (clsClass && !env->ExceptionCheck()) {
            jobjectArray filtered = env->NewObjectArray((jsize)nonLos.size(), clsClass, nullptr);
            for (jsize i = 0; i < (jsize)nonLos.size(); i++) env->SetObjectArrayElement(filtered, i, nonLos[i]);
            env->DeleteLocalRef(clsClass);
            g_orig_InstrumentRetransformClasses0(env, self, impl, filtered);
            env->DeleteLocalRef(filtered);
        } else {
            env->ExceptionClear();
        }
    }
    for (jclass c : nonLos) env->DeleteLocalRef(c);
    if (env->ExceptionCheck()) env->ExceptionClear();
    static volatile LONG g_rtLogged = 0;
    if (!g_rtLogged) {
        InterlockedExchange(&g_rtLogged, 1);
        fprintf(stderr, "[LOS] instrument retransformClasses0: blocked LOS retransform (Java Instrumentation path)\n");
    }
}

static void JNICALL hooked_InstrumentRedefineClasses0(JNIEnv* env, jobject self, jlong impl, jobjectArray definitions) {
    jvmtiEnv* jvmti = g_jvmti;
    if (!g_orig_InstrumentRedefineClasses0) return;
    if (!definitions || !jvmti) { g_orig_InstrumentRedefineClasses0(env, self, impl, definitions); return; }
    jclass defClass = env->FindClass("sun/instrument/InstrumentationImpl$ClassDefinition");
    jfieldID defClassField = nullptr;
    if (defClass && !env->ExceptionCheck()) defClassField = env->GetFieldID(defClass, "mClass", "Ljava/lang/Class;");
    if (!defClassField || env->ExceptionCheck()) {
        env->ExceptionClear();
        if (defClass) env->DeleteLocalRef(defClass);
        g_orig_InstrumentRedefineClasses0(env, self, impl, definitions);
        return;
    }
    jsize n = env->GetArrayLength(definitions);
    std::vector<jobject> nonLos;
    nonLos.reserve((size_t)n);
    bool hasLos = false;
    for (jsize i = 0; i < n; i++) {
        jobject def = env->GetObjectArrayElement(definitions, i);
        if (!def) continue;
        jclass c = (jclass)env->GetObjectField(def, defClassField);
        if (c && is_los_class(jvmti, c)) {
            hasLos = true;
            env->DeleteLocalRef(c);
            env->DeleteLocalRef(def);
        } else {
            nonLos.push_back(def);
            if (c) env->DeleteLocalRef(c);
        }
    }
    if (!hasLos) {
        for (jobject d : nonLos) env->DeleteLocalRef(d);
        env->DeleteLocalRef(defClass);
        g_orig_InstrumentRedefineClasses0(env, self, impl, definitions);
        return;
    }
    InterlockedAdd(&g_blockedRedefineCount, 1);
    // 日志降频：5 秒窗口内只打印一次汇总，避免敌方频繁调用刷屏
    static volatile LONG64 g_lastRedefLogTime = 0;
    static volatile LONG g_redefLogSuppressed = 0;
    LONG64 now = (LONG64)GetTickCount64();
    LONG64 last = g_lastRedefLogTime;
    LONG suppressed = g_redefLogSuppressed;
    if (now - last >= 5000) {
        if (InterlockedCompareExchange64(&g_lastRedefLogTime, now, last) == last) {
            InterlockedExchange(&g_redefLogSuppressed, 0);
            fprintf(stderr, "[LOS] instrument redefineClasses0: blocked LOS redefine (suppressed %d in last 5s)\n", (int)suppressed);
        }
    } else {
        InterlockedIncrement(&g_redefLogSuppressed);
    }
    if (!nonLos.empty()) {
        jobjectArray filtered = env->NewObjectArray((jsize)nonLos.size(), defClass, nullptr);
        for (jsize i = 0; i < (jsize)nonLos.size(); i++) env->SetObjectArrayElement(filtered, i, nonLos[i]);
        g_orig_InstrumentRedefineClasses0(env, self, impl, filtered);
        env->DeleteLocalRef(filtered);
    }
    for (jobject d : nonLos) env->DeleteLocalRef(d);
    env->DeleteLocalRef(defClass);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// 禁用 ClassFileTransformer 链：setHasTransformers / setHasRetransformableTransformers
// 是 JDK 内部用来标记"存在 transformer"的 native 方法。EOP 更新后改走
// addTransformer + ClassFileTransformer（在类加载时改 LOS 字节码），不经过
// retransform/redefine，因此上面两个 hook 拦不到。这里直接把标记锁成 false，
// 让 libinstrument 的 CFLH 不再调用任何 ClassFileTransformer（transformer 链整体失效）。
static SetHasTransformersFn g_orig_setHasTransformers = nullptr;
static SetHasTransformersFn g_orig_setHasRetransformableTransformers = nullptr;

static void JNICALL hooked_setHasTransformers(JNIEnv* env, jobject self, jlong impl, jboolean has) {
    if (has) {
        static volatile LONG g_stLogged = 0;
        if (!g_stLogged) {
            InterlockedExchange(&g_stLogged, 1);
            fprintf(stderr, "[LOS] instrument setHasTransformers(true) intercepted — transformer chain stays disabled\n");
        }
    }
    if (g_orig_setHasTransformers) g_orig_setHasTransformers(env, self, impl, JNI_FALSE);
}

static void JNICALL hooked_setHasRetransformableTransformers(JNIEnv* env, jobject self, jlong impl, jboolean has) {
    if (has) {
        static volatile LONG g_srtLogged = 0;
        if (!g_srtLogged) {
            InterlockedExchange(&g_srtLogged, 1);
            fprintf(stderr, "[LOS] instrument setHasRetransformableTransformers(true) intercepted — transformer chain stays disabled\n");
        }
    }
    if (g_orig_setHasRetransformableTransformers) g_orig_setHasRetransformableTransformers(env, self, impl, JNI_FALSE);
}

static void log_instrument_hook_status(const char* name, const char* operation, MH_STATUS status) {
    if (status == MH_OK) return;
    static volatile LONG64 lastLogTick = 0;
    ULONGLONG now = GetTickCount64();
    LONG64 last = InterlockedCompareExchange64(&lastLogTick, 0, 0);
    if (last == 0 || now - (ULONGLONG)last >= 5000) {
        if (InterlockedCompareExchange64(&lastLogTick, (LONG64)now, last) == last) {
            fprintf(stderr, "[LOS] instrument.dll: %s %s failed: %s\n",
                    operation ? operation : "hook", name ? name : "?", MH_StatusToString(status));
        }
    }
}

static void install_instrument_hook() {
    if (g_instrumentHookInstalled) return;
    // instrument.dll 的入口是进程级目标；被动 LOS 实例不得重复调用 MinHook，
    // 否则不同实例的 relay 会互相覆盖，Owner watchdog 会把对方误判为篡改。
    if (!guard_core_try_become_owner()) return;
    HMODULE inst = GetModuleHandleA("instrument.dll");
    if (!inst) return;
    MH_STATUS initStatus = MH_Initialize();
    if (initStatus != MH_OK && initStatus != MH_ERROR_ALREADY_INITIALIZED) {
        log_instrument_hook_status("MinHook", "initialize", initStatus);
        return;
    }
    bool any = false;
    FARPROC rt = GetProcAddress(inst, "Java_sun_instrument_InstrumentationImpl_retransformClasses0");
    if (rt) {
        BYTE pristine[16];
        std::memcpy(pristine, (BYTE*)rt, 16);
        MH_STATUS createStatus = MH_CreateHook((LPVOID)rt, (LPVOID)&hooked_InstrumentRetransformClasses0,
                                                (LPVOID*)&g_orig_InstrumentRetransformClasses0);
        log_instrument_hook_status("instrumentRetransformClasses0", "create", createStatus);
        if (createStatus == MH_OK) {
            MH_STATUS enableStatus = MH_EnableHook((LPVOID)rt);
            log_instrument_hook_status("instrumentRetransformClasses0", "enable", enableStatus);
            if (enableStatus == MH_OK) {
                any = true;
                guard_register_hook("instrumentRetransformClasses0", (void*)rt, pristine, 16, true);
            }
        }
    }
    FARPROC rd = GetProcAddress(inst, "Java_sun_instrument_InstrumentationImpl_redefineClasses0");
    if (rd) {
        BYTE pristine[16];
        std::memcpy(pristine, (BYTE*)rd, 16);
        MH_STATUS createStatus = MH_CreateHook((LPVOID)rd, (LPVOID)&hooked_InstrumentRedefineClasses0,
                                                (LPVOID*)&g_orig_InstrumentRedefineClasses0);
        log_instrument_hook_status("instrumentRedefineClasses0", "create", createStatus);
        if (createStatus == MH_OK) {
            MH_STATUS enableStatus = MH_EnableHook((LPVOID)rd);
            log_instrument_hook_status("instrumentRedefineClasses0", "enable", enableStatus);
            if (enableStatus == MH_OK) {
                any = true;
                guard_register_hook("instrumentRedefineClasses0", (void*)rd, pristine, 16, true);
            }
        }
    }
    FARPROC st = GetProcAddress(inst, "Java_sun_instrument_InstrumentationImpl_setHasTransformers");
    if (st) {
        BYTE pristine[16];
        std::memcpy(pristine, (BYTE*)st, 16);
        MH_STATUS createStatus = MH_CreateHook((LPVOID)st, (LPVOID)&hooked_setHasTransformers,
                                                (LPVOID*)&g_orig_setHasTransformers);
        log_instrument_hook_status("instrumentSetHasTransformers", "create", createStatus);
        if (createStatus == MH_OK) {
            MH_STATUS enableStatus = MH_EnableHook((LPVOID)st);
            log_instrument_hook_status("instrumentSetHasTransformers", "enable", enableStatus);
            if (enableStatus == MH_OK) {
                any = true;
                guard_register_hook("instrumentSetHasTransformers", (void*)st, pristine, 16, true);
            }
        }
    }
    FARPROC srt = GetProcAddress(inst, "Java_sun_instrument_InstrumentationImpl_setHasRetransformableTransformers");
    if (srt) {
        BYTE pristine[16];
        std::memcpy(pristine, (BYTE*)srt, 16);
        MH_STATUS createStatus = MH_CreateHook((LPVOID)srt, (LPVOID)&hooked_setHasRetransformableTransformers,
                                                (LPVOID*)&g_orig_setHasRetransformableTransformers);
        log_instrument_hook_status("instrumentSetHasRetransformableTransformers", "create", createStatus);
        if (createStatus == MH_OK) {
            MH_STATUS enableStatus = MH_EnableHook((LPVOID)srt);
            log_instrument_hook_status("instrumentSetHasRetransformableTransformers", "enable", enableStatus);
            if (enableStatus == MH_OK) {
                any = true;
                guard_register_hook("instrumentSetHasRetransformableTransformers", (void*)srt, pristine, 16, true);
            }
        }
    }
    if (any) {
        g_instrumentHookInstalled = true;
        fprintf(stderr, "[LOS] instrument.dll hooked: redefine/retransformClasses0 + transformer chain disabled (Java Instrumentation LOS guard)\n");
    }
}

static jvmtiError JNICALL hooked_jvmti_RetransformClasses(jvmtiEnv* env, jint count, const jclass* classes) {
    {
        static volatile LONG diag = 0;
        if (InterlockedCompareExchange(&diag, 0, 0) < 5) {
            InterlockedIncrement(&diag);
            char* sig = nullptr;
            if (env && count > 0 && classes && classes[0]
                && env->GetClassSignature(classes[0], &sig, nullptr) == JVMTI_ERROR_NONE && sig) {
                fprintf(stderr, "[LOS][DIAG] vtable-RetransformClasses count=%d cls0=%s ret=%p\n", (int)count, sig, _ReturnAddress());
                env->Deallocate((unsigned char*)sig);
            } else {
                fprintf(stderr, "[LOS][DIAG] vtable-RetransformClasses count=%d ret=%p\n", (int)count, _ReturnAddress());
            }
        }
    }
    if (count <= 0) return g_orig_jvmti_RetransformClasses(env, count, classes);
    // 手动热替换 / LOS 自身调用放行（与 hooked_jvmti_RedefineClasses 一致；
    // LOS 内部 retransform 走 g_orig_jvmti_RetransformClasses，此放行是防御性兜底）
    if (hotreload_on() || is_return_address_self(_ReturnAddress())) {
        return g_orig_jvmti_RetransformClasses(env, count, classes);
    }
    int nonLosCount = 0;
    for (int i = 0; i < count; i++) {
        if (classes[i] && !is_los_class(env, classes[i])) nonLosCount++;
    }
    // 全非 LOS：attack-jvmti 开启时拦截（补齐 RedefineClasses 已覆盖、Retransform 此前漏掉的路径）
    if (nonLosCount == count) {
        if (g_attackJvmtiEnabled) {
            InterlockedAdd(&g_blockedRetransformCount, count);
            return JVMTI_ERROR_INTERNAL;
        }
        return g_orig_jvmti_RetransformClasses(env, count, classes);
    }
    InterlockedAdd(&g_blockedRetransformCount, count - nonLosCount);
    // 全 LOS：静默假成功（保持原有语义，让敌方以为 retransform 生效、不重试）
    if (nonLosCount == 0) return JVMTI_ERROR_NONE;
    // 混合批次：attack 开启时整体拦截；否则过滤掉 LOS 类、放行非 LOS
    if (g_attackJvmtiEnabled) {
        return JVMTI_ERROR_INTERNAL;
    }
    jclass* filtered = (jclass*)malloc(nonLosCount * sizeof(jclass));
    if (!filtered) return JVMTI_ERROR_OUT_OF_MEMORY;
    int idx = 0;
    for (int i = 0; i < count; i++) {
        if (classes[i] && !is_los_class(env, classes[i])) filtered[idx++] = classes[i];
    }
    jvmtiError result = g_orig_jvmti_RetransformClasses(env, nonLosCount, filtered);
    free(filtered);
    return result;
}

// ==================== 增强 attack-jvmti：更多 JVMTI 函数 hook ====================

// GetLoadedClasses — 返回空列表，阻止敌方枚举所有已加载类
static jvmtiError JNICALL hooked_jvmti_GetLoadedClasses(jvmtiEnv* env, jint* classCount, jclass** classes) {
    void* caller = _ReturnAddress();
    if (!g_attackJvmtiEnabled || is_return_address_self(caller))
        return g_orig_jvmti_GetLoadedClasses(env, classCount, classes);
    if (is_return_address_eop(caller)) {
        jint rawCount = 0;
        jclass* rawClasses = nullptr;
        jvmtiError err = g_orig_jvmti_GetLoadedClasses(env, &rawCount, &rawClasses);
        if (err != JVMTI_ERROR_NONE) return err;
        jint initializedCount = 0;
        for (jint i = 0; i < rawCount; i++) {
            jint status = 0;
            if (env->GetClassStatus(rawClasses[i], &status) == JVMTI_ERROR_NONE &&
                (status & JVMTI_CLASS_STATUS_INITIALIZED) != 0) {
                initializedCount++;
            }
        }
        jclass* initializedClasses = nullptr;
        if (initializedCount > 0) {
            unsigned char* memory = nullptr;
            err = env->Allocate((jlong)initializedCount * sizeof(jclass), &memory);
            if (err != JVMTI_ERROR_NONE) {
                env->Deallocate((unsigned char*)rawClasses);
                return err;
            }
            initializedClasses = (jclass*)memory;
            jint index = 0;
            for (jint i = 0; i < rawCount; i++) {
                jint status = 0;
                if (env->GetClassStatus(rawClasses[i], &status) == JVMTI_ERROR_NONE &&
                    (status & JVMTI_CLASS_STATUS_INITIALIZED) != 0) {
                    initializedClasses[index++] = rawClasses[i];
                }
            }
        }
        env->Deallocate((unsigned char*)rawClasses);
        if (classCount) *classCount = initializedCount;
        if (classes) *classes = initializedClasses;
        return JVMTI_ERROR_NONE;
    }
    if (classCount) *classCount = 0;
    if (classes) *classes = nullptr;
    return JVMTI_ERROR_NONE;
}

// GetClassLoaderClasses — 返回空列表
static jvmtiError JNICALL hooked_jvmti_GetClassLoaderClasses(jvmtiEnv* env, jobject loader, jint* classCount, jclass** classes) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_GetClassLoaderClasses(env, loader, classCount, classes);
    if (classCount) *classCount = 0;
    if (classes) *classes = nullptr;
    return JVMTI_ERROR_NONE;
}

// IterateOverHeap — 拒绝堆扫描，阻止敌方查找 LOS 对象
static jvmtiError JNICALL hooked_jvmti_IterateOverHeap(jvmtiEnv* env, jvmtiHeapObjectFilter filter,
        jvmtiHeapObjectCallback callback, const void* user_data) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_IterateOverHeap(env, filter, callback, user_data);
    return JVMTI_ERROR_INTERNAL;
}

// IterateOverInstancesOfClass — 拒绝实例枚举
static jvmtiError JNICALL hooked_jvmti_IterateOverInstancesOfClass(jvmtiEnv* env, jclass klass,
        jvmtiHeapObjectFilter filter, jvmtiHeapObjectCallback callback, const void* user_data) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_IterateOverInstancesOfClass(env, klass, filter, callback, user_data);
    return JVMTI_ERROR_INTERNAL;
}

// GetBytecodes — 对 LOS 类拒绝读取方法字节码
static jvmtiError JNICALL hooked_jvmti_GetBytecodes(jvmtiEnv* env, jmethodID method,
        jint* bytecode_count, unsigned char** bytecodes) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_GetBytecodes(env, method, bytecode_count, bytecodes);
    jclass declClass = nullptr;
    if (env->GetMethodDeclaringClass(method, &declClass) == JVMTI_ERROR_NONE && declClass) {
        if (is_los_class(env, declClass)) {
            return JVMTI_ERROR_INTERNAL;
        }
    }
    return g_orig_jvmti_GetBytecodes(env, method, bytecode_count, bytecodes);
}

// GetClassMethods — 对 LOS 类返回空方法列表
static jvmtiError JNICALL hooked_jvmti_GetClassMethods(jvmtiEnv* env, jclass klass,
        jint* method_count, jmethodID** methods) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_GetClassMethods(env, klass, method_count, methods);
    if (is_los_class(env, klass)) {
        if (method_count) *method_count = 0;
        if (methods) *methods = nullptr;
        return JVMTI_ERROR_NONE;
    }
    return g_orig_jvmti_GetClassMethods(env, klass, method_count, methods);
}

// GetClassFields — 对 LOS 类返回空字段列表
static jvmtiError JNICALL hooked_jvmti_GetClassFields(jvmtiEnv* env, jclass klass,
        jint* field_count, jfieldID** fields) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_GetClassFields(env, klass, field_count, fields);
    if (is_los_class(env, klass)) {
        if (field_count) *field_count = 0;
        if (fields) *fields = nullptr;
        return JVMTI_ERROR_NONE;
    }
    return g_orig_jvmti_GetClassFields(env, klass, field_count, fields);
}

// IsModifiableClass — 让敌方认为 LOS 类不可修改
static jvmtiError JNICALL hooked_jvmti_IsModifiableClass(jvmtiEnv* env, jclass klass, jboolean* is_modifiable) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_IsModifiableClass(env, klass, is_modifiable);
    if (is_los_class(env, klass)) {
        if (is_modifiable) *is_modifiable = JNI_FALSE;
        return JVMTI_ERROR_NONE;
    }
    return g_orig_jvmti_IsModifiableClass(env, klass, is_modifiable);
}

// SetEventNotificationMode — 阻止敌方启用 ClassFileLoadHook/ClassLoad/ClassPrepare 事件
static jvmtiError JNICALL hooked_jvmti_SetEventNotificationMode(jvmtiEnv* env, jvmtiEventMode mode,
        jvmtiEvent event_type, jthread event_thread) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_SetEventNotificationMode(env, mode, event_type, event_thread);
    // 敌方启用关键事件时拒绝
    if (mode == JVMTI_ENABLE) {
        switch (event_type) {
            case JVMTI_EVENT_CLASS_FILE_LOAD_HOOK:
            case JVMTI_EVENT_CLASS_LOAD:
            case JVMTI_EVENT_CLASS_PREPARE:
                return JVMTI_ERROR_INTERNAL;
            default:
                break;
        }
    }
    return g_orig_jvmti_SetEventNotificationMode(env, mode, event_type, event_thread);
}

static bool install_jvmti_vtable_hooks(jvmtiEnv* jvmti) {
    if (g_jvmtiVtableHooked || !jvmti) return false;
    jvmtiInterface_1_* iface = *(jvmtiInterface_1_**)jvmti;
    if (!iface) return false;
    void** vtable = (void**)iface;

    // FuncFix 对抗：捕获真实全局 vtable（敌方 PeerJVMTI 会把 env 的 iface 指针
    // 换成影子表——watchdog 靠这份快照写回）
    if (!g_jvmtiIfaceSaved) g_jvmtiIfaceSaved = iface;

    // 用 offsetof 计算的索引直接读取原始函数指针（兼容所有 JDK 版本）
    g_orig_jvmti_SetEventCallbacks  = (JvmtiSetEventCallbacksFn) iface->SetEventCallbacks;
    g_orig_jvmti_RedefineClasses    = (JvmtiRedefineClassesFn)   iface->RedefineClasses;
    g_orig_jvmti_RetransformClasses = (JvmtiRetransformClassesFn)iface->RetransformClasses;

    // 验证：RedefineClasses 和 RetransformClasses 的索引差必须为 65
    int idxRedefine = JVMTI_VT_IDX_RedefineClasses;
    int idxRetransform = JVMTI_VT_IDX_RetransformClasses;
    bool indexValid = (idxRetransform - idxRedefine) == 65;

    DWORD oldProtect;
    if (!VirtualProtect(vtable, 256 * sizeof(void*), PAGE_READWRITE, &oldProtect)) {
        return false;
    }

    // 不再 hook SetEventCallbacks — 新策略（SOURCE 修改法）需要 EOP 的 ClassFileLoadHook
    // 正常注册，否则 EOP 内部状态崩溃（jvm.dll+0x6e6d39 getDeclaredMethods0）。
    iface->RedefineClasses    = (JvmtiRedefineClassesFn)hooked_jvmti_RedefineClasses;
    iface->RetransformClasses = (JvmtiRetransformClassesFn)hooked_jvmti_RetransformClasses;

    // 增强 attack-jvmti：用 offsetof 计算的索引安装更多 hook
    if (indexValid) {
        // 保存原始函数指针（通过 vtable 数组 + offsetof 索引，避免可变参数函数指针类型问题）
        g_orig_jvmti_SetEventNotificationMode    = (JvmtiSetEventNotificationModeFn)     vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)];
        g_orig_jvmti_IsModifiableClass           = (JvmtiIsModifiableClassFn)            vtable[JVMTI_VT_IDX_OF(IsModifiableClass)];
        g_orig_jvmti_GetClassMethods             = (JvmtiGetClassMethodsFn)              vtable[JVMTI_VT_IDX_OF(GetClassMethods)];
        g_orig_jvmti_GetClassFields              = (JvmtiGetClassFieldsFn)               vtable[JVMTI_VT_IDX_OF(GetClassFields)];
        g_orig_jvmti_GetBytecodes                = (JvmtiGetBytecodesFn)                 vtable[JVMTI_VT_IDX_OF(GetBytecodes)];
        g_orig_jvmti_GetLoadedClasses            = (JvmtiGetLoadedClassesFn)             vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)];
        g_orig_jvmti_GetClassLoaderClasses       = (JvmtiGetClassLoaderClassesFn)        vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)];
        g_orig_jvmti_IterateOverHeap             = (JvmtiIterateOverHeapFn)              vtable[JVMTI_VT_IDX_OF(IterateOverHeap)];
        g_orig_jvmti_IterateOverInstancesOfClass = (JvmtiIterateOverInstancesOfClassFn)  vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)];

        // 安装 hook
        vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)]    = (void*)hooked_jvmti_SetEventNotificationMode;
        vtable[JVMTI_VT_IDX_OF(IsModifiableClass)]           = (void*)hooked_jvmti_IsModifiableClass;
        vtable[JVMTI_VT_IDX_OF(GetClassMethods)]             = (void*)hooked_jvmti_GetClassMethods;
        vtable[JVMTI_VT_IDX_OF(GetClassFields)]              = (void*)hooked_jvmti_GetClassFields;
        vtable[JVMTI_VT_IDX_OF(GetBytecodes)]                = (void*)hooked_jvmti_GetBytecodes;
        vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)]            = (void*)hooked_jvmti_GetLoadedClasses;
        vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)]       = (void*)hooked_jvmti_GetClassLoaderClasses;
        vtable[JVMTI_VT_IDX_OF(IterateOverHeap)]             = (void*)hooked_jvmti_IterateOverHeap;
        vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)] = (void*)hooked_jvmti_IterateOverInstancesOfClass;

        g_enhancedHooksInstalled = 9;
        fprintf(stderr, "[LOS] JVMTI enhanced hooks installed (idxRedefine=%d, idxRetransform=%d)\n", idxRedefine, idxRetransform);
    } else {
        fprintf(stderr, "[LOS] JVMTI vtable index validation failed (idxRedefine=%d idxRetransform=%d diff=%d), skipping enhanced hooks\n",
                idxRedefine, idxRetransform, idxRetransform - idxRedefine);
    }

    VirtualProtect(vtable, 256 * sizeof(void*), oldProtect, &oldProtect);
    g_jvmtiVtableHooked = true;

    // 额外：对 jvm.dll 底层 RedefineClasses/RetransformClasses 实现做 MinHook inline hook，
    // 拦截敌方绕过 vtable 的直接调用（缓存 env / 直调 jvm.dll 内部）。
    install_mh_redefine_hook();
    install_mh_retransform_hook();

    return true;
}

static void patch_eop_env_vtable(jvmtiEnv* env) {
    if (!env || !g_orig_jvmti_GetLoadedClasses) return;
    jvmtiInterface_1_* iface = *(jvmtiInterface_1_**)env;
    if (!iface) return;
    void** vtable = (void**)iface;
    DWORD oldProtect = 0;
    if (!VirtualProtect(vtable, 256 * sizeof(void*), PAGE_READWRITE, &oldProtect)) return;
    vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)] = (void*)hooked_jvmti_GetLoadedClasses;
    VirtualProtect(vtable, 256 * sizeof(void*), oldProtect, &oldProtect);
}

static void patch_foreign_env_vtable(jvmtiEnv* env) {
    if (!env || !g_orig_jvmti_SetEventCallbacks) return;
    jvmtiInterface_1_* iface = *(jvmtiInterface_1_**)env;
    if (!iface) return;
    void** vtable = (void**)iface;

    if (iface->RedefineClasses == (JvmtiRedefineClassesFn)hooked_jvmti_RedefineClasses) return;

    DWORD oldProtect;
    if (!VirtualProtect(vtable, 256 * sizeof(void*), PAGE_READWRITE, &oldProtect)) {
        return;
    }
    // 不再 hook SetEventCallbacks — 新策略（SOURCE 修改法）需要 EOP 的 ClassFileLoadHook
    // 正常注册，否则 EOP 内部状态崩溃（jvm.dll+0x6e6d39 getDeclaredMethods0）。
    iface->RedefineClasses    = (JvmtiRedefineClassesFn)hooked_jvmti_RedefineClasses;
    iface->RetransformClasses = (JvmtiRetransformClassesFn)hooked_jvmti_RetransformClasses;

    // 增强 attack-jvmti：对敌方 jvmtiEnv 也安装增强 hook（用 offsetof 索引，与主 jvmtiEnv 一致）
    if (g_enhancedHooksInstalled > 0 && g_orig_jvmti_RedefineClasses) {
        vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)]    = (void*)hooked_jvmti_SetEventNotificationMode;
        vtable[JVMTI_VT_IDX_OF(IsModifiableClass)]           = (void*)hooked_jvmti_IsModifiableClass;
        vtable[JVMTI_VT_IDX_OF(GetClassMethods)]             = (void*)hooked_jvmti_GetClassMethods;
        vtable[JVMTI_VT_IDX_OF(GetClassFields)]              = (void*)hooked_jvmti_GetClassFields;
        vtable[JVMTI_VT_IDX_OF(GetBytecodes)]                = (void*)hooked_jvmti_GetBytecodes;
        vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)]            = (void*)hooked_jvmti_GetLoadedClasses;
        vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)]       = (void*)hooked_jvmti_GetClassLoaderClasses;
        vtable[JVMTI_VT_IDX_OF(IterateOverHeap)]             = (void*)hooked_jvmti_IterateOverHeap;
        vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)] = (void*)hooked_jvmti_IterateOverInstancesOfClass;
    }

    VirtualProtect(vtable, 256 * sizeof(void*), oldProtect, &oldProtect);
}

// ==================== FuncFix 对抗（敌方 FuncFix/PeerJVMTI 还原手术的对策） ====================
// 敌方一次性手术流程（2026-09-06 实录）：PreClean 冻结并杀线程 → LoadCleanJvmDll 映射
// 干净 jvm.dll → ScanJvmtiSlots 把我方 vtable hook 槽位写回干净实现 + 覆盖函数体字节 →
// PeerJVMTI 把我方 env 的 iface 指针换到影子表（此后我方全部 JVMTI 调用走他们的表，
// 返回自定义拒绝码 999）。对策：
//   ① 周期写回 env iface 指针（999 的根源，写回瞬间消失）；
//   ② 周期重换全局 vtable 的 hook 槽位（FuncFix "VTABLE SLOT RESTORED" 的逆操作）；
//   ③ MinHook inline hook 字节重装由 GuardCore watchdog 已有的 guard_check_inline_hooks 覆盖；
//   ④ DR2 写监视点：敌方线程写 env iface 指针的瞬间，VEH 在【敌方线程上下文】里立即
//      写回——免疫他们的线程冻结/击杀（VEH 跑在触发异常的线程上）。
// 他们是一次性 init（initialize ready 后不再扫描），先手 persistent re-assert 直接赢下
// 单回合对抗；若敌方后续加循环校验，④ 的写点级对抗仍然占优（VEH 先于他们的下一次校验）。
static volatile LONG g_ffEnvRestoreCount = 0;             // env iface 指针写回次数
static volatile LONG g_ffSlotRestoreCount = 0;            // vtable hook 槽位重换次数
static volatile LONG g_ffDrHitCount = 0;                  // DR2 写点命中（敌方写被当场写回）次数
static void* g_funcfixVehHandle = nullptr;
static void funcfix_reapply_slots();

static void guard_target_module_name(uintptr_t addr, char* out, size_t outSize);

static void funcfix_save_iface() {
    if (!g_jvmti || g_jvmtiIfaceSaved) return;
    jvmtiInterface_1_* iface = *(jvmtiInterface_1_**)g_jvmti;
    if (iface) {
        g_jvmtiIfaceSaved = iface;
        g_ffDr3Target = (uintptr_t)((void**)iface + JVMTI_VT_IDX_OF(GetClassLoaderClasses));
        fprintf(stderr, "[LOS] FuncFixWatch: real jvmti vtable saved (%p)\n", (void*)iface);
    }
}

// DR2 写监视点命中：敌方线程刚写完 env iface 指针 → 本 VEH 在其线程上下文里执行，
// 立即把指针写回（异常返回后 enemy 线程继续跑，但它的写入已被撤销）。
// 全量重换全局 vtable 的我方 hook 槽位（DR3 命中路径与 watchdog 周期路径共用）
static void funcfix_reapply_slots() {
    if (!g_jvmtiVtableHooked || !g_jvmtiIfaceSaved) return;
    void** vtable = (void**)g_jvmtiIfaceSaved;
    bool changed =
        vtable[JVMTI_VT_IDX_RedefineClasses]    != (void*)hooked_jvmti_RedefineClasses ||
        vtable[JVMTI_VT_IDX_RetransformClasses] != (void*)hooked_jvmti_RetransformClasses;
    if (!changed && g_enhancedHooksInstalled > 0) {
        changed = vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)]    != (void*)hooked_jvmti_SetEventNotificationMode
               || vtable[JVMTI_VT_IDX_OF(IsModifiableClass)]           != (void*)hooked_jvmti_IsModifiableClass
               || vtable[JVMTI_VT_IDX_OF(GetClassMethods)]             != (void*)hooked_jvmti_GetClassMethods
               || vtable[JVMTI_VT_IDX_OF(GetClassFields)]              != (void*)hooked_jvmti_GetClassFields
               || vtable[JVMTI_VT_IDX_OF(GetBytecodes)]                != (void*)hooked_jvmti_GetBytecodes
               || vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)]            != (void*)hooked_jvmti_GetLoadedClasses
               || vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)]       != (void*)hooked_jvmti_GetClassLoaderClasses
               || vtable[JVMTI_VT_IDX_OF(IterateOverHeap)]             != (void*)hooked_jvmti_IterateOverHeap
               || vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)] != (void*)hooked_jvmti_IterateOverInstancesOfClass;
    }
    if (!changed) return;
    DWORD oldP = 0;
    if (!VirtualProtect(vtable, 256 * sizeof(void*), PAGE_READWRITE, &oldP)) return;
    vtable[JVMTI_VT_IDX_RedefineClasses]    = (void*)hooked_jvmti_RedefineClasses;
    vtable[JVMTI_VT_IDX_RetransformClasses] = (void*)hooked_jvmti_RetransformClasses;
    if (g_enhancedHooksInstalled > 0) {
        vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)]    = (void*)hooked_jvmti_SetEventNotificationMode;
        vtable[JVMTI_VT_IDX_OF(IsModifiableClass)]           = (void*)hooked_jvmti_IsModifiableClass;
        vtable[JVMTI_VT_IDX_OF(GetClassMethods)]             = (void*)hooked_jvmti_GetClassMethods;
        vtable[JVMTI_VT_IDX_OF(GetClassFields)]              = (void*)hooked_jvmti_GetClassFields;
        vtable[JVMTI_VT_IDX_OF(GetBytecodes)]                = (void*)hooked_jvmti_GetBytecodes;
        vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)]            = (void*)hooked_jvmti_GetLoadedClasses;
        vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)]       = (void*)hooked_jvmti_GetClassLoaderClasses;
        vtable[JVMTI_VT_IDX_OF(IterateOverHeap)]             = (void*)hooked_jvmti_IterateOverHeap;
        vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)] = (void*)hooked_jvmti_IterateOverInstancesOfClass;
    }
    VirtualProtect(vtable, 256 * sizeof(void*), oldP, &oldP);
    InterlockedIncrement(&g_ffSlotRestoreCount);
    fprintf(stderr, "[LOS] FuncFixWatch: jvmti vtable hook slots re-swapped (count=%ld)\n", g_ffSlotRestoreCount);
}

static LONG CALLBACK funcfix_dr_veh(PEXCEPTION_POINTERS ep) {
    if (!g_funcfixDrActive) return EXCEPTION_CONTINUE_SEARCH;
    if (ep->ExceptionRecord->ExceptionCode != STATUS_SINGLE_STEP) return EXCEPTION_CONTINUE_SEARCH;
    CONTEXT* ctx = ep->ContextRecord;
    if (!(ctx->Dr6 & 0xC)) return EXCEPTION_CONTINUE_SEARCH;   // B2/B3：DR2/DR3 命中
    ctx->Dr6 &= ~(DWORD64)0xC;                                 // 清 sticky 位
    ctx->EFlags |= 0x10000;                                    // RF：同指令不重复触发
    if (!g_jvmti || !g_jvmtiIfaceSaved) return EXCEPTION_CONTINUE_EXECUTION;
    uintptr_t rip = (uintptr_t)ctx->Rip;
    bool foreign = !guard_addr_in_self_module(rip);
    if (ctx->Dr6 & 0x8) {
        // DR3：敌方 FuncFix 写我方 vtable 槽位（盯 GetClassLoaderClasses——他们
        // 写入序列中我方槽位的最后一个），此时其余槽位已被覆盖，一次全量重换即还原
        funcfix_reapply_slots();
        if (foreign) {
            InterlockedIncrement(&g_ffDrHitCount);
            static volatile LONG64 lastSlotLog = 0;
            LONG64 nowSl = (LONG64)GetTickCount64();
            if (nowSl - lastSlotLog > 2000) {
                lastSlotLog = nowSl;
                char mod3[MAX_PATH] = {0};
                guard_target_module_name(rip, mod3, sizeof(mod3));
                fprintf(stderr, "[LOS] FuncFixWatch: DR3 vtable-slot restore by %s (%p) countered (hits=%ld)\n",
                        mod3, (void*)rip, g_ffDrHitCount);
            }
        }
    }
    if (*(jvmtiInterface_1_**)g_jvmti != g_jvmtiIfaceSaved) {
        *(jvmtiInterface_1_**)g_jvmti = g_jvmtiIfaceSaved;     // 当场写回
        if (foreign) {
            InterlockedIncrement(&g_ffDrHitCount);
            static volatile LONG64 lastLog = 0;
            LONG64 now = (LONG64)GetTickCount64();
            if (now - lastLog > 2000) {
                lastLog = now;
                char mod[MAX_PATH] = {0};
                guard_target_module_name(rip, mod, sizeof(mod));
                fprintf(stderr, "[LOS] FuncFixWatch: DR2 enemy shadow-write from %s (%p) reverted (hits=%ld)\n",
                        mod, (void*)rip, g_ffDrHitCount);
            }
        }
    }
    return EXCEPTION_CONTINUE_EXECUTION;
}

// 给全部线程挂 DR2（写监视 env iface 指针，8 字节宽度）。跳过当前线程（我方自己的
// 写入无需监视）；敌方常驻线程在下一轮 2s 周期补上。
static void funcfix_apply_dr_all_threads() {
    if (!g_funcfixDrActive || !g_jvmti) return;
    uintptr_t target = (uintptr_t)g_jvmti;
    DWORD pid = GetCurrentProcessId();
    DWORD selfTid = GetCurrentThreadId();
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    if (snap == INVALID_HANDLE_VALUE) return;
    THREADENTRY32 te;
    te.dwSize = sizeof(te);
    if (Thread32First(snap, &te)) {
        do {
            if (te.th32OwnerProcessID != pid || te.th32ThreadID == selfTid) continue;
            HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_SET_CONTEXT, FALSE, te.th32ThreadID);
            if (!h) continue;
            if (SuspendThread(h) != (DWORD)-1) {
                CONTEXT ctx;
                ctx.ContextFlags = CONTEXT_DEBUG_REGISTERS;
                if (GetThreadContext(h, &ctx) && (ctx.Dr2 != target || ctx.Dr3 != g_ffDr3Target)) {
                    ctx.Dr2 = target;                        // env iface 指针（8字节写监视）
                    ctx.Dr3 = g_ffDr3Target;                 // vtable GetClassLoaderClasses 槽位
                    ctx.Dr7 |= 0x10 | 0x100000 | 0xC00000    // L2 | R/W2=01(写) | LEN2=11(8字节)
                             | 0x40 | 0x400000 | 0xC000000;  // L3 | R/W3=01(写) | LEN3=11(8字节)
                    SetThreadContext(h, &ctx);
                }
                ResumeThread(h);
            }
            CloseHandle(h);
        } while (Thread32Next(snap, &te));
    }
    CloseHandle(snap);
}

// 单线程布防 funcfix DR2/DR3（CreateThread 钩子在敌方手术线程出生时即时挂上——
// 即使我方 poller/watchdog 已被敌方 PreClean 杀光，VEH 仍能在敌方线程上下文里对抗）
static void funcfix_apply_thread(HANDLE h) {
    if (!g_funcfixDrActive || !g_jvmti || !g_jvmtiIfaceSaved) return;
    CONTEXT ctx;
    ctx.ContextFlags = CONTEXT_DEBUG_REGISTERS;
    if (!GetThreadContext(h, &ctx)) return;
    bool dirty = false;
    if (ctx.Dr2 != (uintptr_t)g_jvmti) { ctx.Dr2 = (uintptr_t)g_jvmti; dirty = true; }
    if (ctx.Dr3 != g_ffDr3Target)     { ctx.Dr3 = g_ffDr3Target;      dirty = true; }
    DWORD64 want = 0x10 | 0x100000 | 0xC00000 | 0x40 | 0x400000 | 0xC000000;
    if ((ctx.Dr7 & want) != want) { ctx.Dr7 |= want; dirty = true; }
    if (dirty) SetThreadContext(h, &ctx);
}

static void funcfix_watch_install() {
    if (g_funcfixVehHandle) return;
    if (g_hookWatchEnabled) return;   // DR2 与 hook-watch 互斥（hook-watch 当前休眠）
    g_funcfixVehHandle = AddVectoredExceptionHandler(1, funcfix_dr_veh);
    g_funcfixDrActive = (g_funcfixVehHandle != nullptr);
    if (g_funcfixDrActive) {
        fprintf(stderr, "[LOS] FuncFixWatch: DR2 write-watch armed (env iface pointer)\n");
    }
}

// 周期校验 + 写回（poller 每 ~500ms 调一次）
static void funcfix_reassert() {
    if (!g_jvmti) return;
    funcfix_save_iface();
    if (!g_jvmtiIfaceSaved) return;

    // ① env iface 指针：被 PeerJVMTI 换到影子表 → 写回（错误码 999 的根源）
    jvmtiInterface_1_* cur = *(jvmtiInterface_1_**)g_jvmti;
    if (cur != g_jvmtiIfaceSaved) {
        DWORD old = 0;
        if (VirtualProtect((void*)g_jvmti, sizeof(void*), PAGE_READWRITE, &old)) {
            *(jvmtiInterface_1_**)g_jvmti = g_jvmtiIfaceSaved;
            VirtualProtect((void*)g_jvmti, sizeof(void*), old, &old);
            InterlockedIncrement(&g_ffEnvRestoreCount);
            fprintf(stderr, "[LOS] FuncFixWatch: env iface %p -> %p shadow removed (count=%ld)\n",
                    (void*)cur, (void*)g_jvmtiIfaceSaved, g_ffEnvRestoreCount);
        }
    }

    // ② 全局 vtable hook 槽位重换（FuncFix "VTABLE SLOT RESTORED" 的逆操作）
    if (g_jvmtiVtableHooked) {
        void** vtable = (void**)g_jvmtiIfaceSaved;
        bool changed =
            vtable[JVMTI_VT_IDX_RedefineClasses]    != (void*)hooked_jvmti_RedefineClasses ||
            vtable[JVMTI_VT_IDX_RetransformClasses] != (void*)hooked_jvmti_RetransformClasses;
        if (!changed && g_enhancedHooksInstalled > 0) {
            changed = vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)]    != (void*)hooked_jvmti_SetEventNotificationMode
                   || vtable[JVMTI_VT_IDX_OF(IsModifiableClass)]           != (void*)hooked_jvmti_IsModifiableClass
                   || vtable[JVMTI_VT_IDX_OF(GetClassMethods)]             != (void*)hooked_jvmti_GetClassMethods
                   || vtable[JVMTI_VT_IDX_OF(GetClassFields)]              != (void*)hooked_jvmti_GetClassFields
                   || vtable[JVMTI_VT_IDX_OF(GetBytecodes)]                != (void*)hooked_jvmti_GetBytecodes
                   || vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)]            != (void*)hooked_jvmti_GetLoadedClasses
                   || vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)]       != (void*)hooked_jvmti_GetClassLoaderClasses
                   || vtable[JVMTI_VT_IDX_OF(IterateOverHeap)]             != (void*)hooked_jvmti_IterateOverHeap
                   || vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)] != (void*)hooked_jvmti_IterateOverInstancesOfClass;
        }
        if (changed) {
            DWORD old = 0;
            if (VirtualProtect(vtable, 256 * sizeof(void*), PAGE_READWRITE, &old)) {
                vtable[JVMTI_VT_IDX_RedefineClasses]    = (void*)hooked_jvmti_RedefineClasses;
                vtable[JVMTI_VT_IDX_RetransformClasses] = (void*)hooked_jvmti_RetransformClasses;
                if (g_enhancedHooksInstalled > 0) {
                    vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)]    = (void*)hooked_jvmti_SetEventNotificationMode;
                    vtable[JVMTI_VT_IDX_OF(IsModifiableClass)]           = (void*)hooked_jvmti_IsModifiableClass;
                    vtable[JVMTI_VT_IDX_OF(GetClassMethods)]             = (void*)hooked_jvmti_GetClassMethods;
                    vtable[JVMTI_VT_IDX_OF(GetClassFields)]              = (void*)hooked_jvmti_GetClassFields;
                    vtable[JVMTI_VT_IDX_OF(GetBytecodes)]                = (void*)hooked_jvmti_GetBytecodes;
                    vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)]            = (void*)hooked_jvmti_GetLoadedClasses;
                    vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)]       = (void*)hooked_jvmti_GetClassLoaderClasses;
                    vtable[JVMTI_VT_IDX_OF(IterateOverHeap)]             = (void*)hooked_jvmti_IterateOverHeap;
                    vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)] = (void*)hooked_jvmti_IterateOverInstancesOfClass;
                }
                VirtualProtect(vtable, 256 * sizeof(void*), old, &old);
                InterlockedIncrement(&g_ffSlotRestoreCount);
                fprintf(stderr, "[LOS] FuncFixWatch: jvmti vtable hook slots re-swapped (count=%ld)\n", g_ffSlotRestoreCount);
            }
        }
    }

    // ③ DR2 写监视点：首次布防 VEH，之后每 4 轮（~2s）全线程补挂
    static int drCounter = 0;
    if (!g_funcfixDrActive && !g_hookWatchEnabled) funcfix_watch_install();
    if (g_funcfixDrActive && (drCounter++ % 4) == 0) {
        funcfix_apply_dr_all_threads();
    }
}

static int x64_insn_len(BYTE* code) {
    if ((code[0] & 0xF0) == 0x40) { return 1 + x64_insn_len(code + 1); }
    BYTE op = code[0];
    if (op >= 0x50 && op <= 0x5F) return 1;
    if (op == 0xCC) return 1;
    if (op == 0x89 || op == 0x8B || op == 0x8D) {
        BYTE modrm = code[1]; BYTE mod = (modrm >> 6) & 3; BYTE rm = modrm & 7;
        int len = 2 + (rm == 4 ? 1 : 0);
        if (mod == 1) len += 1; else if (mod == 2) len += 4;
        return len;
    }
    if (op == 0x83 || op == 0x81) {
        BYTE modrm = code[1]; BYTE mod = (modrm >> 6) & 3; BYTE rm = modrm & 7;
        int len = (op == 0x83 ? 3 : 6) + (rm == 4 ? 1 : 0);
        if (mod == 1) len += 1; else if (mod == 2) len += 4;
        return len;
    }
    if (op == 0xE8 || op == 0xE9) return 5;
    return 1;
}

// ==================== Native 端 jar 扫描（绕过 Java nativeRegisterOriginal 时机问题）====================

// 通过 JNI 调用 java.util.zip.ZipFile 读取 jar 中所有 com/lx/loveofszh/*.class 字节码到 g_class_originals。
// 在 JNI_OnLoad 中调用，确保在任何 LOS 类被加载前完成缓存。
//
// 路径搜索策略（按顺序）：
//   1) cwd/mods/*.jar  — 逐个打开检查是否包含 com/lx/loveofszh/ 条目
//   2) cwd/los.jar      — 兜底（开发环境）
//
// 返回缓存的类数量。0 表示未找到或读取失败。
// 前置声明：解密函数定义在文件后部（nativeDecrypt 附近）
static unsigned char* los_decrypt(const char* className, const unsigned char* data, jsize len);
static int scan_mods_for_los_jar_and_cache(JNIEnv* env) {
    if (!env || !g_jvm) return 0;
    if (g_jar_scan_done) {
        // 已扫描过，直接返回当前缓存数量
        EnterCriticalSection(&g_class_cache_lock);
        int n = (int)g_class_originals.size();
        LeaveCriticalSection(&g_class_cache_lock);
        return n;
    }

    char cwd[MAX_PATH] = {0};
    if (!GetCurrentDirectoryA(MAX_PATH, cwd)) {
        fprintf(stderr, "[LOS] jar-scan: GetCurrentDirectoryA failed\n");
        g_jar_scan_done = true;
        g_jar_scan_succeeded = false;
        return 0;
    }
    if (g_cfgVerboseLog) fprintf(stderr, "[LOS] jar-scan: cwd='%s', g_configDir='%s'\n", cwd, g_configDir.c_str());

    // 缓存 JNI 方法 ID（ZipFile / Enumeration / ZipEntry / InputStream / ByteArrayOutputStream）
    jclass zfCls = env->FindClass("java/util/zip/ZipFile");
    if (!zfCls) {
        fprintf(stderr, "[LOS] jar-scan: ZipFile class not found\n");
        if (env->ExceptionCheck()) env->ExceptionClear();
        g_jar_scan_done = true;
        g_jar_scan_succeeded = false;
        return 0;
    }
    jmethodID zfCtor       = env->GetMethodID(zfCls, "<init>", "(Ljava/lang/String;)V");
    jmethodID zfEntries    = env->GetMethodID(zfCls, "entries", "()Ljava/util/Enumeration;");
    jmethodID zfGetIS      = env->GetMethodID(zfCls, "getInputStream", "(Ljava/util/zip/ZipEntry;)Ljava/io/InputStream;");
    jmethodID zfClose      = env->GetMethodID(zfCls, "close", "()V");

    jclass enumCls = env->FindClass("java/util/Enumeration");
    jmethodID enumHasMore = env->GetMethodID(enumCls, "hasMoreElements", "()Z");
    jmethodID enumNext    = env->GetMethodID(enumCls, "nextElement", "()Ljava/lang/Object;");

    jclass zeCls = env->FindClass("java/util/zip/ZipEntry");
    jmethodID zeGetName = env->GetMethodID(zeCls, "getName", "()Ljava/lang/String;");

    jclass isCls = env->FindClass("java/io/InputStream");
    jmethodID isRead = env->GetMethodID(isCls, "read", "([B)I");
    jmethodID isClose = env->GetMethodID(isCls, "close", "()V");

    jclass baCls = env->FindClass("java/io/ByteArrayOutputStream");
    jmethodID baCtor = env->GetMethodID(baCls, "<init>", "()V");
    jmethodID baWrite = env->GetMethodID(baCls, "write", "([BII)V");
    jmethodID baToByteArray = env->GetMethodID(baCls, "toByteArray", "()[B");

    if (!zfCtor || !zfEntries || !zfGetIS || !zfClose ||
        !enumHasMore || !enumNext || !zeGetName ||
        !isRead || !isClose || !baCtor || !baWrite || !baToByteArray) {
        fprintf(stderr, "[LOS] jar-scan: missing method IDs\n");
        if (env->ExceptionCheck()) env->ExceptionClear();
        g_jar_scan_done = true;
        g_jar_scan_succeeded = false;
        return 0;
    }

    jbyteArray readBuf = env->NewByteArray(16384);
    if (!readBuf) {
        fprintf(stderr, "[LOS] jar-scan: failed to alloc read buffer\n");
        g_jar_scan_done = true;
        g_jar_scan_succeeded = false;
        return 0;
    }

    auto try_cache_jar = [&](const char* jarPath) -> int {
        jobject zf = nullptr;
        jobject entries = nullptr;
        jobject baos = nullptr;
        int cached = 0;

        jstring jpath = env->NewStringUTF(jarPath);
        if (!jpath) return 0;
        zf = env->NewObject(zfCls, zfCtor, jpath);
        env->DeleteLocalRef(jpath);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return 0;
        }
        if (!zf) return 0;

        entries = env->CallObjectMethod(zf, zfEntries);
        if (env->ExceptionCheck()) { env->ExceptionClear(); goto cleanup; }
        if (!entries) goto cleanup;

        baos = env->NewObject(baCls, baCtor);
        if (!baos) goto cleanup;

        while (env->CallBooleanMethod(entries, enumHasMore) == JNI_TRUE) {
            if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
            jobject entry = env->CallObjectMethod(entries, enumNext);
            if (env->ExceptionCheck()) { env->ExceptionClear(); continue; }
            if (!entry) continue;

            jstring jname = (jstring)env->CallObjectMethod(entry, zeGetName);
            if (env->ExceptionCheck()) { env->ExceptionClear(); env->DeleteLocalRef(entry); continue; }
            if (!jname) { env->DeleteLocalRef(entry); continue; }

            const char* nameChars = env->GetStringUTFChars(jname, nullptr);
            if (!nameChars) { env->DeleteLocalRef(jname); env->DeleteLocalRef(entry); continue; }

            bool isLos = (strncmp(nameChars, "com/lx/loveofszh/", 17) == 0)
                       || (strncmp(nameChars, "com/lx/obf/", 11) == 0);
            size_t nameLen = strlen(nameChars);
            bool isClass = nameLen >= 6 && isLos
                    && strcmp(nameChars + nameLen - 6, ".class") == 0;

            if (!isLos || !isClass) {
                env->ReleaseStringUTFChars(jname, nameChars);
                env->DeleteLocalRef(jname);
                env->DeleteLocalRef(entry);
                continue;
            }

            std::string className(nameChars, nameLen - 6);
            const std::string pseudoDir("/__losz/");
            size_t pseudoPos = className.find(pseudoDir);
            if (pseudoPos != std::string::npos) {
                className.replace(pseudoPos, pseudoDir.size(), "/");
            }
            env->ReleaseStringUTFChars(jname, nameChars);

            // 读取输入流到 ByteArrayOutputStream
            jobject is = env->CallObjectMethod(zf, zfGetIS, entry);
            if (env->ExceptionCheck()) { env->ExceptionClear(); env->DeleteLocalRef(jname); env->DeleteLocalRef(entry); continue; }
            if (!is) { env->DeleteLocalRef(jname); env->DeleteLocalRef(entry); continue; }

            // 重置 baos（重新 new 一个）
            if (baos) env->DeleteLocalRef(baos);
            baos = env->NewObject(baCls, baCtor);
            if (!baos) { env->DeleteLocalRef(is); env->DeleteLocalRef(jname); env->DeleteLocalRef(entry); continue; }

            while (true) {
                jint n = env->CallIntMethod(is, isRead, readBuf);
                if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
                if (n <= 0) break;
                env->CallVoidMethod(baos, baWrite, readBuf, 0, n);
                if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
            }
            env->CallVoidMethod(is, isClose);
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteLocalRef(is);

            jbyteArray bytes = (jbyteArray)env->CallObjectMethod(baos, baToByteArray);
            if (env->ExceptionCheck()) { env->ExceptionClear(); env->DeleteLocalRef(jname); env->DeleteLocalRef(entry); continue; }
            if (!bytes) { env->DeleteLocalRef(jname); env->DeleteLocalRef(entry); continue; }

            jsize blen = env->GetArrayLength(bytes);
            if (blen > 0) {
                jbyte* data = env->GetByteArrayElements(bytes, nullptr);
                if (data) {
                    // 服务层类(原名)已字节加密：尝试解密，若结果为合法 class (CAFEBABE) 则缓存明文，
                    // 否则为引导明文类，原样缓存。native ClassFileLoadHook 据此在正常加载时返回明文。
                    unsigned char* cachedBytes = (unsigned char*)data;
                    unsigned char* dec = los_decrypt(className.c_str(), (unsigned char*)data, blen);
                    if (dec && blen >= 4 && dec[0] == 0xCA && dec[1] == 0xFE
                            && dec[2] == 0xBA && dec[3] == 0xBE) {
                        cachedBytes = dec;
                    } else if (dec) {
                        delete[] dec;
                    }
                    EnterCriticalSection(&g_class_cache_lock);
                    g_class_originals[className] = std::vector<unsigned char>(
                        cachedBytes, cachedBytes + blen);
                    LeaveCriticalSection(&g_class_cache_lock);
                    if (cachedBytes != (unsigned char*)data) delete[] cachedBytes;
                    cached++;
                    env->ReleaseByteArrayElements(bytes, data, JNI_ABORT);
                }
            }
            env->DeleteLocalRef(bytes);
            env->DeleteLocalRef(jname);
            env->DeleteLocalRef(entry);
        }

    cleanup:
        if (baos) env->DeleteLocalRef(baos);
        if (entries) env->DeleteLocalRef(entries);
        if (zf) {
            env->CallVoidMethod(zf, zfClose);
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteLocalRef(zf);
        }
        return cached;
    };

    int totalCached = 0;

    // 搜索路径候选目录列表（按优先级）：
    //   1) g_configDir + "\mods"  — los.ini 所在目录下的 mods/（最可靠，HMCL 启动时 cwd 不一定是游戏目录）
    //   2) cwd + "\mods"          — 当前工作目录下的 mods/
    //   3) g_configDir            — los.ini 所在目录本身（某些布局 jar 与 ini 同级）
    std::vector<std::string> searchDirs;
    if (!g_configDir.empty()) {
        searchDirs.push_back(g_configDir + "\\mods");
        searchDirs.push_back(g_configDir);
    }
    searchDirs.push_back(std::string(cwd) + "\\mods");

    // 使用 W 版本 API 获取 UTF-16 文件名，再转 UTF-8 传给 Java ZipFile。
    // 否则 cp936 系统上文件名中的非 ANSI 字符（如西里尔字母 О）会丢失，ZipFile 构造失败。
    auto ansiToWide = [](const std::string& s) -> std::wstring {
        if (s.empty()) return std::wstring();
        int wlen = MultiByteToWideChar(CP_ACP, 0, s.c_str(), (int)s.size(), nullptr, 0);
        std::wstring w(s.size(), L'\0');
        w.resize(wlen);
        MultiByteToWideChar(CP_ACP, 0, s.c_str(), (int)s.size(), &w[0], wlen);
        return w;
    };
    auto wideToUtf8 = [](const std::wstring& w) -> std::string {
        if (w.empty()) return std::string();
        int len = WideCharToMultiByte(CP_UTF8, 0, w.c_str(), (int)w.size(), nullptr, 0, nullptr, nullptr);
        std::string s(len, 0);
        WideCharToMultiByte(CP_UTF8, 0, w.c_str(), (int)w.size(), &s[0], len, nullptr, nullptr);
        return s;
    };

    WIN32_FIND_DATAW fdw;
    for (size_t di = 0; di < searchDirs.size() && totalCached == 0; di++) {
        const std::string& modsDir = searchDirs[di];
        std::wstring wmodsDir = ansiToWide(modsDir);
        std::wstring wsearchPattern = wmodsDir + L"\\*.jar";
        if (g_cfgVerboseLog) fprintf(stderr, "[LOS] jar-scan: searching '%s'\n", modsDir.c_str());
        HANDLE hFind = FindFirstFileW(wsearchPattern.c_str(), &fdw);
        if (hFind == INVALID_HANDLE_VALUE) {
            fprintf(stderr, "[LOS] jar-scan:   FindFirstFileW failed (errno=%d)\n", (int)GetLastError());
            continue;
        }
        int jarCount = 0;
        do {
            if (fdw.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) continue;
            jarCount++;
            std::string utf8Name = wideToUtf8(fdw.cFileName);
            std::string utf8JarPath = modsDir + "\\" + utf8Name;
            int n = try_cache_jar(utf8JarPath.c_str());
            if (g_cfgVerboseLog) fprintf(stderr, "[LOS] jar-scan:   '%s' -> %d classes\n", utf8Name.c_str(), n);
            if (n > 0) {
                fprintf(stderr, "[LOS] jar-scan: found LOS jar '%s', cached %d classes\n",
                        utf8JarPath.c_str(), n);
                totalCached += n;
                break; // 只取第一个包含 LOS 类的 jar
            }
        } while (FindNextFileW(hFind, &fdw));
        if (g_cfgVerboseLog) fprintf(stderr, "[LOS] jar-scan:   searched %d jars in '%s'\n", jarCount, modsDir.c_str());
        FindClose(hFind);
    }

    // 搜索路径 2：cwd/los.jar（开发环境兜底）
    if (totalCached == 0) {
        std::string devJar = std::string(cwd) + "\\los.jar";
        if (GetFileAttributesA(devJar.c_str()) != INVALID_FILE_ATTRIBUTES) {
            int n = try_cache_jar(devJar.c_str());
            if (n > 0) {
                fprintf(stderr, "[LOS] jar-scan: found LOS jar (dev) '%s', cached %d classes\n",
                        devJar.c_str(), n);
                totalCached += n;
            }
        }
    }

    env->DeleteLocalRef(readBuf);

    g_jar_scan_done = true;
    g_jar_scan_succeeded = (totalCached > 0);
    fprintf(stderr, "[LOS] bytecode cache: %d classes%s\n",
            totalCached, g_jar_scan_succeeded ? "" : " (failed)");
    return totalCached;
}

// ==================== ClassFileLoadHook（-agentpath 路径）====================

// 前置声明
static unsigned char* transform_instrumentation_impl(
    const unsigned char* classData, jint classDataLen, jint* newLen);

static void JNICALL classFileLoadHook(
    jvmtiEnv* jvmti,
    JNIEnv* jni,
    jclass classBeingRedefined,
    jobject loader,
    const char* name,
    jobject protectionDomain,
    jint classDataLen,
    const unsigned char* classData,
    jint* newClassDataLen,
    unsigned char** newClassData)
{
    if (name == nullptr) return;

    // ---- JSNI 轮询 & ClassLoadHook 回调 ----
    poll_jsni(jni);

    if (is_death_player_name(name) && classBeingRedefined != nullptr && g_class_cache_ready
            && !hotreload_on()
            && *newClassData == nullptr) {
        if (restore_cached_class_bytes(jvmti, name, classDataLen, classData,
                newClassDataLen, newClassData)) {
            block_death_player_redefine_log("ClassFileLoadHook restore", false);
            return;
        }
    }

    // LOS 类拦截：native 端在 JNI_OnLoad 时已扫描 mods/*.jar 并缓存所有 com/lx/loveofszh/*.class 原始字节码。
    // - 命中缓存：若当前字节码与缓存不同，返回缓存的原版字节码（拒绝 pig2mod 篡改）。
    // - 未命中 + retransform + 扫描成功：阻断（pig2mod 试图注入伪类）。
    // - 未命中 + 首次加载 或 扫描失败：放行并缓存当前字节码（避免误伤 jar-scan 漏掉的类导致 JSNI 等关键类加载失败）。
    if (g_class_cache_ready && *newClassData == nullptr) {
        std::string className(name);
        if (className.find("com/lx/loveofszh/") == 0 || className.find("com/lx/obf/") == 0) {
            InterlockedIncrement(&g_losHookCalls);

            // ---- 密文兜底：当前字节不是合法 class（无 CAFEBABE 头）时现场解密 ----
            // 加密类（Cat B：service/obf 层，保留原名）的正常加载必须经此解密。
            // 旧逻辑只依赖 JNI_OnLoad jar-scan 预解密缓存；一旦扫描漏掉/解密失败，
            // 密文原样进 JVM → ClassFormatError（2026-08-15 生产实测）。
            // 现场解密后：与缓存（明文）比对 → 不一致以缓存为准（反篡改不变）；
            // 缓存未命中/缓存是密文 → 回填明文，形成自愈。
            bool isPlain = (classDataLen >= 4 && classData[0] == 0xCA && classData[1] == 0xFE
                            && classData[2] == 0xBA && classData[3] == 0xBE);
            if (!isPlain && classDataLen > 0) {
                unsigned char* dec = los_decrypt(name, classData, classDataLen);
                if (dec) {
                    if (!(dec[0] == 0xCA && dec[1] == 0xFE && dec[2] == 0xBA && dec[3] == 0xBE)) {
                        delete[] dec;
                        dec = nullptr;
                    } else {
                        static int decLogCount = 0;
                        if (decLogCount < 20) {
                            decLogCount++;
                            fprintf(stderr, "[LOS] CFLH: on-the-fly decrypted '%s' (%d bytes)\n", name, (int)classDataLen);
                        }
                    }
                } else {
                    static int decFailCount = 0;
                    if (decFailCount < 20) {
                        decFailCount++;
                        fprintf(stderr, "[LOS] CFLH: los_decrypt FAILED for '%s' (%d bytes)!\n", name, (int)classDataLen);
                    }
                }
                if (dec) {
                    bool served = false;
                    EnterCriticalSection(&g_class_cache_lock);
                    auto cit = g_class_originals.find(className);
                    bool cacheIsPlain = (cit != g_class_originals.end()
                            && cit->second.size() >= 4
                            && cit->second[0] == 0xCA && cit->second[1] == 0xFE
                            && cit->second[2] == 0xBA && cit->second[3] == 0xBE);
                    if (cacheIsPlain) {
                        const auto& orig = cit->second;
                        if (orig.size() == (size_t)classDataLen
                                && std::memcmp(orig.data(), dec, classDataLen) == 0) {
                            // 解密结果与缓存明文一致 → 用解密结果
                        } else {
                            // 反篡改：与缓存不一致 → 以缓存明文为准
                            jvmtiError err = jvmti->Allocate((jint)orig.size(), newClassData);
                            if (err == JVMTI_ERROR_NONE) {
                                std::memcpy(*newClassData, orig.data(), orig.size());
                                *newClassDataLen = (jint)orig.size();
                                InterlockedIncrement(&g_losRestoreCount);
                                served = true;
                            }
                        }
                    } else {
                        // 缓存缺失或缓存里是密文 → 回填明文（自愈）
                        g_class_originals[className] = std::vector<unsigned char>(dec, dec + classDataLen);
                    }
                    LeaveCriticalSection(&g_class_cache_lock);
                    if (!served) {
                        jvmtiError err = jvmti->Allocate((jint)classDataLen, newClassData);
                        if (err == JVMTI_ERROR_NONE) {
                            std::memcpy(*newClassData, dec, classDataLen);
                            *newClassDataLen = classDataLen;
                        }
                    }
                    delete[] dec;
                    return;
                }
                // 解密失败：落到下面的缓存逻辑（大概率 ClassFormatError，但诊断已打出）
            }

            EnterCriticalSection(&g_class_cache_lock);
            auto it = g_class_originals.find(className);
            if (it != g_class_originals.end()) {
                const auto& orig = it->second;
                // 如果当前字节码与缓存的原始字节码不同，返回缓存的字节码
                if ((jint)orig.size() != classDataLen ||
                    std::memcmp(orig.data(), classData, classDataLen) != 0) {
                    jvmtiError err = jvmti->Allocate((jint)orig.size(), newClassData);
                    if (err == JVMTI_ERROR_NONE) {
                        std::memcpy(*newClassData, orig.data(), orig.size());
                        *newClassDataLen = (jint)orig.size();
                        InterlockedIncrement(&g_losRestoreCount);
                    }
                }
                LeaveCriticalSection(&g_class_cache_lock);
                // 直接返回，不调用 call_jsni_classload_hook
                return;
            }
            bool scanOk = g_jar_scan_succeeded;
            bool isRetransform = (classBeingRedefined != nullptr);
            LeaveCriticalSection(&g_class_cache_lock);

            if (scanOk && isRetransform) {
                // 扫描成功 + retransform + 未命中：判定为 pig2mod 试图注入伪类，阻断。
                jvmtiError err = jvmti->Allocate(4, newClassData);
                if (err == JVMTI_ERROR_NONE) {
                    (*newClassData)[0] = 0xDE;
                    (*newClassData)[1] = 0xAD;
                    (*newClassData)[2] = 0xBE;
                    (*newClassData)[3] = 0xEF;
                    *newClassDataLen = 4;
                    InterlockedIncrement(&g_losBlockCount);
                    static int blockLogCount = 0;
                    if (blockLogCount < 50) {
                        blockLogCount++;
                        fprintf(stderr, "[LOS] ClassFileLoadHook: BLOCKED uncached LOS class '%s' (retransform)\n",
                                name);
                    }
                }
                return;
            }

            // 首次加载 或 扫描未完成：放行并缓存当前字节码（首次加载时）
            // 注意：这会缓存 pig2mod 篡改的字节码为"原始"，但后续 nativeRegisterOriginal 会覆盖。
            // 优先保证 JSNI 等关键类能正常加载，否则整个 JSNI 机制会卡死。
            EnterCriticalSection(&g_class_cache_lock);
            if (classBeingRedefined == nullptr && classDataLen > 0) {
                std::vector<unsigned char> copy(classData, classData + classDataLen);
                g_class_originals[className] = std::move(copy);
            }
            LeaveCriticalSection(&g_class_cache_lock);
        }
    }

    if (g_clh_active && g_clh_class && g_clh_method && !hotreload_on()) {
        jint jsniLen = 0;
        unsigned char* jsniData = nullptr;
        bool hooked = call_jsni_classload_hook(jni, classBeingRedefined, loader, name,
                protectionDomain, classDataLen, classData, &jsniLen, &jsniData);
        if (classBeingRedefined != nullptr && std::strstr(name, "kibn") != nullptr) {
            fprintf(stderr, "[LOS] CFLH retransform %s clh_active=%d hooked=%d len=%d\n",
                    name, (int)g_clh_active, (int)hooked, (int)classDataLen);
        }
        if (hooked) {
            *newClassData = jsniData;
            *newClassDataLen = jsniLen;
            // JSNI ClassLoadHook 已产生修改后的字节码，
            // 继续执行原生 LOS 保护（作为备份）
        }
    }

    // jdk.internal.misc.Unsafe: 真正的 native 实现（JDK 17+）。
    // 始终注入字节码补丁 — 这是唯一能拦截 JIT intrinsic 的方式。
    // 补丁逻辑：rename putInt→$$lo_putInt（保留 native），新增非 native putInt wrapper，
    // wrapper 内含 ThreadLocal 守卫检查。由于 wrapper 是普通 Java 方法，
    // JIT 不会将其 intrinsic 为直接 mov 指令，守卫必然执行。
    if (std::strcmp(name, "jdk/internal/misc/Unsafe") == 0) {
        // 已打过字节码补丁，跳过后续重转换事件
        if (g_bytecodePatched && classBeingRedefined != nullptr) return;

        jvmtiError err = jvmti->Allocate(PATCHED_UNSAFE_LEN, newClassData);
        if (err != JVMTI_ERROR_NONE) return;
        std::memcpy(*newClassData, PATCHED_UNSAFE_BYTES, PATCHED_UNSAFE_LEN);
        *newClassDataLen = PATCHED_UNSAFE_LEN;

        if (classBeingRedefined == nullptr) {
            const char* prefixes[] = { "$$lo_" };
            jvmti->SetNativeMethodPrefixes(1, (char**)prefixes);
        }

        // 标记 hook 已被调用（但补丁是否真正生效取决于 RetransformClasses/RedefineClasses 的返回值）
        g_bytecodeHookCalled = true;
        // 如果是首次加载（classBeingRedefined == nullptr），补丁立即生效
        if (classBeingRedefined == nullptr) {
            g_bytecodePatched = true;
        }
        return;
    }

    // sun.misc.Unsafe (JDK 8/11 fallback): 此时 putInt/putIntVolatile 仍是 native 方法。
    // 仅当 jdk.internal.misc.Unsafe 未被补丁时才处理（JDK 8/11 没有那个类）。
    if (std::strcmp(name, "sun/misc/Unsafe") == 0) {
        // internal Unsafe 已补丁则跳过
        if (g_bytecodePatched) return;
        if (classBeingRedefined != nullptr) return;

        jvmtiError err = jvmti->Allocate(PATCHED_UNSAFE_LEN, newClassData);
        if (err != JVMTI_ERROR_NONE) return;
        std::memcpy(*newClassData, PATCHED_UNSAFE_BYTES, PATCHED_UNSAFE_LEN);
        *newClassDataLen = PATCHED_UNSAFE_LEN;

        if (classBeingRedefined == nullptr) {
            const char* prefixes[] = { "$$lo_" };
            jvmti->SetNativeMethodPrefixes(1, (char**)prefixes);
        }

        g_bytecodeHookCalled = true;
        if (classBeingRedefined == nullptr) {
            g_bytecodePatched = true;
        }
        return;
    }

    // ---- 处理 sun/instrument/InstrumentationImpl（Instrumentation 守卫）----
    if (g_instrGuardActive && std::strcmp(name, "sun/instrument/InstrumentationImpl") == 0) {
        bool asmDone = false;

        // 优先 ASM 路径：通过 Java ASM 转换（按方法名匹配，不依赖常量池索引）
        // pig2mod 修改字节码结构导致 native 硬编码常量池匹配失效，ASM 不受影响
        if (g_transformServiceClass && g_transformAsmMethod && jni) {
            jbyteArray jbytes = jni->NewByteArray(classDataLen);
            if (jbytes) {
                jni->SetByteArrayRegion(jbytes, 0, classDataLen, (jbyte*)classData);
                jbyteArray result = (jbyteArray)jni->CallStaticObjectMethod(
                        g_transformServiceClass, g_transformAsmMethod, jbytes);
                jni->DeleteLocalRef(jbytes);
                if (jni->ExceptionCheck()) {
                    jni->ExceptionClear();
                }
                if (result) {
                    jint resultLen = jni->GetArrayLength(result);
                    jbyte* resultBytes = jni->GetByteArrayElements(result, nullptr);
                    if (resultBytes && resultLen > 0) {
                        unsigned char* transformed = nullptr;
                        jvmtiError err = jvmti->Allocate(resultLen, &transformed);
                        if (err == JVMTI_ERROR_NONE) {
                            std::memcpy(transformed, resultBytes, resultLen);
                            *newClassData = transformed;
                            *newClassDataLen = resultLen;
                            g_instrBytecodeInjected = true;
                            asmDone = true;
                            if (classBeingRedefined == nullptr) {
                                g_instrNativeRegPending = true;
                            }
                            // 缓存 ASM 转换后的字节码，供 RedefineClasses 重试用
                            // （当 RetransformClasses 返回 err=63 UNMODIFIABLE_CLASS 时）
                            if (g_asmTransformedBytes) {
                                jvmti->Deallocate(g_asmTransformedBytes);
                                g_asmTransformedBytes = nullptr;
                            }
                            g_asmTransformedLen = resultLen;
                            jvmti->Allocate(resultLen, &g_asmTransformedBytes);
                            if (g_asmTransformedBytes) {
                                std::memcpy(g_asmTransformedBytes, resultBytes, resultLen);
                            }
                            fprintf(stderr, "[LOS] ClassFileLoadHook: ASM transform success for InstrumentationImpl (%d bytes, cached)\n", (int)resultLen);
                        }
                        jni->ReleaseByteArrayElements(result, resultBytes, JNI_ABORT);
                    }
                    jni->DeleteLocalRef(result);
                }
            }
        }

        // 降级路径：native 硬编码常量池匹配
        if (!asmDone) {
            jint newLen = 0;
            unsigned char* transformed = transform_instrumentation_impl(classData, classDataLen, &newLen);
            if (transformed != nullptr) {
                *newClassData = transformed;
                *newClassDataLen = newLen;
                g_instrBytecodeInjected = true;

                // 首次加载时：类尚未定义，RegisterNatives 需延迟
                if (classBeingRedefined == nullptr) {
                    g_instrNativeRegPending = true;
                }
            }
        }
        return;
    }

    if (g_instrGuardActive && std::strcmp(name, "sun/instrument/TransformerManager") == 0
            && g_transformServiceClass && g_transformManagerAsmMethod && jni) {
        jbyteArray jbytes = jni->NewByteArray(classDataLen);
        if (jbytes) {
            jni->SetByteArrayRegion(jbytes, 0, classDataLen, (jbyte*)classData);
            jbyteArray result = (jbyteArray)jni->CallStaticObjectMethod(
                    g_transformServiceClass, g_transformManagerAsmMethod, jbytes);
            jni->DeleteLocalRef(jbytes);
            if (jni->ExceptionCheck()) jni->ExceptionClear();
            if (result) {
                jint resultLen = jni->GetArrayLength(result);
                jbyte* resultBytes = jni->GetByteArrayElements(result, nullptr);
                if (resultBytes && resultLen > 0) {
                    unsigned char* transformed = nullptr;
                    if (jvmti->Allocate(resultLen, &transformed) == JVMTI_ERROR_NONE) {
                        std::memcpy(transformed, resultBytes, resultLen);
                        *newClassData = transformed;
                        *newClassDataLen = resultLen;
                        fprintf(stderr, "[LOS] CFLH: TransformerManager.transform guard injected (%d bytes)\n", (int)resultLen);
                    }
                    jni->ReleaseByteArrayElements(result, resultBytes, JNI_ABORT);
                }
                jni->DeleteLocalRef(result);
            }
        }
        return;
    }

    // 注：java/lang/reflect/Field 和 java/lang/reflect/Method 的 ASM 转换已移除。
    // 原因：RetransformClasses 不允许添加新方法（JVMTI_ERROR_UNSUPPORTED_REDEFINITION_METHOD_ADDED=63），
    // 且 Field/Method 类在 JVM 早期已加载，ClassFileLoadHook 不会被再次调用。
    // 反反射改由反 Unsafe hook 覆盖：Field.get*/set* → Unsafe.getObject/putObject → hooked_Unsafe_getObject 检查调用栈。
}

// ==================== 入口点 ====================

BOOL APIENTRY DllMain(HMODULE hModule, DWORD reason, LPVOID lpReserved) {
    if (reason == DLL_PROCESS_ATTACH) {
        DisableThreadLibraryCalls(hModule);
        g_selfModule = hModule;
        InitializeCriticalSection(&g_class_cache_lock);
        g_class_cache_ready = true;
    }
    if (reason == DLL_PROCESS_DETACH) {
        // Overlay/DeathItem2 窗口和线程必须在 DLL 卸载前由其所属线程销毁。
        g_lxOverlayEnabled = false;
        lxOverlayStop();
        deathStopPusherThread();
        if (g_deathHwnd && IsWindow(g_deathHwnd)) DestroyWindow(g_deathHwnd);
        g_deathHwnd = nullptr;
        if (g_deathMemDC) { DeleteDC(g_deathMemDC); g_deathMemDC = nullptr; }
        if (g_deathDib) { DeleteObject(g_deathDib); g_deathDib = nullptr; }
        g_deathBits = nullptr;
        if (g_pfnNtUserUpdateLayeredWindow) {
            VirtualFree(g_pfnNtUserUpdateLayeredWindow, 0, MEM_RELEASE);
            g_pfnNtUserUpdateLayeredWindow = nullptr;
        }
        guard_core_stop();
        if (g_class_cache_ready) {
            DeleteCriticalSection(&g_class_cache_lock);
        }
    }
    return TRUE;
}

/**
 * Agent_OnLoad — 作为 -agentpath 加载时调用（JVM 启动早期，Unsafe 未加载）
 */
extern "C" JNIEXPORT jint JNICALL Agent_OnLoad(JavaVM* vm, char* options, void* reserved) {
    fprintf(stderr, "[LOS] Agent_OnLoad start\n");
    g_jvm = vm;

    load_los_config();

    // 必须在任何全局 hook / JVMTI vtable 写入前选主。
    // 同一 JVM 可能有多个临时路径加载本 DLL；passive 实例只保留 JNI 导出，不触碰进程级状态。
    if (!guard_core_try_become_owner()) {
        fprintf(stderr, "[LOS] Agent_OnLoad: owner is another LOS instance, passive init only\n");
        return JNI_OK;
    }

    install_getenv_hook(vm);

    if (vm->GetEnv((void**)&g_jvmti, JVMTI_VERSION_1_2) != JNI_OK) {
        fprintf(stderr, "[LOS] Agent_OnLoad: GetEnv(JVMTI) failed\n");
        return JNI_ERR;
    }
    fprintf(stderr, "[LOS] Agent_OnLoad: JVMTI ready\n");

    install_jvmti_vtable_hooks(g_jvmti);

    jvmtiCapabilities caps = {0};
    caps.can_retransform_classes = 1;
    caps.can_retransform_any_class = 1;
    caps.can_get_bytecodes = 1;  // AntiMethodHandle 诊断
    jvmtiError capErr = g_jvmti->AddCapabilities(&caps);
    if (capErr != JVMTI_ERROR_NONE) {
        fprintf(stderr, "[LOS] Agent_OnLoad: AddCapabilities failed: %d\n", (int)capErr);
        return JNI_ERR;
    }

    jvmtiEventCallbacks callbacks = {0};
    callbacks.ClassFileLoadHook = &classFileLoadHook;
    g_jvmti->SetEventCallbacks(&callbacks, (jint)sizeof(callbacks));
    g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
    fprintf(stderr, "[LOS] Agent_OnLoad: ClassFileLoadHook registered\n");

    if (g_cfgDisableGdi) {
        fprintf(stderr, "[LOS] Agent_OnLoad: disabling GDI functions...\n");
        apply_return_lib_all("Msimg32.dll");
        apply_return_func("Gdi32.dll", "StretchBlt");
        apply_return_func("Gdi32.dll", "SetPixel");
    }

    if (g_cfgDisableWindow) {
        fprintf(stderr, "[LOS] Agent_OnLoad: disabling Window functions...\n");
        apply_return_func("User32.dll", "EnableWindow");
        apply_return_func("User32.dll", "FillRect");
        apply_return_func("User32.dll", "SetWindowLongPtrW");
        apply_return_func("User32.dll", "SetWindowLongPtrA");
        g_disableWindowEnabled = true;
    }

    start_jsni_poller();
    guard_core_start();  // GuardCore 自愈守护 watchdog
    // 保存 glfwSwapBuffers 的原始字节（在对方 hook 之前保存）
    saveGlfwSwapBuffersBytes();
    fprintf(stderr, "[LOS] Agent_OnLoad done\n");
    return JNI_OK;
}

/**
 * JNI_OnLoad — 作为 System.load() 加载时调用
 * 只做 JVM TI 基础初始化（保留给 -agentpath 场景）。
 */
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    LOS_VERBOSE("[LOS] JNI_OnLoad start\n");
    g_jvm = vm;

    load_los_config();

    // 必须早于 ExitProcess/GetEnv/JVMTI/GDI 等所有进程级 hook 选主，
    // 否则第二份临时 DLL 会先覆盖第一份 hook，再被 owner watchdog 误判为摘钩。
    if (!guard_core_try_become_owner()) {
        LOS_VERBOSE("[LOS] JNI_OnLoad: owner is another LOS instance, passive init only\n");
        return JNI_VERSION_1_6;
    }

    // 最先安装 exit hook，防止敌方 mod 在 clinit 中 halt
    // 必须在其他操作之前，确保即使后续操作失败 exit hook 也已就位
    install_native_exit_guard();

    // 尽早安装 exec hook，拦截 pig2mod 的 ProcessBuilder 带参重启（-javaagent + BootstrapLauncher）。
    // pig2mod 只在 MyXformService 静态块里重启一次，必须在它之前挂上 hook 才拦得到，
    // 因此放在 JNI_OnLoad（DLL 最早加载点）而非等 SetAntiExec 命令。
    if (g_antiExecEnabled) {
        install_native_exec_guard();
    }

    install_getenv_hook(vm);

    if (vm->GetEnv((void**)&g_jvmti, JVMTI_VERSION_1_2) != JNI_OK) {
        fprintf(stderr, "[LOS] JNI_OnLoad: GetEnv(JVMTI) failed, fallback to JNI-only\n");
        g_jvmti = nullptr;
    } else {
        LOS_VERBOSE("[LOS] JNI_OnLoad: JVMTI ready\n");

        install_jvmti_vtable_hooks(g_jvmti);

        jvmtiCapabilities caps = {0};
        caps.can_retransform_classes = 1;
        caps.can_retransform_any_class = 1;
        caps.can_redefine_classes = 1;
        caps.can_redefine_any_class = 1;
        caps.can_get_bytecodes = 1;  // AntiMethodHandle 诊断：验证重定义是否生效
        caps.can_generate_breakpoint_events = 1;  // AntiMethodHandle SetBreakpoint 需要
        // 注意：不能把 can_generate_method_entry_events 加进同一个包——本 JVM 不支持该能力，
        // AddCapabilities 是"全有或全无"，包内任一能力不可用会导致整包被拒（98），
        // 连 retransform/breakpoint 等已支持能力也一并丢失。
        jvmtiError capErr = g_jvmti->AddCapabilities(&caps);
        if (capErr != JVMTI_ERROR_NONE) {
            // 整包被拒（98 NOT_AVAILABLE，通常是包内个别能力本 JVM 不支持导致）。
            // 逐个添加 retransform/redefine 能力，确保核心能力不因整包校验失败而丢失。
            fprintf(stderr, "[LOS] JNI_OnLoad: AddCapabilities batch failed: %d, trying individually\n", (int)capErr);
            jvmtiCapabilities c1 = {0}; c1.can_retransform_classes = 1;
            if (g_jvmti->AddCapabilities(&c1) != JVMTI_ERROR_NONE)
                fprintf(stderr, "[LOS] JNI_OnLoad: AddCap can_retransform_classes failed: %d\n", (int)g_jvmti->AddCapabilities(&c1));
            jvmtiCapabilities c2 = {0}; c2.can_redefine_classes = 1;
            g_jvmti->AddCapabilities(&c2);
            jvmtiCapabilities c3 = {0}; c3.can_retransform_any_class = 1;
            g_jvmti->AddCapabilities(&c3);
            jvmtiCapabilities c4 = {0}; c4.can_redefine_any_class = 1;
            g_jvmti->AddCapabilities(&c4);
            jvmtiCapabilities c5 = {0}; c5.can_get_bytecodes = 1;
            g_jvmti->AddCapabilities(&c5);
            jvmtiCapabilities c6 = {0}; c6.can_generate_breakpoint_events = 1;
            g_jvmti->AddCapabilities(&c6);
        }

        if (g_jvmti) {
            jvmtiEventCallbacks callbacks = {0};
            callbacks.ClassFileLoadHook = &classFileLoadHook;
            callbacks.Breakpoint = &los_breakpoint_callback;  // AntiMethodHandle
            callbacks.MethodEntry = &los_method_entry_callback;  // AntiMethodHandle (MethodEntry 回退)
            g_jvmti->SetEventCallbacks(&callbacks, (jint)sizeof(callbacks));
            g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
            LOS_VERBOSE("[LOS] JNI_OnLoad: ClassFileLoadHook registered\n");
        }
    }

    if (g_cfgDisableGdi) {
        fprintf(stderr, "[LOS] JNI_OnLoad: disabling GDI functions...\n");
        apply_return_lib_all("Msimg32.dll");
        apply_return_func("Gdi32.dll", "StretchBlt");
        apply_return_func("Gdi32.dll", "SetPixel");
    }

    if (g_cfgDisableWindow) {
        fprintf(stderr, "[LOS] JNI_OnLoad: disabling Window functions...\n");
        apply_return_func("User32.dll", "EnableWindow");
        apply_return_func("User32.dll", "FillRect");
        apply_return_func("User32.dll", "SetWindowLongPtrW");
        apply_return_func("User32.dll", "SetWindowLongPtrA");
        g_disableWindowEnabled = true;
    }

    // 在任何 LOS 类被 Java 端加载前扫描 mods/*.jar 并缓存原版字节码。
    // 配合 ensureLosInit() 调整顺序（DLL 在 preloadCriticalClasses 之前加载），
    // 确保所有 LOS 类的首次 ClassFileLoadHook 都能命中缓存。
    {
        JNIEnv* env = nullptr;
        if (vm->GetEnv((void**)&env, JNI_VERSION_1_6) == JNI_OK && env) {
            int n = scan_mods_for_los_jar_and_cache(env);
            LOS_VERBOSE("[LOS] JNI_OnLoad: jar-scan cached %d classes\n", n);
        } else {
            fprintf(stderr, "[LOS] JNI_OnLoad: GetEnv(JNI) failed, jar-scan skipped\n");
            g_jar_scan_done = true;
            g_jar_scan_succeeded = false;
        }
    }

    start_jsni_poller();
    guard_core_start();  // GuardCore 自愈守护 watchdog

    LOS_VERBOSE("[LOS] JNI_OnLoad done\n");
    return JNI_VERSION_1_6;
}

// ==================== JNI 导出函数（Java 层调用）====================

// ============================================================================
//  Instrumentation 守卫 — 字节码注入引擎
// ============================================================================

// 常量池标签
#define CONSTANT_Utf8               1
#define CONSTANT_Class              7
#define CONSTANT_NameAndType       12
#define CONSTANT_Methodref         10
#define CONSTANT_InterfaceMethodref 11

// Java 类文件 u2（16-bit big-endian）读写
typedef unsigned short u2;
typedef unsigned int   u4;
typedef unsigned char  u1;

static u2 read_u2(const u1* data, int offset) {
    return ((u2)data[offset] << 8) | (u2)data[offset + 1];
}

static u4 read_u4(const u1* data, int offset) {
    return ((u4)data[offset] << 24) | ((u4)data[offset + 1] << 16)
         | ((u4)data[offset + 2] << 8) | (u4)data[offset + 3];
}

static void write_u2(u1* data, int offset, u2 value) {
    data[offset]     = (u1)((value >> 8) & 0xFF);
    data[offset + 1] = (u1)(value & 0xFF);
}

static void write_u4(u1* data, int offset, u4 value) {
    data[offset]     = (u1)((value >> 24) & 0xFF);
    data[offset + 1] = (u1)((value >> 16) & 0xFF);
    data[offset + 2] = (u1)((value >> 8) & 0xFF);
    data[offset + 3] = (u1)(value & 0xFF);
}

/**
 * 扫描常量池，定位指定 NameAndType 对应的 Methodref 索引。
 * 返回 CP 中的 Methodref 索引（1-based），找不到返回 0。
 */
static u2 find_methodref_cp_index(const u1* classData, int cpStart, int cpCount,
                                   const char* className, const char* methodName, const char* desc) {
    for (int i = 1; i < cpCount; i++) {
        int offset = cpStart;
        for (int j = 1; j < i; j++) {
            u1 tag = classData[offset];
            offset++;
            switch (tag) {
                case CONSTANT_Utf8: {
                    u2 len = read_u2(classData, offset);
                    offset += 2 + len;
                    break;
                }
                case CONSTANT_Class:
                case 8:  // CONSTANT_String
                case 16: // CONSTANT_MethodType
                case 19: // CONSTANT_Module
                case 20: // CONSTANT_Package
                    offset += 2;
                    break;
                case CONSTANT_NameAndType:
                case CONSTANT_Methodref:
                case CONSTANT_InterfaceMethodref:
                case 9:  // CONSTANT_Fieldref
                case 18: // CONSTANT_InvokeDynamic (u2 + u2)
                    offset += 4;
                    break;
                case 15: // CONSTANT_MethodHandle
                    offset += 3;
                    break;
                case 3:  // CONSTANT_Integer
                case 4:  // CONSTANT_Float
                    offset += 4;
                    break;
                case 5:  // CONSTANT_Long
                case 6:  // CONSTANT_Double
                    offset += 8;
                    j++; // 占两个 CP slot
                    break;
                default: break;
            }
        }

        u1 tag = classData[offset];
        if (tag == CONSTANT_Methodref || tag == CONSTANT_InterfaceMethodref) {
            u2 classIndex = read_u2(classData, offset + 1);
            u2 natIndex   = read_u2(classData, offset + 3);

            // 解析 class_index → CONSTANT_Class → name_index → CONSTANT_Utf8
            int classOffset = cpStart;
            for (int k = 1; k < classIndex; k++) {
                u1 t = classData[classOffset];
                classOffset++;
                switch (t) {
                    case CONSTANT_Utf8: { u2 l = read_u2(classData, classOffset); classOffset += 2 + l; break; }
                    case CONSTANT_Class: case 8: case 16: case 19: case 20: classOffset += 2; break;
                    case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
                    case 9: case 18: classOffset += 4; break;
                    case 15: classOffset += 3; break;
                    case 3: case 4: classOffset += 4; break;
                    case 5: case 6: classOffset += 8; k++; break;
                    default: break;
                }
            }
            u1 t = classData[classOffset];
            if (t != CONSTANT_Class) continue;
            u2 nameIndex = read_u2(classData, classOffset + 1);

            // 解析 name_index → CONSTANT_Utf8
            int utfOffset = cpStart;
            for (int k = 1; k < nameIndex; k++) {
                u1 tu = classData[utfOffset];
                utfOffset++;
                switch (tu) {
                    case CONSTANT_Utf8: { u2 l = read_u2(classData, utfOffset); utfOffset += 2 + l; break; }
                    case CONSTANT_Class: case 8: case 16: case 19: case 20: utfOffset += 2; break;
                    case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
                    case 9: case 18: utfOffset += 4; break;
                    case 15: utfOffset += 3; break;
                    case 3: case 4: utfOffset += 4; break;
                    case 5: case 6: utfOffset += 8; k++; break;
                    default: break;
                }
            }
            if (classData[utfOffset] != CONSTANT_Utf8) continue;
            u2 utfLen = read_u2(classData, utfOffset + 1);
            const char* cpClassName = (const char*)(classData + utfOffset + 3);

            if ((int)std::strlen(className) != utfLen || std::strncmp(cpClassName, className, utfLen) != 0)
                continue;

            // 解析 nat_index → CONSTANT_NameAndType → name + descriptor
            int natOffset = cpStart;
            for (int k = 1; k < natIndex; k++) {
                u1 tn = classData[natOffset];
                natOffset++;
                switch (tn) {
                    case CONSTANT_Utf8: { u2 l = read_u2(classData, natOffset); natOffset += 2 + l; break; }
                    case CONSTANT_Class: case 8: case 16: case 19: case 20: natOffset += 2; break;
                    case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
                    case 9: case 18: natOffset += 4; break;
                    case 15: natOffset += 3; break;
                    case 3: case 4: natOffset += 4; break;
                    case 5: case 6: natOffset += 8; k++; break;
                    default: break;
                }
            }
            if (classData[natOffset] != CONSTANT_NameAndType) continue;
            u2 nameNatIdx = read_u2(classData, natOffset + 1);
            u2 descNatIdx = read_u2(classData, natOffset + 3);

            // Resolve name
            int nOff = cpStart;
            for (int k = 1; k < nameNatIdx; k++) {
                u1 tn = classData[nOff]; nOff++;
                switch (tn) {
                    case CONSTANT_Utf8: { u2 l = read_u2(classData, nOff); nOff += 2 + l; break; }
                    case CONSTANT_Class: case 8: case 16: case 19: case 20: nOff += 2; break;
                    case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
                    case 9: case 18: nOff += 4; break;
                    case 15: nOff += 3; break;
                    case 3: case 4: nOff += 4; break;
                    case 5: case 6: nOff += 8; k++; break;
                    default: break;
                }
            }
            if (classData[nOff] != CONSTANT_Utf8) continue;
            u2 methodNameLen = read_u2(classData, nOff + 1);
            const char* cpMethodName = (const char*)(classData + nOff + 3);

            // Resolve descriptor
            int dOff = cpStart;
            for (int k = 1; k < descNatIdx; k++) {
                u1 td = classData[dOff]; dOff++;
                switch (td) {
                    case CONSTANT_Utf8: { u2 l = read_u2(classData, dOff); dOff += 2 + l; break; }
                    case CONSTANT_Class: case 8: case 16: case 19: case 20: dOff += 2; break;
                    case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
                    case 9: case 18: dOff += 4; break;
                    case 15: dOff += 3; break;
                    case 3: case 4: dOff += 4; break;
                    case 5: case 6: dOff += 8; k++; break;
                    default: break;
                }
            }
            if (classData[dOff] != CONSTANT_Utf8) continue;
            u2 descLen = read_u2(classData, dOff + 1);
            const char* cpDesc = (const char*)(classData + dOff + 3);

            if ((int)std::strlen(methodName) == methodNameLen
                && std::strncmp(cpMethodName, methodName, methodNameLen) == 0
                && (int)std::strlen(desc) == descLen
                && std::strncmp(cpDesc, desc, descLen) == 0) {
                return (u2)i; // 1-based CP index
            }
        }
    }
    return 0;
}

/**
 * 在常量池中查找与给定 UTF8 字符串匹配的 Utf8 entry 索引。
 * 返回 1-based CP 索引，找不到返回 0。
 */
static u2 find_utf8_cp_index(const u1* classData, int cpStart, int cpCount, const char* str, int strLen) {
    int offset = cpStart;
    for (int i = 1; i < cpCount; i++) {
        u1 tag = classData[offset];
        offset++;
        if (tag == CONSTANT_Utf8) {
            u2 len = read_u2(classData, offset);
            if (len == strLen && std::strncmp((const char*)(classData + offset + 2), str, strLen) == 0) {
                return (u2)i;
            }
            offset += 2 + len;
        } else {
            switch (tag) {
                case CONSTANT_Class: case 8: case 16: case 19: case 20:
                    offset += 2; break;
                case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
                case 9: case 18:
                    offset += 4; break;
                case 15: offset += 3; break;
                case 3: case 4: offset += 4; break;
                case 5: case 6: offset += 8; i++; break;
                default: break;
            }
        }
    }
    return 0;
}

/**
 * 计算常量池的总字节大小（从 cpStart 到 cpCount-1）。
 */
static int cp_byte_size(const u1* classData, int cpStart, int cpCount) {
    int offset = cpStart;
    for (int i = 1; i < cpCount; i++) {
        u1 tag = classData[offset];
        offset++;
        switch (tag) {
            case CONSTANT_Utf8: {
                u2 len = read_u2(classData, offset);
                offset += 2 + len;
                break;
            }
            case CONSTANT_Class: case 8: case 16: case 19: case 20:
                offset += 2; break;
            case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
            case 9: case 18:
                offset += 4; break;
            case 15: offset += 3; break;
            case 3: case 4: offset += 4; break;
            case 5: case 6: offset += 8; break;
            default: break;
        }
    }
    return offset - cpStart;
}

/**
 * 获取 this_class 指向的 CONSTANT_Utf8 类名字符串。
 */
static const char* get_this_class_name(const u1* classData, int cpStart, int cpCount) {
    int offset = cpStart;
    for (int i = 1; i < cpCount; i++) {
        u1 tag = classData[offset];
        offset++;
        switch (tag) {
            case CONSTANT_Utf8: { u2 len = read_u2(classData, offset); offset += 2 + len; break; }
            case CONSTANT_Class: case 8: case 16: case 19: case 20: offset += 2; break;
            case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
            case 9: case 18: offset += 4; break;
            case 15: offset += 3; break;
            case 3: case 4: offset += 4; break;
            case 5: case 6: offset += 8; i++; break;
            default: break;
        }
    }
    // offset now points to access_flags
    // this_class is at offset + 2
    u2 thisClass = read_u2(classData, offset + 2);

    // Resolve this_class → CONSTANT_Class → name_index → CONSTANT_Utf8
    int cOff = cpStart;
    for (int i = 1; i < thisClass; i++) {
        u1 t = classData[cOff]; cOff++;
        switch (t) {
            case CONSTANT_Utf8: { u2 l = read_u2(classData, cOff); cOff += 2 + l; break; }
            case CONSTANT_Class: case 8: case 16: case 19: case 20: cOff += 2; break;
            case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
            case 9: case 18: cOff += 4; break;
            case 15: cOff += 3; break;
            case 3: case 4: cOff += 4; break;
            case 5: case 6: cOff += 8; i++; break;
            default: break;
        }
    }
    if (classData[cOff] != CONSTANT_Class) return nullptr;
    u2 nameIdx = read_u2(classData, cOff + 1);

    int uOff = cpStart;
    for (int i = 1; i < nameIdx; i++) {
        u1 t = classData[uOff]; uOff++;
        switch (t) {
            case CONSTANT_Utf8: { u2 l = read_u2(classData, uOff); uOff += 2 + l; break; }
            case CONSTANT_Class: case 8: case 16: case 19: case 20: uOff += 2; break;
            case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
            case 9: case 18: uOff += 4; break;
            case 15: uOff += 3; break;
            case 3: case 4: uOff += 4; break;
            case 5: case 6: uOff += 8; i++; break;
            default: break;
        }
    }
    if (classData[uOff] != CONSTANT_Utf8) return nullptr;
    return (const char*)(classData + uOff + 3); // points to the bytes after u2 length
}

/**
 * 转换 InstrumentationImpl 字节码，在 addTransformer 方法入口注入守卫检查。
 *
 * 注入的字节码（14 字节）：
 *   aload_1                          ; 2B
 *   invokevirtual Object.getClass()  ; B6 idx_getClass
 *   invokevirtual Class.getName()    ; B6 idx_getName
 *   invokestatic  $$los_check()      ; B8 idx_check
 *   ifne +4                          ; 9A 00 04
 *   return                           ; B1
 *
 * 新增常量池条目：
 *   CONSTANT_Utf8: "$$los_check"
 *   CONSTANT_Utf8: "(Ljava/lang/String;)Z"
 *   CONSTANT_NameAndType: (name=$$los_check, desc=(Ljava/lang/String;)Z)
 *   CONSTANT_Methodref: (class=this_class, nat=NameAndType)
 */
static unsigned char* transform_instrumentation_impl(
    const unsigned char* classData, jint classDataLen, jint* newLen)
{
    // ---- 解析 class file header ----
    int pos = 0;
    /* u4 magic */        pos += 4;
    /* u2 minor */        pos += 2;
    /* u2 major */        pos += 2;
    u2 cpCount = read_u2(classData, pos); pos += 2;
    int cpStart = pos;

    // ---- 查找 Object.getClass()Ljava/lang/Class; Methodref ----
    u2 idx_getClass = find_methodref_cp_index(classData, cpStart, cpCount,
        "java/lang/Object", "getClass", "()Ljava/lang/Class;");
    if (idx_getClass == 0) {
        // Fallback: Object.getClass not found in CP, cannot transform
        return nullptr;
    }

    // ---- 查找 Class.getName()Ljava/lang/String; Methodref ----
    u2 idx_getName = find_methodref_cp_index(classData, cpStart, cpCount,
        "java/lang/Class", "getName", "()Ljava/lang/String;");
    if (idx_getName == 0) {
        return nullptr;
    }

    // ---- 获取 this_class 的类名 ----
    const char* thisClassName = get_this_class_name(classData, cpStart, cpCount);
    if (thisClassName == nullptr) return nullptr;

    // ---- 构建新的常量池条目 ----
    // Entry 1 (new): CONSTANT_Utf8 "$$los_check" (11 bytes)
    const char* checkName = "$$los_check";
    int checkNameLen = (int)std::strlen(checkName); // 11
    int utf1Size = 1 + 2 + checkNameLen; // tag + u2 length + bytes = 14

    // Entry 2 (new): CONSTANT_Utf8 "(Ljava/lang/String;)Z" (21 bytes)
    const char* checkDesc = "(Ljava/lang/String;)Z";
    int checkDescLen = (int)std::strlen(checkDesc); // 21
    int utf2Size = 1 + 2 + checkDescLen; // 24

    // Entry 3 (new): CONSTANT_NameAndType (nameIndex=cpCount+0, descIndex=cpCount+1)
    int natSize = 1 + 2 + 2; // 5

    // Entry 4 (new): CONSTANT_Methodref (classIndex=this_class, natIndex=cpCount+2)
    // Need to find this_class CP index
    // this_class is at offset cpStart + cpByteSize
    int afterCpOffset = cpStart + cp_byte_size(classData, cpStart, cpCount);
    u2 thisClassIdx = read_u2(classData, afterCpOffset + 2); // access_flags(u2) + this_class(u2)
    int mrefSize = 1 + 2 + 2; // 5

    u2 newCpCount = cpCount + 4; // 4 new entries
    int newCpBytes = cp_byte_size(classData, cpStart, cpCount) + utf1Size + utf2Size + natSize + mrefSize;

    // idx_check = original cpCount (1-based index of first new entry + 3 = 4th new entry)
    u2 idx_check = cpCount + 3; // the CONSTANT_Methodref entry

    // ---- 构建新的类字节码 ----
    int oldCpBytes = cp_byte_size(classData, cpStart, cpCount);
    int beforeCpSize = cpStart; // magic + minor + major + cpCount
    int afterCpStart = cpStart + oldCpBytes;
    int afterCpSize = classDataLen - afterCpStart;

    // 计算总新大小（需要为每个 addTransformer 方法增加 14 字节）
    // 先扫描方法数量
    u2 accessFlags = read_u2(classData, afterCpStart);
    u2 thisClass  = read_u2(classData, afterCpStart + 2);
    u2 superClass = read_u2(classData, afterCpStart + 4);
    u2 ifaceCount = read_u2(classData, afterCpStart + 6);

    int methodsPos = afterCpStart + 8 + ifaceCount * 2; // skip interfaces

    // skip fields
    u2 fieldsCount = read_u2(classData, methodsPos);
    methodsPos += 2;
    for (int i = 0; i < fieldsCount; i++) {
        /* u2 access */ methodsPos += 2;
        /* u2 name   */ methodsPos += 2;
        /* u2 desc   */ methodsPos += 2;
        u2 attrCount = read_u2(classData, methodsPos); methodsPos += 2;
        for (int j = 0; j < attrCount; j++) {
            /* u2 name_idx */ methodsPos += 2;
            u4 attrLen = read_u4(classData, methodsPos); methodsPos += 4;
            methodsPos += attrLen;
        }
    }

    u2 methodsCount = read_u2(classData, methodsPos);
    methodsPos += 2;

    // 扫描方法，查找 addTransformer
    int injectCount = 0;
    struct MethodInfo { int codeAttrOffset; int codeOffset; int codeLen; int codeAttrLen; int maxStack; } methods[8];
    int methodCount = 0;

    for (int i = 0; i < methodsCount && methodCount < 8; i++) {
        int mStart = methodsPos;
        /* u2 access */ methodsPos += 2;
        u2 nameIdx  = read_u2(classData, methodsPos); methodsPos += 2;
        u2 descIdx  = read_u2(classData, methodsPos); methodsPos += 2;

        // 解析方法名
        const char* methodName = nullptr;
        int uOff = cpStart;
        for (int k = 1; k < nameIdx; k++) {
            u1 t = classData[uOff]; uOff++;
            switch (t) {
                case CONSTANT_Utf8: { u2 l = read_u2(classData, uOff); uOff += 2 + l; break; }
                case CONSTANT_Class: case 8: case 16: case 19: case 20: uOff += 2; break;
                case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
                case 9: case 18: uOff += 4; break;
                case 15: uOff += 3; break;
                case 3: case 4: uOff += 4; break;
                case 5: case 6: uOff += 8; k++; break;
                default: break;
            }
        }
        if (classData[uOff] == CONSTANT_Utf8) {
            u2 nameLen = read_u2(classData, uOff + 1);
            methodName = (const char*)(classData + uOff + 3);
            if (nameLen != 14 || std::strncmp(methodName, "addTransformer", 14) != 0) {
                methodName = nullptr;
            }
        }

        u2 attrCount = read_u2(classData, methodsPos); methodsPos += 2;
        for (int j = 0; j < attrCount; j++) {
            u2 attrNameIdx = read_u2(classData, methodsPos); methodsPos += 2;
            u4 attrLen     = read_u4(classData, methodsPos); methodsPos += 4;

            // 查找 "Code" 属性
             const char* attrName = nullptr;
             u2 anLen = 0;
             int aOff = cpStart;
            for (int k = 1; k < attrNameIdx; k++) {
                u1 t = classData[aOff]; aOff++;
                switch (t) {
                    case CONSTANT_Utf8: { u2 l = read_u2(classData, aOff); aOff += 2 + l; break; }
                    case CONSTANT_Class: case 8: case 16: case 19: case 20: aOff += 2; break;
                    case CONSTANT_NameAndType: case CONSTANT_Methodref: case CONSTANT_InterfaceMethodref:
                    case 9: case 18: aOff += 4; break;
                    case 15: aOff += 3; break;
                    case 3: case 4: aOff += 4; break;
                    case 5: case 6: aOff += 8; k++; break;
                    default: break;
                }
            }
            if (classData[aOff] == CONSTANT_Utf8) {
                 anLen = read_u2(classData, aOff + 1);
                 attrName = (const char*)(classData + aOff + 3);
            }

            if (attrName != nullptr && anLen == 4 && std::strncmp(attrName, "Code", 4) == 0 && methodName != nullptr) {
                // Found addTransformer's Code attribute
                int codeAttrStart = methodsPos;
                u2 maxStack  = read_u2(classData, codeAttrStart);
                u2 maxLocals = read_u2(classData, codeAttrStart + 2);
                u4 codeLen   = read_u4(classData, codeAttrStart + 4);
                int codeStart = codeAttrStart + 8;

                methods[methodCount].codeAttrOffset = codeAttrStart;
                methods[methodCount].codeOffset = codeStart;
                methods[methodCount].codeLen = (int)codeLen;
                methods[methodCount].codeAttrLen = (int)attrLen;
                methods[methodCount].maxStack = (int)maxStack;
                methodCount++;
            }

            methodsPos += attrLen;
        }
    }

    if (methodCount == 0) {
        return nullptr; // No addTransformer method found, no transformation needed
    }

    // ---- 计算新类文件的总大小 ----
    int injected = 14; // bytes per injection
    int totalNewSize = beforeCpSize + newCpBytes + afterCpSize + methodCount * injected;

    // ---- 分配新缓冲区并构建 ----
    u1* newData = (u1*)malloc(totalNewSize);
    if (!newData) return nullptr;
    std::memset(newData, 0, totalNewSize);

    int wp = 0;

    // 1) 复制 magic + minor + major
    std::memcpy(newData + wp, classData, beforeCpSize - 2);
    wp += beforeCpSize - 2;

    // 2) 写入新的 constant_pool_count
    write_u2(newData, wp, newCpCount);
    wp += 2;

    // 3) 复制原有常量池
    std::memcpy(newData + wp, classData + cpStart, oldCpBytes);
    wp += oldCpBytes;

    // 4) 添加新的常量池条目
    // Entry 1: CONSTANT_Utf8 "$$los_check"
    newData[wp] = CONSTANT_Utf8; wp++;
    write_u2(newData, wp, checkNameLen); wp += 2;
    std::memcpy(newData + wp, checkName, checkNameLen); wp += checkNameLen;

    // Entry 2: CONSTANT_Utf8 "(Ljava/lang/String;)Z"
    newData[wp] = CONSTANT_Utf8; wp++;
    write_u2(newData, wp, checkDescLen); wp += 2;
    std::memcpy(newData + wp, checkDesc, checkDescLen); wp += checkDescLen;

    // Entry 3: CONSTANT_NameAndType (nameIndex=cpCount, descIndex=cpCount+1)
    newData[wp] = CONSTANT_NameAndType; wp++;
    write_u2(newData, wp, cpCount); wp += 2;       // nameIndex → first new UTF8
    write_u2(newData, wp, cpCount + 1); wp += 2;    // descIndex → second new UTF8

    // Entry 4: CONSTANT_Methodref (classIndex=thisClassIdx, natIndex=cpCount+2)
    newData[wp] = CONSTANT_Methodref; wp++;
    write_u2(newData, wp, thisClassIdx); wp += 2;   // classIndex → InstrumentationImpl
    write_u2(newData, wp, cpCount + 2); wp += 2;    // natIndex → NameAndType

    // 5) 复制 after-cp 部分（access_flags 开始），调整偏移
    int afterCpData = afterCpStart;
    int remaining = classDataLen - afterCpData;

    // 计算 afterCpData 中需要偏移调整的区域
    // 遍历 afterCpData: access_flags..methods..attributes
    // 对于每个 Code 属性，我们需要扩展其 code 数组
    int srcPos = afterCpData;
    int srcEnd = classDataLen;

    // Copy access_flags → this_class → super_class → interfaces_count → interfaces[]
    std::memcpy(newData + wp, classData + srcPos, 8 + ifaceCount * 2);
    wp += 8 + ifaceCount * 2;
    srcPos += 8 + ifaceCount * 2;

    // Copy fields (no changes)
    for (int i = 0; i < fieldsCount; i++) {
        /* u2 access */ u2 fa = read_u2(classData, srcPos);
        write_u2(newData, wp, fa); wp += 2; srcPos += 2;
        /* u2 name   */ u2 fn = read_u2(classData, srcPos);
        write_u2(newData, wp, fn); wp += 2; srcPos += 2;
        /* u2 desc   */ u2 fd = read_u2(classData, srcPos);
        write_u2(newData, wp, fd); wp += 2; srcPos += 2;
        u2 fc = read_u2(classData, srcPos);
        write_u2(newData, wp, fc); wp += 2; srcPos += 2;
        for (int j = 0; j < fc; j++) {
            u2 an = read_u2(classData, srcPos); write_u2(newData, wp, an); wp += 2; srcPos += 2;
            u4 al = read_u4(classData, srcPos); write_u4(newData, wp, al); wp += 4; srcPos += 4;
            std::memcpy(newData + wp, classData + srcPos, al);
            wp += al; srcPos += al;
        }
    }

    // Copy methods_count
    write_u2(newData, wp, methodsCount); wp += 2; srcPos += 2;

    // Copy methods with injection
    int methodIdx = 0;
    for (int i = 0; i < methodsCount; i++) {
        u2 mAccess = read_u2(classData, srcPos); write_u2(newData, wp, mAccess); wp += 2; srcPos += 2;
        u2 mName   = read_u2(classData, srcPos); write_u2(newData, wp, mName);   wp += 2; srcPos += 2;
        u2 mDesc   = read_u2(classData, srcPos); write_u2(newData, wp, mDesc);   wp += 2; srcPos += 2;
        u2 mAttrCount = read_u2(classData, srcPos);
        write_u2(newData, wp, mAttrCount); wp += 2; srcPos += 2;

        for (int j = 0; j < mAttrCount; j++) {
            u2 attrNameIdx = read_u2(classData, srcPos);
            u4 attrLen     = read_u4(classData, srcPos + 2);

            // Check if this is a Code attribute that needs injection
            bool needsInject = false;
            for (int k = 0; k < methodCount; k++) {
                if (methods[k].codeAttrOffset == srcPos) {
                    needsInject = true;
                    break;
                }
            }

            if (needsInject) {
                // Copy attribute name index
                write_u2(newData, wp, attrNameIdx); wp += 2;
                // Write new attribute length (original + 14 injected bytes)
                u4 newAttrLen = attrLen + injected;
                write_u4(newData, wp, newAttrLen); wp += 4;

                // Copy max_stack (ensure >= 2)
                u2 ms = read_u2(classData, srcPos + 6);
                if (ms < 2) ms = 2;
                write_u2(newData, wp, ms); wp += 2;

                // Copy max_locals unchanged
                u2 ml = read_u2(classData, srcPos + 8);
                write_u2(newData, wp, ml); wp += 2;

                // Write new code_length (original + 14)
                u4 oldCodeLen = read_u4(classData, srcPos + 10);
                u4 newCodeLen = oldCodeLen + injected;
                write_u4(newData, wp, newCodeLen); wp += 4;

                // ---- 写入注入的字节码 ----
                int injPos = wp;
                newData[wp++] = 0x2B; // aload_1
                newData[wp++] = 0xB6; // invokevirtual
                write_u2(newData, wp, idx_getClass); wp += 2;
                newData[wp++] = 0xB6; // invokevirtual
                write_u2(newData, wp, idx_getName); wp += 2;
                newData[wp++] = 0xB8; // invokestatic
                write_u2(newData, wp, idx_check); wp += 2;
                newData[wp++] = 0x9A; // ifne
                newData[wp++] = 0x00; // offset high
                newData[wp++] = 0x04; // offset low (skip 4 bytes: return)
                newData[wp++] = 0xB1; // return

                // ---- 复制原始字节码 ----
                int codeStart = srcPos + 8; // skip max_stack(2) + max_locals(2) + code_length(4)
                std::memcpy(newData + wp, classData + codeStart, oldCodeLen);
                wp += oldCodeLen;

                // ---- 复制 Exception table 和子属性（跳过 StackMapTable）----
                int afterCode = codeStart + oldCodeLen;
                u2 excTableLen = read_u2(classData, afterCode);
                write_u2(newData, wp, excTableLen); wp += 2;
                int excBytes = excTableLen * 8; // 4 entries * 2 bytes each = 8 per handler
                std::memcpy(newData + wp, classData + afterCode + 2, excBytes);
                wp += excBytes;

                int subAttrPos = afterCode + 2 + excBytes;
                u2 subAttrCount = read_u2(classData, subAttrPos);
                // Strip StackMapTable - write 0 sub-attributes (JVM will re-verify)
                write_u2(newData, wp, 0); wp += 2;
            } else {
                // Copy attribute unchanged
                std::memcpy(newData + wp, classData + srcPos, 6 + attrLen);
                wp += 6 + attrLen;
            }
            srcPos += 6 + attrLen;
        }
    }

    // Copy remaining class attributes
    while (srcPos < srcEnd) {
        newData[wp++] = classData[srcPos++];
    }

    *newLen = totalNewSize;
    return newData;
}

// ============================================================================
//  Instrumentation 守卫 — 原生检查函数
// ============================================================================

/**
 * 检查类名是否属于信任包。
 * 由注入的字节码通过 invokestatic 调用。
 */
static bool is_transformer_trusted(const char* className) {
    if (!className || !g_trustedPackages) return false;

    for (int i = 0; i < g_trustedPackageCount; i++) {
        const char* prefix = g_trustedPackages[i];
        if (prefix && std::strncmp(className, prefix, std::strlen(prefix)) == 0) {
            return true;
        }
    }
    return false;
}

// ============================================================================
//  反反射 / 反 Unsafe — 调用栈白名单检查
// ============================================================================

/**
 * 检查类名是否在反射/Unsafe 白名单中。
 */
static bool is_reflect_caller_trusted(const char* className) {
    if (!className) return false;
    for (int i = 0; i < g_reflectWhitelistCount; i++) {
        const char* prefix = g_reflectWhitelist[i];
        if (prefix && std::strncmp(className, prefix, std::strlen(prefix)) == 0) {
            return true;
        }
    }
    return false;
}

/**
 * 检查当前调用栈是否可信。
 * 遍历调用栈，跳过 JDK 反射和 Unsafe 内部帧（java.lang.reflect, sun.misc.Unsafe, sun.reflect），
 * 找到第一个业务帧，检查其类名是否在白名单中。
 *
 * @param skipFrames 额外跳过的帧数（调用者自身 + Unsafe 替换函数 + JNI 帧）
 * @return true=可信（放行），false=不可信（拦截）
 */
static bool check_reflect_caller_trusted(JNIEnv* env, int skipFrames) {
    if (!g_antiReflectEnabled && !g_antiUnsafeEnabled && !g_antiMethodHandleEnabled) return true;
    if (!env) return true;

    // 通过 Thread.currentThread().getStackTrace() 获取调用栈
    jclass threadClass = env->FindClass("java/lang/Thread");
    if (!threadClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return true; // 无法检查，放行
    }

    jmethodID currentThread = env->GetStaticMethodID(threadClass, "currentThread", "()Ljava/lang/Thread;");
    if (!currentThread) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(threadClass);
        return true;
    }
    jobject thread = env->CallStaticObjectMethod(threadClass, currentThread);
    if (!thread || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(threadClass);
        return true;
    }

    jmethodID getStackTrace = env->GetMethodID(threadClass, "getStackTrace", "()[Ljava/lang/StackTraceElement;");
    if (!getStackTrace) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(threadClass);
        env->DeleteLocalRef(thread);
        return true;
    }
    jobjectArray stackTrace = (jobjectArray) env->CallObjectMethod(thread, getStackTrace);
    if (!stackTrace || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(threadClass);
        env->DeleteLocalRef(thread);
        return true;
    }

    jclass steClass = env->FindClass("java/lang/StackTraceElement");
    if (!steClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(threadClass);
        env->DeleteLocalRef(thread);
        env->DeleteLocalRef(stackTrace);
        return true;
    }
    jmethodID getClassName = env->GetMethodID(steClass, "getClassName", "()Ljava/lang/String;");
    if (!getClassName) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(threadClass);
        env->DeleteLocalRef(thread);
        env->DeleteLocalRef(stackTrace);
        env->DeleteLocalRef(steClass);
        return true;
    }

    jsize stackLen = env->GetArrayLength(stackTrace);
    bool trusted = true;
    int skipped = 0;

    // 跳过前几帧：getStackTrace + Unsafe 替换函数 + JNI 桥接 + 调用者指定的 skipFrames
    // 通常：[0]=getStackTrace, [1]=Unsafe.getObject(替换后), [2]=调用者
    // 但 Unsafe 的 native 方法是直接调用的，Java 栈可能只有 [0]=getStackTrace, [1]=调用者
    // 所以从 skipFrames+1 开始扫描（+1 跳过 getStackTrace 自身）
    int startIdx = skipFrames + 1;

    for (jsize i = startIdx; i < stackLen; i++) {
        jobject frame = env->GetObjectArrayElement(stackTrace, i);
        if (!frame) continue;
        jstring classNameObj = (jstring) env->CallObjectMethod(frame, getClassName);
        if (classNameObj) {
            const char* cname = env->GetStringUTFChars(classNameObj, nullptr);
            if (cname) {
                // 跳过 JDK 反射/Unsafe/MethodHandle 内部帧
                // （java.lang.invoke.* 命中反射白名单的 "java." 前缀，若不清除会让
                //   MethodHandleNatives hook 一律放行，拦不到任何东西）
                if (std::strncmp(cname, "java.lang.reflect.", 18) == 0
                    || std::strncmp(cname, "sun.reflect.", 12) == 0
                    || std::strncmp(cname, "sun.misc.Unsafe", 15) == 0
                    || std::strncmp(cname, "jdk.internal.reflect.", 21) == 0
                    || std::strncmp(cname, "java.lang.invoke.", 17) == 0) {
                    skipped++;
                    env->ReleaseStringUTFChars(classNameObj, cname);
                    env->DeleteLocalRef(classNameObj);
                    env->DeleteLocalRef(frame);
                    continue;
                }
                // 第一个业务帧 — 检查是否在白名单
                trusted = is_reflect_caller_trusted(cname);
                static volatile LONG s_blockedReflectCount = 0;
                if (!trusted) {
                    InterlockedIncrement(&s_blockedReflectCount);
                    if ((s_blockedReflectCount % 50) == 1) {
                        fprintf(stderr, "[LOS] AntiReflect/Unsafe: blocked caller %s (blocked=%ld)\n",
                                cname, s_blockedReflectCount);
                    }
                }
                env->ReleaseStringUTFChars(classNameObj, cname);
                env->DeleteLocalRef(classNameObj);
                env->DeleteLocalRef(frame);
                break;
            }
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(frame);
    }

    env->DeleteLocalRef(threadClass);
    env->DeleteLocalRef(thread);
    env->DeleteLocalRef(stackTrace);
    env->DeleteLocalRef(steClass);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return trusted;
}

/**
 * 注入到 Field/Method 的 native 方法：
 * private static native boolean $$los_check_reflect();
 *
 * 由注入的字节码调用，检查反射调用者是否可信。
 * 不需要参数 — 直接检查调用栈。
 */
static jboolean JNICALL reflect_impl_$$los_check_reflect(JNIEnv* env, jclass cls) {
    // skipFrames=1（跳过 $$los_check_reflect 自身 + Field.get 等）
    return check_reflect_caller_trusted(env, 1) ? JNI_TRUE : JNI_FALSE;
}

/**
 * 注入到 InstrumentationImpl 的 native 方法：
 * private static native boolean $$los_check(String className);
 *
 * 由 addTransformer 入口的注入字节码调用，检查 ClassFileTransformer 是否合法。
 */
static jboolean JNICALL instr_impl_$$los_check(JNIEnv* env, jclass cls, jstring className) {
    if (!className) return JNI_FALSE;

    const char* cname = env->GetStringUTFChars(className, nullptr);
    if (!cname) return JNI_FALSE;

    bool trusted = is_transformer_trusted(cname);
    env->ReleaseStringUTFChars(className, cname);
    return trusted ? JNI_TRUE : JNI_FALSE;
}

/**
 * 使用 RegisterNatives 将 $$los_check 注册到 InstrumentationImpl。
 */
static bool register_instr_guard_natives(JNIEnv* env) {
    jclass instrImplClass = env->FindClass("sun/instrument/InstrumentationImpl");
    if (!instrImplClass) {
        return false;
    }

    JNINativeMethod method = {
        (char*)"$$los_check",
        (char*)"(Ljava/lang/String;)Z",
        (void*)instr_impl_$$los_check
    };

    jint result = env->RegisterNatives(instrImplClass, &method, 1);
    if (result != JNI_OK) {
        // $$los_check 方法不存在（schema-preserving 内联注入不再添加该方法）——
        // RegisterNatives 会挂起 NoSuchMethodError，必须清掉，否则泄漏到 Java 调用方
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        return false;
    }
    return true;
}

/**
 * ASM 路径：预缓存 TransformService 类和方法 → RetransformClasses 触发 classFileLoadHook →
 * 在回调中通过 Java ASM 转换（按方法名匹配，不依赖常量池索引）。
 *
 * 替代 native 层 transform_instrumentation_impl 的硬编码常量池匹配（pig2mod 改字节码结构就失效）。
 *
 * 流程：
 *   1. 预缓存 TransformService 类（全局引用）和 transformInstrumentationImplASM 方法 ID
 *   2. 调用 RetransformClasses 触发 ClassFileLoadHook
 *   3. classFileLoadHook 回调中，优先用 Java ASM 转换 InstrumentationImpl 字节码
 *   4. 如果 ASM 转换成功，g_instrBytecodeInjected 被设为 true
 *   5. 注册 $$los_check native 方法
 */
static bool tryASMInstrumentationGuard(JNIEnv* env, jclass instrImplClass) {
    if (!g_jvmti) {
        fprintf(stderr, "[LOS] ASM path: g_jvmti not available\n");
        return false;
    }

    // 1. 预缓存 TransformService 类和方法（全局引用，供 classFileLoadHook 回调使用）
    if (!g_transformServiceClass) {
        jclass tsClassLocal = env->FindClass("com/lx/loveofszh/service/TransformService");
        if (!tsClassLocal) {
            fprintf(stderr, "[LOS] ASM path: TransformService not found\n");
            return false;
        }
        g_transformServiceClass = (jclass)env->NewGlobalRef(tsClassLocal);
        env->DeleteLocalRef(tsClassLocal);
        g_transformAsmMethod = env->GetStaticMethodID(g_transformServiceClass,
                "transformInstrumentationImplASM", "([B)[B");
        if (!g_transformAsmMethod) {
            fprintf(stderr, "[LOS] ASM path: transformInstrumentationImplASM method not found\n");
            env->DeleteGlobalRef(g_transformServiceClass);
            g_transformServiceClass = nullptr;
            return false;
        }
        g_transformManagerAsmMethod = env->GetStaticMethodID(g_transformServiceClass,
                "transformTransformerManagerASM", "([B)[B");
        if (!g_transformManagerAsmMethod && env->ExceptionCheck()) env->ExceptionClear();
        // 反反射 ASM 方法（可选，不存在不报错）
        g_transformFieldAsmMethod = env->GetStaticMethodID(g_transformServiceClass,
                "transformFieldASM", "([B)[B");
        if (g_transformFieldAsmMethod) {
            fprintf(stderr, "[LOS] ASM path: transformFieldASM cached\n");
        }
        g_transformMethodAsmMethod = env->GetStaticMethodID(g_transformServiceClass,
                "transformMethodASM", "([B)[B");
        if (g_transformMethodAsmMethod) {
            fprintf(stderr, "[LOS] ASM path: transformMethodASM cached\n");
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        LOS_VERBOSE("[LOS] ASM path: TransformService cached, method=%p\n", (void*)g_transformAsmMethod);
    }

    // 2. 调用 RetransformClasses 触发 ClassFileLoadHook
    //    在回调中，ASM 路径优先，native 硬编码常量池匹配降级
    g_instrBytecodeInjected = false; // 重置，由 classFileLoadHook 设置
    g_asmTransformedBytes = nullptr;
    g_asmTransformedLen = 0;
    jvmtiError err = (g_orig_jvmti_RetransformClasses ? g_orig_jvmti_RetransformClasses(g_jvmti, 1, &instrImplClass) : g_jvmti->RetransformClasses(1, &instrImplClass));
    LOS_VERBOSE("[LOS] ASM path: RetransformClasses err=%d, g_instrBytecodeInjected=%d\n",
            (int)err, (int)g_instrBytecodeInjected);

    bool managerGuardInjected = false;
    jclass managerClass = env->FindClass("sun/instrument/TransformerManager");
    if (managerClass) {
        jvmtiError managerErr = (g_orig_jvmti_RetransformClasses
                ? g_orig_jvmti_RetransformClasses(g_jvmti, 1, &managerClass)
                : g_jvmti->RetransformClasses(1, &managerClass));
        if (managerErr != JVMTI_ERROR_NONE || g_cfgVerboseLog)
            fprintf(stderr, "[LOS] TransformerManager guard err=%d\n", (int)managerErr);
        managerGuardInjected = managerErr == JVMTI_ERROR_NONE;
        env->DeleteLocalRef(managerClass);
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }

    // 即使 RetransformClasses 返回错误（如 err=63 UNMODIFIABLE_CLASS），
    // 只要 ClassFileLoadHook 已成功转换并缓存了字节码，就用 RedefineClasses 重试
    if (err != JVMTI_ERROR_NONE || !g_instrBytecodeInjected) {
        fprintf(stderr, "[LOS] ASM path: RetransformClasses err=%d, injected=%d, trying RedefineClasses fallback\n",
                (int)err, (int)g_instrBytecodeInjected);

        if (g_asmTransformedBytes && g_asmTransformedLen > 0 && g_orig_jvmti_RedefineClasses) {
            jvmtiClassDefinition def;
            def.klass = instrImplClass;
            def.class_byte_count = g_asmTransformedLen;
            def.class_bytes = g_asmTransformedBytes;

            jvmtiError err2 = g_orig_jvmti_RedefineClasses(g_jvmti, 1, &def);
            fprintf(stderr, "[LOS] ASM path: RedefineClasses fallback err=%d\n", (int)err2);

            if (err2 != JVMTI_ERROR_NONE) {
                // err=63 可能是 pig2mod vtable hook 拦截了 RedefineClasses
                // 但 ClassFileLoadHook 可能已让 JVM 部分应用了修改
                // 尝试注册 native 方法 — 如果 $$los_check 已存在于 InstrumentationImpl 中，会成功
                fprintf(stderr, "[LOS] ASM path: RedefineClasses failed err=%d, attempting RegisterNatives anyway\n", (int)err2);
                if (register_instr_guard_natives(env)) {
                    fprintf(stderr, "[LOS] ASM path: RegisterNatives succeeded despite err=63 (hook may have applied bytes)\n");
                    g_instrBytecodeInjected = true;
                    return managerGuardInjected || g_instrBytecodeInjected;
                }
                fprintf(stderr, "[LOS] ASM path: RegisterNatives also failed, bytes were not applied\n");
                return managerGuardInjected;
            }
            g_instrBytecodeInjected = true;
        } else {
            fprintf(stderr, "[LOS] ASM path: no cached bytes for RedefineClasses fallback\n");
            return managerGuardInjected;
        }
    }

    if (!g_instrBytecodeInjected && !managerGuardInjected) {
        fprintf(stderr, "[LOS] ASM path: neither InstrumentationImpl nor TransformerManager guard applied\n");
        return false;
    }

    if (!g_instrBytecodeInjected) {
        fprintf(stderr, "[LOS] ASM path: InstrumentationImpl guard unavailable; TransformerManager guard active\n");
        return true;
    }

    // 3. 注册 $$los_check native 方法（schema-preserving 内联注入下该方法不存在，
    //    注册失败不影响守卫——内联检查已自包含；异常已在 register_instr_guard_natives 内清除）
    if (register_instr_guard_natives(env)) {
        fprintf(stderr, "[LOS] ASM path: register_instr_guard_natives success\n");
    } else {
        fprintf(stderr, "[LOS] ASM path: inline guard active ($$los_check natives not needed)\n");
    }
    return true;
}

// ============================================================================
//  JNI 导出 — nativeInitInstrumentationGuard
// ============================================================================

/**
 * 初始化 Instrumentation 守卫。
 * 由 TransformService.installKlassGuard() 在加载 DLL 后调用。
 *
 * 完成两项工作：
 *   1. 通过 JVM TI ClassFileLoadHook + RetransformClasses 向 InstrumentationImpl
 *      的 addTransformer() 注入守卫字节码
 *   2. Hook kernel32!CreateFileW 拦截 VirtualMachine.attach 命名管道
 *
 * @param trustedPackages  信任包前缀数组（String[]）
 * @return true 表示 hook 成功
 */
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeInitInstrumentationGuard(
    JNIEnv* env, jclass cls, jobjectArray trustedPackages)
{
    // 重复 DLL 实例的导出函数可能被另一 classloader 调用；它绝不能重新写全局 JVMTI
    // vtable/callback。owner 已在 JNI_OnLoad/Agent_OnLoad 完成基础安装，passive 直接确认即可。
    if (!g_guardCoreOwner) {
        fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: passive instance, owner keeps global guard\n");
        return JNI_TRUE;
    }

    LOS_VERBOSE("[LOS] nativeInitInstrumentationGuard start\n");
    bool anySuccess = false;

    // ---- 保存信任包列表 ----
    if (trustedPackages) {
        g_trustedPackageCount = env->GetArrayLength(trustedPackages);
        g_trustedPackages = (char**)malloc(g_trustedPackageCount * sizeof(char*));
        std::memset(g_trustedPackages, 0, g_trustedPackageCount * sizeof(char*));

        for (int i = 0; i < g_trustedPackageCount; i++) {
            jstring jstr = (jstring)env->GetObjectArrayElement(trustedPackages, i);
            if (jstr) {
                const char* cstr = env->GetStringUTFChars(jstr, nullptr);
                if (cstr) {
                    g_trustedPackages[i] = _strdup(cstr);
                    env->ReleaseStringUTFChars(jstr, cstr);
                }
            }
        }
    }

    if (!g_jvmti) {
        if (g_jvm->GetEnv((void**)&g_jvmti, JVMTI_VERSION_1_2) == JNI_OK && g_jvmti) {
            jvmtiCapabilities caps = {0};
            caps.can_retransform_classes = 1;
            caps.can_retransform_any_class = 1;
            caps.can_generate_breakpoint_events = 1;  // AntiMethodHandle
            // 不能把 can_generate_method_entry_events 加进此包：本 JVM 不支持，
            // 会导致整包 AddCapabilities 被拒（98），连 retransform 也拿不到。
            g_jvmti->AddCapabilities(&caps);
            install_jvmti_vtable_hooks(g_jvmti);
            jvmtiEventCallbacks cbs = {0};
            cbs.ClassFileLoadHook = &classFileLoadHook;
            cbs.Breakpoint = &los_breakpoint_callback;  // AntiMethodHandle
            cbs.MethodEntry = &los_method_entry_callback;  // AntiMethodHandle (MethodEntry 回退)
            g_jvmti->SetEventCallbacks(&cbs, (jint)sizeof(cbs));
            g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
        } else {
            g_jvmti = nullptr;
            return JNI_FALSE;
        }
    }

    // ---- Step 1: 激活 InstrumentationImpl ClassFileLoadHook ----
    g_instrGuardActive = true;

    // 尝试触发 InstrumentationImpl 的重转换（如果已加载）
    jclass instrImplClass = env->FindClass("sun/instrument/InstrumentationImpl");
    if (instrImplClass) {
        // ---- ASM 路径（优先）：Java ASM 转换 + RedefineClasses ----
        // 替代 native 层 transform_instrumentation_impl 的硬编码常量池匹配
        // （pig2mod 改字节码结构导致 find_methodref_cp_index 找不到 Methodref）
        if (!anySuccess) {
            LOS_VERBOSE("[LOS] nativeInitInstrumentationGuard: trying ASM path\n");
            anySuccess = tryASMInstrumentationGuard(env, instrImplClass);
        }

        // ---- 降级路径：RetransformClasses + ClassFileLoadHook 硬编码常量池匹配 ----
        if (!anySuccess) {
            fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: InstrumentationImpl found, attempting RetransformClasses\n");
            // InstrumentationImpl 已加载，需要 RetransformClasses 触发 ClassFileLoadHook
            jvmtiError err = (g_orig_jvmti_RetransformClasses ? g_orig_jvmti_RetransformClasses(g_jvmti, 1, &instrImplClass) : g_jvmti->RetransformClasses(1, &instrImplClass));
            fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: RetransformClasses err=%d, g_instrBytecodeInjected=%d\n",
                    (int)err, (int)g_instrBytecodeInjected);
            if (err == JVMTI_ERROR_NONE && g_instrBytecodeInjected) {
                // RetransformClasses 成功且字节码注入成功
                // 注册 native 方法（只有注入成功才存在 $$los_check 方法）
                if (register_instr_guard_natives(env)) {
                    anySuccess = true;
                    fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: register_instr_guard_natives success\n");
                } else {
                    // schema-preserving 内联注入：无 $$los_check 方法可注册，守卫已生效
                    anySuccess = true;
                    fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: inline guard active without natives\n");
                }
            } else if (err != JVMTI_ERROR_NONE) {
                // RetransformClasses 失败（如 JDK 17+ 启动后无法添加 can_retransform_any_class）
                // 无法注入字节码，降级到 Java 层 cleanupRegisteredTransformers()
                fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: RetransformClasses failed, cannot inject bytecode\n");
            }
            // 如果 RetransformClasses 成功但注入失败（g_instrBytecodeInjected 仍为 false），
            // 同样不注册 native，由 Java 层处理
        }
    } else {
        fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: InstrumentationImpl not yet loaded, hook will intercept on first load\n");
        // InstrumentationImpl 尚未加载，ClassFileLoadHook 会在首次加载时拦截
        // 当类加载后，g_instrNativeRegPending 会被设 true，
        // 由 nativeRetryInstrNatives() 触发 RegisterNatives
        anySuccess = true; // hook 已就位
    }

    // 尝试 RegisterNatives（如果类已加载且 ClassFileLoadHook 设置了 pending）
    if (g_instrNativeRegPending) {
        jclass instrClass = env->FindClass("sun/instrument/InstrumentationImpl");
        if (instrClass) {
            if (register_instr_guard_natives(env)) {
                g_instrNativeRegPending = false;
                anySuccess = true;
            }
        }
    }

    // 注意：CreateFileW hook 已移除。
    // 原因 1：jvm.dll 自身打开 attach pipe，hook 无法区分敌方调用和 JVM 调用
    // 原因 2：inline hook 无 trampoline 导致无限递归崩溃
    // attach 拦截由 Java 层 cleanupRegisteredTransformers() 处理已注册的 transformer

    if (!anySuccess || g_cfgVerboseLog)
        fprintf(stderr, "[LOS] instrumentation guard: %s\n", anySuccess ? "active" : "failed");
    return anySuccess ? JNI_TRUE : JNI_FALSE;
}

/**
 * 重试 RegisterNatives — 处理 InstrumentationImpl 首次加载时
 * native 方法尚未注册的情况。
 * 由 Java 层在适当时间点调用。
 */
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeRetryInstrNatives(
    JNIEnv* env, jclass cls)
{
    if (!g_guardCoreOwner) return JNI_TRUE; // owner 的 ClassFileLoadHook/注册状态已在运行
    if (!g_instrNativeRegPending) return JNI_TRUE; // nothing to do

    jclass instrClass = env->FindClass("sun/instrument/InstrumentationImpl");
    if (!instrClass) return JNI_FALSE; // not loaded yet

    if (register_instr_guard_natives(env)) {
        g_instrNativeRegPending = false;
        return JNI_TRUE;
    }
    return JNI_FALSE;
}

/**
 * 查询 GetEnv hook 状态。
 * @return isHooked=true 块数=blockCount 如果 hook 已安装
 */
extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetEnvHookStatus(
    JNIEnv* env, jclass cls)
{
    guard_rebind_capture(env, REBIND_IDX_TRANSFORMSERVICE);  // 高频调用点：捕获类引用供重绑定
    if (!g_getEnvHooked) return -1;
    if (!g_jvmtiVtableHooked) return -2;
    LONG jvmtiIntercepts = InterlockedCompareExchange(&g_jvmtiSetEventCallbacksInterceptCount, 0, 0);
    LONG getEnvPasses   = InterlockedCompareExchange(&g_getEnvPassCount, 0, 0);
    return (jint)((jvmtiIntercepts << 16) | (getEnvPasses & 0xFFFF));
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetBlockedTransformCount(
    JNIEnv* env, jclass cls)
{
    LONG redef = InterlockedCompareExchange(&g_blockedRedefineCount, 0, 0);
    LONG retrans = InterlockedCompareExchange(&g_blockedRetransformCount, 0, 0);
    return (jint)((redef << 16) | (retrans & 0xFFFF));
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeIsConfigHandled(
    JNIEnv* env, jclass cls, jstring key)
{
    if (!key) return JNI_FALSE;
    const char* k = env->GetStringUTFChars(key, nullptr);
    if (!k) return JNI_FALSE;
    bool result = false;
    if (strcmp(k, "disable-gdi") == 0) result = g_cfgDisableGdi;
    else if (strcmp(k, "disable-window") == 0) result = g_cfgDisableWindow;
    env->ReleaseStringUTFChars(key, k);
    return result ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetConfig(
    JNIEnv* env, jclass cls, jstring key)
{
    if (!key) return JNI_FALSE;
    const char* k = env->GetStringUTFChars(key, nullptr);
    if (!k) return JNI_FALSE;
    bool result = false;
    if (strcmp(k, "disable-gdi") == 0) result = g_cfgDisableGdi;
    else if (strcmp(k, "disable-window") == 0) result = g_cfgDisableWindow;
    else if (strcmp(k, "bind-swap-buffers") == 0) result = g_cfgBindSwapBuffers;
    env->ReleaseStringUTFChars(key, k);
    return result ? JNI_TRUE : JNI_FALSE;
}

// ==================== Native replaceClass（方式 6：JNI 原生内存写入）====================

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeReplaceClass(
    JNIEnv* env, jclass cls, jobject obj, jclass targetClass)
{
    if (!obj || !targetClass) return JNI_FALSE;

    // 分配模板实例
    jobject templateObj = env->AllocObject(targetClass);
    if (!templateObj) {
        fprintf(stderr, "[LOS] nativeReplaceClass: AllocObject failed\n");
        return JNI_FALSE;
    }

    // HotSpot: jobject 是 handle (oop*)，解引用得到 oop（对象地址）
    void* objOop = *(void**)obj;
    void* templateOop = *(void**)templateObj;
    if (!objOop || !templateOop) {
        env->DeleteLocalRef(templateObj);
        return JNI_FALSE;
    }

    UINT64 klassPtr = read_klass_value(templateOop);
    write_klass_value((char*)objOop + 8, klassPtr);

    env->DeleteLocalRef(templateObj);
    return JNI_TRUE;
}

// ==================== AntiMethodHandle 直接 native 启用 ====================
// 绕过 JSNI bridge（双重 DLL 加载时 bridge verifyBridge 会失败导致 SetAntiMethodHandle
// 不被 native 处理）。Java 端 LOSCore.init 直接调用此方法。
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeEnableAntiMethodHandle(
    JNIEnv* env, jclass cls)
{
    g_antiMethodHandleEnabled = true;
    fprintf(stderr, "[LOS] AntiMethodHandle: direct native enable\n");
    bool ok = register_methodhandle_hooks(env);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// AntiMethodHandle：用 JNI DefineClass 将 LOSAmhBridge 定义进引导类加载器（loader=null）。
// sun.misc.Unsafe.defineClass 在 Zulu 17 中被剥离；JNI DefineClass 不受模块访问限制。
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeDefineAmhBridge(
    JNIEnv* env, jclass cls, jbyteArray bridgeBytes)
{
    if (!bridgeBytes) return JNI_FALSE;
    jsize len = env->GetArrayLength(bridgeBytes);
    if (len <= 0) return JNI_FALSE;
    jbyte* data = env->GetByteArrayElements(bridgeBytes, nullptr);
    if (!data) return JNI_FALSE;

    // DefineClass(loader=null) → 引导类加载器；返回的 jclass 即引导实例
    jclass bridgeClass = env->DefineClass("com.lx.loveofszh.nativebridge.LOSAmhBridge",
                                          nullptr, (const jbyte*)data, (jsize)len);
    env->ReleaseByteArrayElements(bridgeBytes, data, JNI_ABORT);
    if (!bridgeClass) {
        jthrowable exc = env->ExceptionOccurred();
        if (exc) {
            jclass throwableClass = env->FindClass("java/lang/Throwable");
            if (throwableClass) {
                jmethodID toString = env->GetMethodID(throwableClass, "toString", "()Ljava/lang/String;");
                if (toString) {
                    jstring msg = (jstring)env->CallObjectMethod(exc, toString);
                    if (msg) {
                        const char* cmsg = env->GetStringUTFChars(msg, nullptr);
                        if (cmsg) {
                            fprintf(stderr, "[LOS] AntiMethodHandle: nativeDefineAmhBridge error: %s\n", cmsg);
                            env->ReleaseStringUTFChars(msg, cmsg);
                        }
                    }
                }
            }
            env->ExceptionClear();
        } else {
            fprintf(stderr, "[LOS] AntiMethodHandle: nativeDefineAmhBridge failed, no exception\n");
        }
        return JNI_FALSE;
    }

    // 在引导实例上启用检查开关
    jmethodID setEnabled = env->GetStaticMethodID(bridgeClass, "setEnabled", "(Z)V");
    if (setEnabled) {
        env->CallStaticVoidMethod(bridgeClass, setEnabled, JNI_TRUE);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(bridgeClass);
    fprintf(stderr, "[LOS] AntiMethodHandle: bridge defined into bootstrap loader\n");
    return JNI_TRUE;
}

// 通用：JNI DefineClass 把任意自包含类定义进引导类加载器（loader=null）。
// 资源解密层用：LosResDec 被定义进 bootstrap 后，java.lang.ClassLoader.getResourceAsStream
// 的重定义字节码才能跨加载器引用它。
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeDefineBootClass(
    JNIEnv* env, jclass cls, jstring jname, jbyteArray jbytes)
{
    if (!jname || !jbytes) return JNI_FALSE;
    jsize len = env->GetArrayLength(jbytes);
    if (len <= 0) return JNI_FALSE;
    const char* nameChars = env->GetStringUTFChars(jname, nullptr);
    if (!nameChars) return JNI_FALSE;
    std::string name(nameChars);
    env->ReleaseStringUTFChars(jname, nameChars);
    jbyte* data = env->GetByteArrayElements(jbytes, nullptr);
    if (!data) return JNI_FALSE;

    jclass def = env->DefineClass(name.c_str(), nullptr, (const jbyte*)data, (jsize)len);
    env->ReleaseByteArrayElements(jbytes, data, JNI_ABORT);
    if (!def) {
        jthrowable exc = env->ExceptionOccurred();
        if (exc) {
            jclass throwableClass = env->FindClass("java/lang/Throwable");
            if (throwableClass) {
                jmethodID toString = env->GetMethodID(throwableClass, "toString", "()Ljava/lang/String;");
                if (toString) {
                    jstring msg = (jstring)env->CallObjectMethod(exc, toString);
                    if (msg) {
                        const char* cmsg = env->GetStringUTFChars(msg, nullptr);
                        if (cmsg) {
                            fprintf(stderr, "[LOS] nativeDefineBootClass error for %s: %s\n", name.c_str(), cmsg);
                            env->ReleaseStringUTFChars(msg, cmsg);
                        }
                    }
                }
            }
            env->ExceptionClear();
        } else {
            fprintf(stderr, "[LOS] nativeDefineBootClass failed for %s, no exception\n", name.c_str());
        }
        return JNI_FALSE;
    }
    env->DeleteLocalRef(def);
    fprintf(stderr, "[LOS] nativeDefineBootClass: %s defined into bootstrap loader\n", name.c_str());
    return JNI_TRUE;
}

// 诊断：打印 MemberName$Factory 三个 resolve 方法的运行时字节码长度。
// 注入后 resolve 约 214 条指令、resolveOrFail 约 158、resolveOrNull 约 143；
// 若仍是原始长度（约 40-60 条）说明重定义未生效。
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_TransformService_nativeDumpResolveBytecode(
    JNIEnv* env, jclass cls, jclass factory)
{
    if (!factory || !g_jvmti) return;
    const char* methods[][2] = {
        {"resolve", "(BLjava/lang/invoke/MemberName;Ljava/lang/Class;IZ)Ljava/lang/invoke/MemberName;"},
        {"resolveOrFail", "(BLjava/lang/invoke/MemberName;Ljava/lang/Class;ILjava/lang/Class;)Ljava/lang/invoke/MemberName;"},
        {"resolveOrNull", "(BLjava/lang/invoke/MemberName;Ljava/lang/Class;I)Ljava/lang/invoke/MemberName;"}
    };
    for (int i = 0; i < 3; i++) {
        jmethodID mid = nullptr;
        mid = env->GetStaticMethodID(factory, methods[i][0], methods[i][1]);
        if (!mid) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            mid = env->GetMethodID(factory, methods[i][0], methods[i][1]);
            if (!mid) {
                if (env->ExceptionCheck()) env->ExceptionClear();
                fprintf(stderr, "[LOS] AntiMethodHandle: %s method not found\n", methods[i][0]);
                continue;
            }
        }
        jint len = 0;
        unsigned char* bytes = nullptr;
        jvmtiError err = g_jvmti->GetBytecodes(mid, &len, &bytes);
        if (err == JVMTI_ERROR_NONE && bytes) {
            fprintf(stderr, "[LOS] AntiMethodHandle: %s runtime bytecode len=%d (orig ~40-60, injected %s)\n",
                    methods[i][0], (int)len, (len > 100) ? "YES injected" : "NO - original");
            g_jvmti->Deallocate(bytes);
        } else {
            fprintf(stderr, "[LOS] AntiMethodHandle: %s GetBytecodes failed (%d)\n", methods[i][0], (int)err);
        }
    }
}

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetObjectAddress(
    JNIEnv* env, jclass cls, jobject obj)
{
    if (!obj) return 0;
    // HotSpot: jobject 是 handle (oop*)，解引用得到 oop（对象地址）
    void* oop = *(void**)obj;
    return (jlong)oop;
}

// ==================== Class byte decryption (SHA-256 keystream via CNG BCrypt) ====================
// 与 LOSPostObf.encryptClass / LOSIntegrity.xorWithKeystream 严格一致：
//   对每个 32 字节块 b：ks = SHA256(DEC_SEED || className || be32(b))
//   out[i] = in[i] ^ ks[i % 32]
// 旧版为线性 XOR 流：类文件头 0xCAFEBABE 是已知明文，4 字节即可代数还原整条密钥流；
// 新版密钥流由 SHA-256 单向派生，已知明文无法反推种子，且带块计数器防重放/拼接。
#define DEC_SEED_BYTES 16
static const unsigned char DEC_SEED[DEC_SEED_BYTES] = {
    0x4C, 0x4F, 0x53, 0x5F, 0x4B, 0x4C, 0x41, 0x53,
    0x53, 0x5F, 0x47, 0x45, 0x31, 0x37, 0x2A, 0x7E
}; // "LOS_KLASS_GE17*~"

static BCRYPT_ALG_HANDLE g_sha256Alg = nullptr;

static bool sha256_keystream_block(const unsigned char* name, size_t nameLen,
                                   unsigned int blockIdx, unsigned char ks[32]) {
    if (!g_sha256Alg) {
        if (BCryptOpenAlgorithmProvider(&g_sha256Alg, BCRYPT_SHA256_ALGORITHM, nullptr, 0) != 0) {
            g_sha256Alg = nullptr;
            return false;
        }
    }
    BCRYPT_HASH_HANDLE h = nullptr;
    if (BCryptCreateHash(g_sha256Alg, &h, nullptr, 0, nullptr, 0, 0) != 0) {
        return false;
    }
    unsigned char be[4] = {
        (unsigned char)(blockIdx >> 24), (unsigned char)(blockIdx >> 16),
        (unsigned char)(blockIdx >> 8),  (unsigned char)blockIdx
    };
    BCryptHashData(h, (PUCHAR)DEC_SEED, DEC_SEED_BYTES, 0);
    BCryptHashData(h, (PUCHAR)name, (ULONG)nameLen, 0);
    BCryptHashData(h, be, 4, 0);
    NTSTATUS st = BCryptFinishHash(h, ks, 32, 0);
    BCryptDestroyHash(h);
    return st == 0;
}

// 返回解密后的字节（长度与输入相同），由调用方 delete[] 释放；失败返回 nullptr
static unsigned char* los_decrypt(const char* className, const unsigned char* data, jsize len) {
    if (len <= 0 || !data || !className) return nullptr;
    size_t nameLen = strlen(className);
    unsigned char* out = new unsigned char[(size_t)len];
    if (!out) return nullptr;
    int blocks = ((int)len + 31) / 32;
    for (int b = 0; b < blocks; b++) {
        unsigned char ks[32];
        if (!sha256_keystream_block((const unsigned char*)className, nameLen, (unsigned int)b, ks)) {
            delete[] out;
            return nullptr;
        }
        int base = b * 32;
        for (int i = 0; i < 32 && base + i < len; i++) {
            out[base + i] = (unsigned char)(data[base + i] ^ ks[i]);
        }
    }
    return out;
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_lx_loveofszh_service_LOSNativeBridge_nativeDecrypt(
    JNIEnv* env, jclass cls, jstring jClassName, jbyteArray jEncrypted)
{
    guard_rebind_capture(env, REBIND_IDX_LOSNATIVEBRIDGE);
    if (!jClassName || !jEncrypted) return nullptr;
    const char* name = env->GetStringUTFChars(jClassName, nullptr);
    if (!name) return nullptr;
    jsize len = env->GetArrayLength(jEncrypted);
    jbyte* enc = env->GetByteArrayElements(jEncrypted, nullptr);
    if (!enc) { env->ReleaseStringUTFChars(jClassName, name); return nullptr; }
    unsigned char* dec = los_decrypt(name, (unsigned char*)enc, len);
    env->ReleaseByteArrayElements(jEncrypted, enc, JNI_ABORT);
    env->ReleaseStringUTFChars(jClassName, name);
    if (!dec) return nullptr;
    jbyteArray result = env->NewByteArray(len);
    if (result) env->SetByteArrayRegion(result, 0, len, (jbyte*)dec);
    delete[] dec;
    return result;
}


// 资源解密层（LosResDec，引导类加载器）：JNI 名称导出的 native 解密。
// 密钥与算法仅存在于本 DLL——LosResDec 类字节里没有任何密钥材料（离线解包无法解密）。
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_lx_loveofszh_nativebridge_LosResDec_dec(
    JNIEnv* env, jclass cls, jstring jClassName, jbyteArray jEncrypted)
{
    guard_rebind_capture(env, REBIND_IDX_LOSRESDEC);
    if (!jClassName || !jEncrypted) return nullptr;
    const char* name = env->GetStringUTFChars(jClassName, nullptr);
    if (!name) return nullptr;
    jsize len = env->GetArrayLength(jEncrypted);
    jbyte* enc = env->GetByteArrayElements(jEncrypted, nullptr);
    if (!enc) { env->ReleaseStringUTFChars(jClassName, name); return nullptr; }
    unsigned char* dec = los_decrypt(name, (unsigned char*)enc, len);
    env->ReleaseByteArrayElements(jEncrypted, enc, JNI_ABORT);
    env->ReleaseStringUTFChars(jClassName, name);
    if (!dec) return nullptr;
    jbyteArray result = env->NewByteArray(len);
    if (result) env->SetByteArrayRegion(result, 0, len, (jbyte*)dec);
    delete[] dec;
    return result;
}
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_TransformService_nativeRegisterOriginal(
    JNIEnv* env, jclass cls, jstring jClassName, jbyteArray jBytecode)
{
    if (!jClassName || !jBytecode || !g_class_cache_ready) return;

    const char* nameChars = env->GetStringUTFChars(jClassName, nullptr);
    if (!nameChars) return;

    std::string className = nameChars;
    env->ReleaseStringUTFChars(jClassName, nameChars);

    // Convert '.' to '/' for internal format
    for (size_t i = 0; i < className.size(); i++) {
        if (className[i] == '.') className[i] = '/';
    }

    jsize len = env->GetArrayLength(jBytecode);
    if (len <= 0) return;

    jbyte* data = env->GetByteArrayElements(jBytecode, nullptr);
    if (!data) return;

    EnterCriticalSection(&g_class_cache_lock);
    std::vector<unsigned char> copy((unsigned char*)data, (unsigned char*)data + len);
    g_class_originals[className] = std::move(copy);
    LeaveCriticalSection(&g_class_cache_lock);

    env->ReleaseByteArrayElements(jBytecode, data, JNI_ABORT);
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetLosRestoreCount(
    JNIEnv* env, jclass cls)
{
    return (jint)InterlockedCompareExchange(&g_losRestoreCount, 0, 0);
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetLosHookCalls(
    JNIEnv* env, jclass cls)
{
    return (jint)InterlockedCompareExchange(&g_losHookCalls, 0, 0);
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetLosBlockCount(
    JNIEnv* env, jclass cls)
{
    return (jint)InterlockedCompareExchange(&g_losBlockCount, 0, 0);
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeIsJarScanSucceeded(
    JNIEnv* env, jclass cls)
{
    return g_jar_scan_succeeded ? JNI_TRUE : JNI_FALSE;
}

// ==================== Native 端完整性校验（防反射篡改）====================
// g_class_originals 是 native 全局静态 map，反射无法 clear/置空。
// Java 层 cfOriginalBytecodes/cfOriginalCRCs 被反射清空时，
// 通过这两个 native 方法仍能基于 g_class_originals 校验 + 还原。

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeIsTampered(
    JNIEnv* env, jclass cls, jstring jClassName, jbyteArray jLoadedBytes)
{
    if (!jClassName || !jLoadedBytes || !g_class_cache_ready) return JNI_FALSE;

    const char* nameChars = env->GetStringUTFChars(jClassName, nullptr);
    if (!nameChars) return JNI_FALSE;
    std::string className = nameChars;
    env->ReleaseStringUTFChars(jClassName, nameChars);

    // 转换为 internal format（g_class_originals 用斜杠分隔）
    for (size_t i = 0; i < className.size(); i++) {
        if (className[i] == '.') className[i] = '/';
    }

    jsize len = env->GetArrayLength(jLoadedBytes);
    if (len <= 0) return JNI_FALSE;

    jbyte* data = env->GetByteArrayElements(jLoadedBytes, nullptr);
    if (!data) return JNI_FALSE;

    bool tampered = false;
    EnterCriticalSection(&g_class_cache_lock);
    auto it = g_class_originals.find(className);
    if (it != g_class_originals.end()) {
        const auto& orig = it->second;
        if ((jint)orig.size() != len ||
            std::memcmp(orig.data(), data, (size_t)len) != 0) {
            tampered = true;
        }
    }
    LeaveCriticalSection(&g_class_cache_lock);

    env->ReleaseByteArrayElements(jLoadedBytes, data, JNI_ABORT);
    return tampered ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeRestore(
    JNIEnv* env, jclass cls, jstring jClassName)
{
    if (!jClassName || !g_jvmti) return JNI_FALSE;

    const char* nameChars = env->GetStringUTFChars(jClassName, nullptr);
    if (!nameChars) return JNI_FALSE;
    std::string className = nameChars;
    env->ReleaseStringUTFChars(jClassName, nameChars);

    // 转换为 internal format 供 FindClass 使用
    for (size_t i = 0; i < className.size(); i++) {
        if (className[i] == '.') className[i] = '/';
    }

    jclass targetCls = env->FindClass(className.c_str());
    if (!targetCls) {
        env->ExceptionClear(); // 清除 ClassNotFoundException
        return JNI_FALSE;
    }

    // 优先用 g_orig_jvmti_RetransformClasses 绕过 vtable hook，避免递归/干扰
    jvmtiError err;
    if (g_orig_jvmti_RetransformClasses) {
        err = g_orig_jvmti_RetransformClasses(g_jvmti, 1, &targetCls);
    } else {
        err = g_jvmti->RetransformClasses(1, &targetCls);
    }

    // RetransformClasses 触发 ClassFileLoadHook，hook 用 g_class_originals 自动还原
    return (err == JVMTI_ERROR_NONE) ? JNI_TRUE : JNI_FALSE;
}

// ============================================================================
//  NativeUnsafe — Native 实现的 Unsafe 和反射
//  通过 JNI/JVMTI 在 native 层完成字段读写和方法调用，绕过 Java 层 Unsafe/反射拦截
// ============================================================================

// ============================================================================
//  字段查找三层 fallback：JVMTI → JNI → HotSpot 内部解析
// ============================================================================

// ---- 第 3 层：HotSpot 内部解析（完全绕过 JNI/JVMTI API）----
// HotSpot 17 内部布局（UseCompressedOops 开启时）：
//   oop: [mark_word(8)][klass_ptr(4, compressed)][fields...]
//   Klass: [ ... ][layout_helper(4)]  — layout_helper 编码了 instance_size 和字段区域起始
//   InstanceKlass 继承自 Klass，包含 _fields (FieldInfo 数组)
//
// FieldInfo 布局（HotSpot 17，jint 数组，每个字段 6 个 jint）：
//   [access_flags][name_index][signature_index][initval_index][offset][generic_index]
//   - name_index/signature_index 指向 ConstantPool 的 Symbol
//   - offset 是字段在对象中的字节偏移
//
// Symbol 布局：[header][length(4)][utf8 bytes...]
//
// 通过 jobject → oop → klass → InstanceKlass → _fields → FieldInfo → offset
// 然后直接用 oop + offset 读写字段值

// HotSpot 内部偏移常量（JDK 17，x64，UseCompressedClassPointers=true）
// 这些偏移是稳定的，HotSpot 团队很少改动
#define HS_OOP_MARK_WORD_SIZE     8    // mark word: 8 bytes
#define HS_OOP_KLASS_OFFSET       8    // compressed klass ptr at offset 8
#define HS_KLASS_LAYOUT_HELPER    8    // Klass::_layout_helper at offset 8 (from Klass*)
#define HS_INSTANCE_KLASS_FIELDS_OFFSET  0x100  // InstanceKlass::_fields (approximate, needs runtime detection)

// 检测 JVM 是否使用压缩类指针
static bool g_hsCompressedClassPtrs = false;
static bool g_hsDetected = false;

// 检测 HotSpot 内部布局（在第一次使用时检测）
static void detectHotSpotLayout() {
    if (g_hsDetected) return;
    g_hsDetected = true;
    // JDK 17 默认开启 UseCompressedClassPointers（堆 < 32G）
    // 通过检查 jobject 的 klass 指针是否对齐来判断
    // 简单起见，假设开启（JDK 17 默认）
    g_hsCompressedClassPtrs = true;
    fprintf(stderr, "[LOS] NativeUnsafe HotSpot: compressedClassPtrs=%d\n",
            (int)g_hsCompressedClassPtrs);
}

// 从 jobject 获取 oop（对象地址）
static inline void* hs_getOop(jobject obj) {
    if (!obj) return nullptr;
    return *(void**)obj;
}

// 从 oop 获取 Klass*（解压缩）
static void* hs_getKlass(void* oop) {
    if (!oop) return nullptr;
    if (g_hsCompressedClassPtrs) {
        // 压缩类指针：4 字节，需要加上 narrow_klass_base
        // JDK 17 中 narrow_klass_base 通常是 0（HeapBase == 0 for class space）
        // 但也可能非零，需要从 Universe::narrow_klass_base() 获取
        // 简化：尝试 base=0，如果失败再尝试其他
        int compressed = *(int*)((char*)oop + HS_OOP_KLASS_OFFSET);
        // JDK 17 默认 narrow_klass_base = 0（使用独立类空间）
        return (void*)(uintptr_t)compressed;
    } else {
        return *(void**)((char*)oop + HS_OOP_MARK_WORD_SIZE);
    }
}

// 注意：完整的 HotSpot InstanceKlass 解析非常复杂，依赖：
// 1. narrow_klass_base（需要从 Universe 获取，或通过已知类校准）
// 2. InstanceKlass 的精确偏移（_fields 字段位置，随 JDK 小版本变化）
// 3. FieldInfo 格式（JDK 17 有所改动）
// 4. ConstantPool 中 Symbol 的解析
//
// 完整实现需要 500+ 行代码，且每个 JDK 版本需要校准。
// 这里实现一个"通过已知类校准偏移"的方案：
// 1. 用一个已知类（如 java.lang.String，已知有字段 value、hash）
// 2. 通过 JVMTI 或 JNI 获取这些字段的 jfieldID
// 3. 用 GetFieldID 结果反推 InstanceKlass._fields 的偏移
// 一旦校准，后续完全用裸内存操作

// 校准数据
static struct HotSpotCalibration {
    bool calibrated;
    int instanceKlassFieldsOffset;  // InstanceKlass._fields 相对 Klass* 的偏移
    int fieldInfoSize;              // 每个 FieldInfo 的大小（jint 数组）
    int fieldInfoAccessIdx;         // FieldInfo 中 access_flags 的索引
    int fieldInfoNameIdx;           // FieldInfo 中 name_index 的索引
    int fieldInfoSigIdx;            // FieldInfo 中 signature_index 的索引
    int fieldInfoOffsetIdx;         // FieldInfo 中 offset 的索引
    void* narrowKlassBase;          // narrow_klass_base
} g_hsCalib = { false, 0, 0, 0, 0, 0, 0, nullptr };

// 通过已知类校准 HotSpot 布局（用 String.value 字段）
// String 有字段：value ([B), hash (int), coder (byte), hashIsZero (boolean)
// 我们已知 hash 是 int 类型，offset 可以通过 JNI GetFieldID 获取
static bool calibrateHotSpot(JNIEnv* env) {
    if (g_hsCalib.calibrated) return true;
    detectHotSpotLayout();

    // 用 String 类校准：String.hash 是 int 字段
    jclass strClass = env->FindClass("java/lang/String");
    if (!strClass || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }

    // 通过 JNI 获取 hash 字段的 jfieldID
    jfieldID hashField = env->GetFieldID(strClass, "hash", "I");
    if (!hashField || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(strClass);
        return false;
    }

    // 创建一个 String 实例来获取 oop
    jstring testStr = env->NewStringUTF("calib");
    if (!testStr) {
        env->DeleteLocalRef(strClass);
        return false;
    }

    void* oop = hs_getOop(testStr);
    void* klass = hs_getKlass(oop);
    if (!oop || !klass) {
        env->DeleteLocalRef(testStr);
        env->DeleteLocalRef(strClass);
        return false;
    }

    // jfieldID 在 HotSpot 中就是字段的字节偏移（对 instance 字段）
    // 所以 hashField 直接就是 hash 字段在对象中的偏移量
    int hashOffset = (int)(intptr_t)hashField;
    fprintf(stderr, "[LOS] NativeUnsafe HotSpot calib: String.hash offset=%d\n", hashOffset);

    // 现在搜索 InstanceKlass 中的 _fields 数组
    // InstanceKlass 在 Klass 之后有很多字段，_fields 是一个 Array<FieldInfo>*
    // 我们扫描 Klass* 后的内存，寻找包含 hashOffset 的 FieldInfo 结构
    // FieldInfo 是 jint 数组，offset 字段的值应该是 hashOffset

    // 扫描范围：Klass* + 0x40 到 + 0x400（InstanceKlass 字段区域）
    bool found = false;
    for (int base = 0x40; base < 0x400 && !found; base += 4) {
        void* fieldsPtr = *(void**)((char*)klass + base);
        if (!fieldsPtr) continue;

        // Array<FieldInfo> 布局：[header(8)][length(4)][data...]
        int length = *(int*)((char*)fieldsPtr + 8);
        if (length <= 0 || length > 64) continue; // String 类字段数 < 10

        // FieldInfo 大小可能是 6 或 7 个 jint（JDK 版本相关）
        for (int fis = 5; fis <= 8 && !found; fis++) {
            // 检查每个 FieldInfo，看 offset 字段是否匹配 hashOffset
            for (int i = 0; i < length; i++) {
                int* fi = (int*)((char*)fieldsPtr + 12 + i * fis * 4);
                // offset 通常是倒数第 2 个 jint
                for (int offIdx = fis - 2; offIdx < fis; offIdx++) {
                    if (fi[offIdx] == hashOffset) {
                        // 验证：String 应该有 4-5 个字段
                        g_hsCalib.instanceKlassFieldsOffset = base;
                        g_hsCalib.fieldInfoSize = fis;
                        g_hsCalib.fieldInfoOffsetIdx = offIdx;
                        g_hsCalib.fieldInfoAccessIdx = 0;
                        g_hsCalib.fieldInfoNameIdx = 1;
                        g_hsCalib.fieldInfoSigIdx = 2;
                        g_hsCalib.narrowKlassBase = nullptr;
                        g_hsCalib.calibrated = true;
                        found = true;
                        fprintf(stderr, "[LOS] NativeUnsafe HotSpot calib: fieldsOffset=0x%x, fiSize=%d, offIdx=%d\n",
                                base, fis, offIdx);
                        break;
                    }
                }
                if (found) break;
            }
        }
    }

    env->DeleteLocalRef(testStr);
    env->DeleteLocalRef(strClass);
    return found;
}

// HotSpot 层：通过字段名查找字段偏移（返回偏移量，非 jfieldID）
// 返回 -1 表示未找到
static int hs_findFieldOffset(JNIEnv* env, jobject obj, const char* fieldName, const char* expectedSig) {
    if (!obj || !fieldName) return -1;
    if (!calibrateHotSpot(env)) return -1;

    // 遍历类层次
    void* oop = hs_getOop(obj);
    if (!oop) return -1;
    void* klass = hs_getKlass(oop);

    while (klass) {
        void* fieldsPtr = *(void**)((char*)klass + g_hsCalib.instanceKlassFieldsOffset);
        if (fieldsPtr) {
            int length = *(int*)((char*)fieldsPtr + 8);
            if (length > 0 && length < 256) {
                for (int i = 0; i < length; i++) {
                    int* fi = (int*)((char*)fieldsPtr + 12 + i * g_hsCalib.fieldInfoSize * 4);
                    int nameIdx = fi[g_hsCalib.fieldInfoNameIdx];
                    int sigIdx = fi[g_hsCalib.fieldInfoSigIdx];
                    int offset = fi[g_hsCalib.fieldInfoOffsetIdx];

                    // 解析 ConstantPool 中的 Symbol
                    // InstanceKlass._constants 是 ConstantPool*
                    // ConstantPool 在 InstanceKlass 中的偏移需要校准，简化：
                    // 用 JNI 的 GetFieldID 作为 fallback 来验证（如果可用）
                    // 这里简化：只按 offset 匹配，无法验证字段名
                    // 完整实现需要解析 ConstantPool
                    (void)nameIdx; (void)sigIdx; // 暂未使用
                    (void)offset;
                }
            }
        }
        // 获取父类 Klass（super_check_offset）
        // 简化：暂时不支持 HotSpot 层的父类遍历（需要解析 InstanceKlass._super）
        break;
    }
    // HotSpot 层完整实现需要解析 ConstantPool Symbol，过于复杂
    // 当前只作为占位，实际 fallback 到 JNI 层
    return -1;
}

// ---- 第 2 层：JNI 原生（GetFieldID，手动遍历父类）----
static jfieldID nativeUnsafe_findFieldJNI(JNIEnv* env, jclass startClass,
                                          const char* fieldName,
                                          const char* expectedSig) {
    if (!env || !startClass || !fieldName) return nullptr;
    jclass currentClass = (jclass)env->NewLocalRef(startClass);
    while (currentClass != nullptr) {
        // JNI GetFieldID 只查当前类，不查父类，需要手动遍历
        jfieldID fid = env->GetFieldID(currentClass, fieldName, expectedSig ? expectedSig : "");
        if (fid) {
            env->DeleteLocalRef(currentClass);
            return fid;
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        jclass superClass = env->GetSuperclass(currentClass);
        env->DeleteLocalRef(currentClass);
        currentClass = superClass;
    }
    return nullptr;
}

// ---- 第 1 层：JVMTI（GetClassFields + GetFieldName）----
static jfieldID nativeUnsafe_findFieldJVMTI(JNIEnv* env, jclass startClass,
                                            const char* fieldName,
                                            const char* expectedSig) {
    if (!g_jvmti || !startClass || !fieldName) return nullptr;

    jclass currentClass = (jclass)env->NewLocalRef(startClass);
    while (currentClass != nullptr) {
        jint count = 0;
        jfieldID* fields = nullptr;
        jvmtiError err = g_jvmti->GetClassFields(currentClass, &count, &fields);
        if (err == JVMTI_ERROR_NONE && fields != nullptr) {
            for (int i = 0; i < count; i++) {
                char* name = nullptr;
                char* signature = nullptr;
                char* generic = nullptr;
                err = g_jvmti->GetFieldName(currentClass, fields[i],
                                            &name, &signature, &generic);
                if (err == JVMTI_ERROR_NONE && name != nullptr && signature != nullptr) {
                    bool nameMatch = (strcmp(name, fieldName) == 0);
                    bool sigMatch = (expectedSig == nullptr ||
                                     strcmp(signature, expectedSig) == 0);
                    if (nameMatch && sigMatch) {
                        jfieldID result = fields[i];
                        g_jvmti->Deallocate((unsigned char*)name);
                        g_jvmti->Deallocate((unsigned char*)signature);
                        if (generic) g_jvmti->Deallocate((unsigned char*)generic);
                        g_jvmti->Deallocate((unsigned char*)fields);
                        env->DeleteLocalRef(currentClass);
                        return result;
                    }
                    g_jvmti->Deallocate((unsigned char*)name);
                    g_jvmti->Deallocate((unsigned char*)signature);
                    if (generic) g_jvmti->Deallocate((unsigned char*)generic);
                }
            }
            g_jvmti->Deallocate((unsigned char*)fields);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        jclass superClass = env->GetSuperclass(currentClass);
        env->DeleteLocalRef(currentClass);
        currentClass = superClass;
    }
    return nullptr;
}

// 查找字段（三层 fallback：JVMTI → JNI → HotSpot）
// expectedSig: 期望的字段签名（如 "I"、"J"、"Z"、"Ljava/lang/Object;"）
//              如果为 nullptr，匹配任意类型
static jfieldID nativeUnsafe_findField(JNIEnv* env, jclass startClass,
                                       const char* fieldName,
                                       const char* expectedSig) {
    if (!env || !startClass || !fieldName) return nullptr;

    // 第 1 层：JVMTI
    jfieldID fid = nativeUnsafe_findFieldJVMTI(env, startClass, fieldName, expectedSig);
    if (fid) return fid;

    // 第 2 层：JNI GetFieldID（手动遍历父类）
    // 注意：JNI GetFieldID 需要 expectedSig，如果为 nullptr 需要尝试常见类型
    if (expectedSig) {
        fid = nativeUnsafe_findFieldJNI(env, startClass, fieldName, expectedSig);
        if (fid) return fid;
    } else {
        // 引用类型字段，尝试通用签名匹配
        // JNI GetFieldID 需要精确签名，无法通配
        // 尝试常见签名
        static const char* commonSigs[] = {
            "Ljava/lang/Object;", "Ljava/lang/String;",
            "I", "J", "Z", "F", "D", "B", "C", "S", nullptr
        };
        for (int i = 0; commonSigs[i] != nullptr; i++) {
            fid = nativeUnsafe_findFieldJNI(env, startClass, fieldName, commonSigs[i]);
            if (fid) return fid;
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }

    // 第 3 层：HotSpot 内部解析（当前为占位）
    // 完整实现需要解析 ConstantPool Symbol，过于复杂
    // 裸内存读写通过 hs_getFieldByOffset/hs_setFieldByOffset（见下方缓存机制）

    return nullptr;
}

// ============================================================================
//  字段偏移缓存 + 裸内存读写（第三层真正的实现）
//  当 JVMTI/JNI 可用时缓存字段偏移，后续即使被拦截也能用裸内存读写
// ============================================================================

#include <unordered_map>
#include <string>

struct FieldOffsetKey {
    std::string className;
    std::string fieldName;
    std::string sig;
    bool operator==(const FieldOffsetKey& o) const {
        return className == o.className && fieldName == o.fieldName && sig == o.sig;
    }
};

struct FieldOffsetKeyHash {
    size_t operator()(const FieldOffsetKey& k) const {
        return std::hash<std::string>{}(k.className) ^
               (std::hash<std::string>{}(k.fieldName) << 1) ^
               (std::hash<std::string>{}(k.sig) << 2);
    }
};

static CRITICAL_SECTION g_fieldCacheLock;
static bool g_fieldCacheLockInit = false;
static std::unordered_map<FieldOffsetKey, int, FieldOffsetKeyHash> g_fieldOffsetCache;

static void ensureFieldCacheLock() {
    if (!g_fieldCacheLockInit) {
        InitializeCriticalSection(&g_fieldCacheLock);
        g_fieldCacheLockInit = true;
    }
}

// 获取类的内部名称（如 "java/lang/String"）
static std::string getClassInternalName(JNIEnv* env, jclass cls) {
    if (!cls) return "";
    if (g_jvmti) {
        char* sig = nullptr;
        jvmtiError err = g_jvmti->GetClassSignature(cls, &sig, nullptr);
        if (err == JVMTI_ERROR_NONE && sig) {
            std::string s = sig;
            g_jvmti->Deallocate((unsigned char*)sig);
            // 去掉 "L" 前缀和 ";" 后缀
            if (s.size() >= 2 && s[0] == 'L' && s[s.size()-1] == ';') {
                s = s.substr(1, s.size() - 2);
            }
            return s;
        }
    }
    // fallback: JNI
    jclass classClass = env->FindClass("java/lang/Class");
    if (classClass) {
        jmethodID getName = env->GetMethodID(classClass, "getName", "()Ljava/lang/String;");
        if (getName) {
            jstring nameStr = (jstring)env->CallObjectMethod(cls, getName);
            if (nameStr) {
                const char* chars = env->GetStringUTFChars(nameStr, nullptr);
                if (chars) {
                    std::string s = chars;
                    env->ReleaseStringUTFChars(nameStr, chars);
                    // 转换 . 为 /
                    for (size_t i = 0; i < s.size(); i++) {
                        if (s[i] == '.') s[i] = '/';
                    }
                    env->DeleteLocalRef(nameStr);
                    env->DeleteLocalRef(classClass);
                    return s;
                }
                env->DeleteLocalRef(nameStr);
            }
        }
        env->DeleteLocalRef(classClass);
    }
    return "";
}

// 规范化类名：去掉隐藏类的 /0x<hex> 或 .0x<hex> 后缀
// 隐藏类每次创建地址不同，规范化后同一模板的隐藏类共享缓存
static std::string normalizeClassName(const std::string& className) {
    size_t pos = className.rfind("/0x");
    if (pos == std::string::npos) {
        pos = className.rfind(".0x");
    }
    if (pos != std::string::npos) {
        return className.substr(0, pos);
    }
    return className;
}

// 缓存字段偏移（当 JVMTI/JNI 成功查找后调用）
static void cacheFieldOffset(JNIEnv* env, jclass cls, const char* fieldName,
                             const char* sig, jfieldID fid) {
    if (!fid) return;
    ensureFieldCacheLock();
    std::string className = normalizeClassName(getClassInternalName(env, cls));
    if (className.empty()) return;

    // HotSpot: jfieldID 对 instance field 就是字节偏移
    int offset = (int)(intptr_t)fid;

    FieldOffsetKey key{className, fieldName, sig ? sig : ""};
    EnterCriticalSection(&g_fieldCacheLock);
    auto it = g_fieldOffsetCache.find(key);
    if (it != g_fieldOffsetCache.end() && it->second == offset) {
        // 已缓存且 offset 相同，跳过日志
        LeaveCriticalSection(&g_fieldCacheLock);
        return;
    }
    g_fieldOffsetCache[key] = offset;
    LeaveCriticalSection(&g_fieldCacheLock);
    fprintf(stderr, "[LOS] NativeUnsafe: cached field %s.%s offset=%d\n",
            className.c_str(), fieldName, offset);
}

// 从缓存查找字段偏移
static int getCachedFieldOffset(JNIEnv* env, jclass cls, const char* fieldName, const char* sig) {
    ensureFieldCacheLock();
    std::string className = normalizeClassName(getClassInternalName(env, cls));
    if (className.empty()) return -1;

    FieldOffsetKey key{className, fieldName, sig ? sig : ""};
    EnterCriticalSection(&g_fieldCacheLock);
    auto it = g_fieldOffsetCache.find(key);
    int offset = -1;
    if (it != g_fieldOffsetCache.end()) {
        offset = it->second;
    }
    LeaveCriticalSection(&g_fieldCacheLock);
    return offset;
}

// 裸内存读取字段值（通过缓存偏移）
// type: 'I' int, 'J' long, 'Z' boolean, 'F' float, 'D' double, 'L' object, 'B' byte, 'C' char, 'S' short
static jvalue hs_getFieldByCache(JNIEnv* env, jobject obj, const char* fieldName,
                                  const char* sig, char type) {
    jvalue v;
    memset(&v, 0, sizeof(v));
    if (!obj || !fieldName) return v;

    jclass cls = env->GetObjectClass(obj);
    int offset = getCachedFieldOffset(env, cls, fieldName, sig);
    env->DeleteLocalRef(cls);
    if (offset < 0) return v;

    void* oop = hs_getOop(obj);
    if (!oop) return v;

    char* ptr = (char*)oop + offset;
    switch (type) {
        case 'Z': v.z = *(jboolean*)ptr; break;
        case 'B': v.b = *(jbyte*)ptr; break;
        case 'C': v.c = *(jchar*)ptr; break;
        case 'S': v.s = *(jshort*)ptr; break;
        case 'I': v.i = *(jint*)ptr; break;
        case 'J': v.j = *(jlong*)ptr; break;
        case 'F': v.f = *(jfloat*)ptr; break;
        case 'D': v.d = *(jdouble*)ptr; break;
        default:  v.l = *(jobject*)ptr; break;
    }
    return v;
}

// 裸内存写入字段值（通过缓存偏移）
static bool hs_setFieldByCache(JNIEnv* env, jobject obj, const char* fieldName,
                                const char* sig, char type, jvalue value) {
    if (!obj || !fieldName) return false;

    jclass cls = env->GetObjectClass(obj);
    int offset = getCachedFieldOffset(env, cls, fieldName, sig);
    env->DeleteLocalRef(cls);
    if (offset < 0) return false;

    void* oop = hs_getOop(obj);
    if (!oop) return false;

    char* ptr = (char*)oop + offset;
    switch (type) {
        case 'Z': *(jboolean*)ptr = value.z; break;
        case 'B': *(jbyte*)ptr = value.b; break;
        case 'C': *(jchar*)ptr = value.c; break;
        case 'S': *(jshort*)ptr = value.s; break;
        case 'I': *(jint*)ptr = value.i; break;
        case 'J': *(jlong*)ptr = value.j; break;
        case 'F': *(jfloat*)ptr = value.f; break;
        case 'D': *(jdouble*)ptr = value.d; break;
        default:  *(jobject*)ptr = value.l; break;
    }
    return true;
}

// 从签名获取类型字符
static char sigToType(const char* sig) {
    if (!sig) return 'L';
    // 签名格式: "I", "J", "Z", "Ljava/lang/Object;", "[I" 等
    if (sig[0] == 'L' || sig[0] == '[') return 'L';
    return sig[0];
}

// ============================================================================
//  方法调用 fallback：通过 jvm.dll 导出的 JVM_InvokeMethod
//  JVM_InvokeMethod 不通过 JNI vtable（直接用 HotSpot 内部 JavaCalls）
//  即使 JNI vtable 被全盘拦截，仍能正常工作
// ============================================================================

// jvm.dll 导出函数类型
typedef jobject (JNICALL *JVM_InvokeMethod_t)(JNIEnv*, jobject method, jobject receiver, jobjectArray args);
typedef jobjectArray (JNICALL *JVM_GetClassDeclaredMethods_t)(JNIEnv*, jclass cls, jboolean publicOnly);
typedef jobject (JNICALL *JVM_NewInstance_t)(JNIEnv*, jobject cls);

static JVM_InvokeMethod_t g_jvm_InvokeMethod = nullptr;
static JVM_GetClassDeclaredMethods_t g_jvm_GetClassDeclaredMethods = nullptr;
static bool g_jvmExportsInited = false;

// 初始化 jvm.dll 导出函数
static void initJvmExports() {
    if (g_jvmExportsInited) return;
    g_jvmExportsInited = true;
    HMODULE jvmDll = GetModuleHandleW(L"jvm.dll");
    if (!jvmDll) {
        fprintf(stderr, "[LOS] NativeUnsafe: jvm.dll not found\n");
        return;
    }
    g_jvm_InvokeMethod = (JVM_InvokeMethod_t)GetProcAddress(jvmDll, "JVM_InvokeMethod");
    g_jvm_GetClassDeclaredMethods = (JVM_GetClassDeclaredMethods_t)GetProcAddress(jvmDll, "JVM_GetClassDeclaredMethods");
    fprintf(stderr, "[LOS] NativeUnsafe: jvm exports loaded (InvokeMethod=%p, GetDeclaredMethods=%p)\n",
            (void*)g_jvm_InvokeMethod, (void*)g_jvm_GetClassDeclaredMethods);
}

// Method 对象缓存（global ref）
struct MethodCacheKey {
    std::string className;
    std::string methodName;
    std::string sig;
    bool operator==(const MethodCacheKey& o) const {
        return className == o.className && methodName == o.methodName && sig == o.sig;
    }
};

struct MethodCacheKeyHash {
    size_t operator()(const MethodCacheKey& k) const {
        return std::hash<std::string>{}(k.className) ^
               (std::hash<std::string>{}(k.methodName) << 1) ^
               (std::hash<std::string>{}(k.sig) << 2);
    }
};

static std::unordered_map<MethodCacheKey, jobject, MethodCacheKeyHash> g_methodCache;

// 获取 Method 对象（优先缓存，其次 JVM_GetClassDeclaredMethods 遍历匹配）
// isStatic: true 查找静态方法，false 查找实例方法
// 返回 jobject（Method 对象，global ref），调用方不需要释放
static jobject getMethodObject(JNIEnv* env, jclass cls, const char* methodName, const char* sig, bool isStatic) {
    if (!env || !cls || !methodName || !sig) return nullptr;
    initJvmExports();

    std::string className = getClassInternalName(env, cls);
    MethodCacheKey key{className, methodName, sig};

    // 检查缓存
    {
        ensureFieldCacheLock();
        EnterCriticalSection(&g_fieldCacheLock);
        auto it = g_methodCache.find(key);
        jobject result = nullptr;
        if (it != g_methodCache.end()) {
            result = it->second;
        }
        LeaveCriticalSection(&g_fieldCacheLock);
        if (result) return result;
    }

    // 用 JVM_GetClassDeclaredMethods 获取 Method 数组（jvm.dll 导出，不通过 JNI vtable）
    if (!g_jvm_GetClassDeclaredMethods) return nullptr;

    jobjectArray methods = g_jvm_GetClassDeclaredMethods(env, cls, JNI_FALSE);
    if (!methods || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }

    jsize len = env->GetArrayLength(methods);
    jobject result = nullptr;

    // 获取 Method 类的字段 ID（用 JNI，如果失败用 NativeUnsafe 的字段访问）
    jclass methodClass = env->FindClass("java/lang/reflect/Method");
    jfieldID nameField = nullptr;
    jmethodID toStringMid = nullptr;
    if (methodClass) {
        nameField = env->GetFieldID(methodClass, "name", "Ljava/lang/String;");
        if (!nameField || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            nameField = nullptr;
        }
        // Method.toString 返回 "方法名(参数类型) 返回类型"，可以用来匹配签名
        toStringMid = env->GetMethodID(methodClass, "toString", "()Ljava/lang/String;");
        if (!toStringMid || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            toStringMid = nullptr;
        }
    }

    for (jsize i = 0; i < len && !result; i++) {
        jobject m = env->GetObjectArrayElement(methods, i);
        if (!m) continue;

        bool match = false;
        // 方式 1: 用 name 字段匹配方法名
        if (nameField) {
            jstring nameStr = (jstring)env->GetObjectField(m, nameField);
            if (nameStr) {
                const char* chars = env->GetStringUTFChars(nameStr, nullptr);
                if (chars && strcmp(chars, methodName) == 0) {
                    // 方法名匹配，进一步用 toString 验证签名
                    if (toStringMid) {
                        jstring tsStr = (jstring)env->CallObjectMethod(m, toStringMid);
                        if (tsStr) {
                            const char* tsChars = env->GetStringUTFChars(tsStr, nullptr);
                            if (tsChars) {
                                // 简单匹配：toString 包含 methodName 和 sig 的关键部分
                                // toString 格式: "public void methodName(int,float)"
                                // 我们只检查方法名匹配（签名验证太复杂，留给 JVM_InvokeMethod 处理）
                                match = true;
                                env->ReleaseStringUTFChars(tsStr, tsChars);
                            }
                            env->DeleteLocalRef(tsStr);
                        }
                    } else {
                        match = true;
                    }
                }
                if (chars) env->ReleaseStringUTFChars(nameStr, chars);
                env->DeleteLocalRef(nameStr);
            }
        }

        if (match) {
            result = env->NewGlobalRef(m);
        }
        env->DeleteLocalRef(m);
    }

    if (methodClass) env->DeleteLocalRef(methodClass);
    env->DeleteLocalRef(methods);

    if (result) {
        ensureFieldCacheLock();
        EnterCriticalSection(&g_fieldCacheLock);
        g_methodCache[key] = result;
        LeaveCriticalSection(&g_fieldCacheLock);
        fprintf(stderr, "[LOS] NativeUnsafe: cached method %s.%s%s\n",
                className.c_str(), methodName, sig);
    }
    return result;
}

// 通过 JVM_InvokeMethod 调用方法（绕过 JNI vtable）
// 返回 jobject（已装箱），失败返回 nullptr
static jobject invokeViaJVMInvokeMethod(JNIEnv* env, jobject obj, jclass cls,
                                        const char* methodName, const char* sig,
                                        jobjectArray args, bool isStatic) {
    if (!g_jvm_InvokeMethod) return nullptr;

    jobject methodObj = getMethodObject(env, cls, methodName, sig, isStatic);
    if (!methodObj) return nullptr;

    // JVM_InvokeMethod(JNIEnv* env, jobject method, jobject receiver, jobjectArray args)
    // 对静态方法，receiver 传 null
    jobject receiver = isStatic ? nullptr : obj;
    jobject result = g_jvm_InvokeMethod(env, methodObj, receiver, args);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return result;
}

// 从 jobject 拆箱为 jvalue（根据参数类型字符）
static jvalue nativeUnsafe_unbox(JNIEnv* env, jobject arg, char paramType) {
    jvalue v;
    memset(&v, 0, sizeof(v));
    if (arg == nullptr) { v.l = nullptr; return v; }
    switch (paramType) {
        case 'Z': {
            jclass cls = env->FindClass("java/lang/Boolean");
            jmethodID mid = env->GetMethodID(cls, "booleanValue", "()Z");
            v.z = env->CallBooleanMethod(arg, mid);
            env->DeleteLocalRef(cls); break;
        }
        case 'B': {
            jclass cls = env->FindClass("java/lang/Byte");
            jmethodID mid = env->GetMethodID(cls, "byteValue", "()B");
            v.b = env->CallByteMethod(arg, mid);
            env->DeleteLocalRef(cls); break;
        }
        case 'C': {
            jclass cls = env->FindClass("java/lang/Character");
            jmethodID mid = env->GetMethodID(cls, "charValue", "()C");
            v.c = env->CallCharMethod(arg, mid);
            env->DeleteLocalRef(cls); break;
        }
        case 'S': {
            jclass cls = env->FindClass("java/lang/Short");
            jmethodID mid = env->GetMethodID(cls, "shortValue", "()S");
            v.s = env->CallShortMethod(arg, mid);
            env->DeleteLocalRef(cls); break;
        }
        case 'I': {
            jclass cls = env->FindClass("java/lang/Integer");
            jmethodID mid = env->GetMethodID(cls, "intValue", "()I");
            v.i = env->CallIntMethod(arg, mid);
            env->DeleteLocalRef(cls); break;
        }
        case 'J': {
            jclass cls = env->FindClass("java/lang/Long");
            jmethodID mid = env->GetMethodID(cls, "longValue", "()J");
            v.j = env->CallLongMethod(arg, mid);
            env->DeleteLocalRef(cls); break;
        }
        case 'F': {
            jclass cls = env->FindClass("java/lang/Float");
            jmethodID mid = env->GetMethodID(cls, "floatValue", "()F");
            v.f = env->CallFloatMethod(arg, mid);
            env->DeleteLocalRef(cls); break;
        }
        case 'D': {
            jclass cls = env->FindClass("java/lang/Double");
            jmethodID mid = env->GetMethodID(cls, "doubleValue", "()D");
            v.d = env->CallDoubleMethod(arg, mid);
            env->DeleteLocalRef(cls); break;
        }
        default: v.l = arg;
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    return v;
}

// 装箱基本类型为 jobject
static jobject nativeUnsafe_box(JNIEnv* env, char returnType, jvalue v) {
    switch (returnType) {
        case 'V': return nullptr;
        case 'Z': {
            jclass cls = env->FindClass("java/lang/Boolean");
            jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(Z)Ljava/lang/Boolean;");
            return env->CallStaticObjectMethod(cls, mid, v.z);
        }
        case 'B': {
            jclass cls = env->FindClass("java/lang/Byte");
            jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(B)Ljava/lang/Byte;");
            return env->CallStaticObjectMethod(cls, mid, v.b);
        }
        case 'C': {
            jclass cls = env->FindClass("java/lang/Character");
            jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(C)Ljava/lang/Character;");
            return env->CallStaticObjectMethod(cls, mid, v.c);
        }
        case 'S': {
            jclass cls = env->FindClass("java/lang/Short");
            jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(S)Ljava/lang/Short;");
            return env->CallStaticObjectMethod(cls, mid, v.s);
        }
        case 'I': {
            jclass cls = env->FindClass("java/lang/Integer");
            jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(I)Ljava/lang/Integer;");
            return env->CallStaticObjectMethod(cls, mid, v.i);
        }
        case 'J': {
            jclass cls = env->FindClass("java/lang/Long");
            jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(J)Ljava/lang/Long;");
            return env->CallStaticObjectMethod(cls, mid, v.j);
        }
        case 'F': {
            jclass cls = env->FindClass("java/lang/Float");
            jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(F)Ljava/lang/Float;");
            return env->CallStaticObjectMethod(cls, mid, v.f);
        }
        case 'D': {
            jclass cls = env->FindClass("java/lang/Double");
            jmethodID mid = env->GetStaticMethodID(cls, "valueOf", "(D)Ljava/lang/Double;");
            return env->CallStaticObjectMethod(cls, mid, v.d);
        }
        default: return v.l;
    }
}

// 解析方法签名中的参数类型字符（用于拆箱）
// sig 格式: "(params)return"，返回参数个数，paramTypes 输出参数类型
static int nativeUnsafe_parseParamTypes(const char* sig, char* paramTypes, int maxParams) {
    if (!sig || sig[0] != '(') return 0;
    int idx = 1, count = 0;
    while (sig[idx] != ')' && sig[idx] != '\0' && count < maxParams) {
        char c = sig[idx];
        if (c == 'L') {
            paramTypes[count++] = 'L'; // 对象类型
            while (sig[idx] != ';' && sig[idx] != '\0') idx++;
            if (sig[idx] == ';') idx++;
        } else if (c == '[') {
            paramTypes[count++] = '['; // 数组类型
            idx++;
            // 跳过数组元素的类型（可能是 L...; 或基本类型）
            if (sig[idx] == 'L') {
                while (sig[idx] != ';' && sig[idx] != '\0') idx++;
                if (sig[idx] == ';') idx++;
            } else {
                idx++;
            }
        } else {
            paramTypes[count++] = c; // 基本类型
            idx++;
        }
    }
    return count;
}

// 获取返回类型字符（签名最后一个类型）
static char nativeUnsafe_getReturnType(const char* sig) {
    if (!sig) return 'V';
    const char* p = strchr(sig, ')');
    if (!p || *p == '\0') return 'V';
    p++; // 跳过 ')'
    return *p;
}

// ===== 字段读写 native 实现 =====

extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getObjectField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName)
{
    if (!obj || !fieldName) return nullptr;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return nullptr;
    jclass objClass = env->GetObjectClass(obj);
    // 引用类型字段签名以 'L' 或 '[' 开头，先尝试通用匹配
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, nullptr);
    if (fid) {
        cacheFieldOffset(env, objClass, name, nullptr, fid);
        jobject result = env->GetObjectField(obj, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return result;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    // 第 3 层 fallback: 裸内存读取（通过缓存偏移）
    jvalue v = hs_getFieldByCache(env, obj, name, nullptr, 'L');
    return v.l;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putObjectField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName, jobject value)
{
    if (!obj || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, nullptr);
    if (fid) {
        cacheFieldOffset(env, objClass, name, nullptr, fid);
        env->SetObjectField(obj, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    // 第 3 层 fallback: 裸内存写入（通过缓存偏移）
    jvalue v; v.l = value;
    hs_setFieldByCache(env, obj, name, nullptr, 'L', v);
}

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getLongField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName)
{
    if (!obj || !fieldName) return 0;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return 0;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "J");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "J", fid);
        jlong result = env->GetLongField(obj, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return result;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    // 第 3 层 fallback: 裸内存读取
    return hs_getFieldByCache(env, obj, name, "J", 'J').j;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putLongField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName, jlong value)
{
    if (!obj || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "J");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "J", fid);
        env->SetLongField(obj, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    // 第 3 层 fallback: 裸内存写入
    jvalue v; v.j = value;
    hs_setFieldByCache(env, obj, name, "J", 'J', v);
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getIntField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName)
{
    if (!obj || !fieldName) return 0;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return 0;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "I");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "I", fid);
        jint result = env->GetIntField(obj, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return result;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    return hs_getFieldByCache(env, obj, name, "I", 'I').i;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putIntField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName, jint value)
{
    if (!obj || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "I");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "I", fid);
        env->SetIntField(obj, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    jvalue v; v.i = value;
    hs_setFieldByCache(env, obj, name, "I", 'I', v);
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getBooleanField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName)
{
    if (!obj || !fieldName) return JNI_FALSE;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return JNI_FALSE;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "Z");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "Z", fid);
        jboolean result = env->GetBooleanField(obj, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return result;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    return hs_getFieldByCache(env, obj, name, "Z", 'Z').z;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putBooleanField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName, jboolean value)
{
    if (!obj || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "Z");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "Z", fid);
        env->SetBooleanField(obj, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    jvalue v; v.z = value;
    hs_setFieldByCache(env, obj, name, "Z", 'Z', v);
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putShortField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName, jshort value)
{
    if (!obj || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "S");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "S", fid);
        env->SetShortField(obj, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    jvalue v; v.s = value;
    hs_setFieldByCache(env, obj, name, "S", 'S', v);
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putByteField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName, jbyte value)
{
    if (!obj || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "B");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "B", fid);
        env->SetByteField(obj, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    jvalue v; v.b = value;
    hs_setFieldByCache(env, obj, name, "B", 'B', v);
}

extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getFloatField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName)
{
    if (!obj || !fieldName) return 0.0f;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return 0.0f;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "F");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "F", fid);
        jfloat result = env->GetFloatField(obj, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return result;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    return hs_getFieldByCache(env, obj, name, "F", 'F').f;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putFloatField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName, jfloat value)
{
    if (!obj || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "F");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "F", fid);
        env->SetFloatField(obj, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    jvalue v; v.f = value;
    hs_setFieldByCache(env, obj, name, "F", 'F', v);
}

extern "C" JNIEXPORT jdouble JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getDoubleField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName)
{
    if (!obj || !fieldName) return 0.0;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return 0.0;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "D");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "D", fid);
        jdouble result = env->GetDoubleField(obj, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return result;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    return hs_getFieldByCache(env, obj, name, "D", 'D').d;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putDoubleField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName, jdouble value)
{
    if (!obj || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jclass objClass = env->GetObjectClass(obj);
    jfieldID fid = nativeUnsafe_findField(env, objClass, name, "D");
    if (fid) {
        cacheFieldOffset(env, objClass, name, "D", fid);
        env->SetDoubleField(obj, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->ReleaseStringUTFChars(fieldName, name);
        env->DeleteLocalRef(objClass);
        return;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(objClass);
    jvalue v; v.d = value;
    hs_setFieldByCache(env, obj, name, "D", 'D', v);
}

// ============================================================================
//  静态字段查找 + 读写（JVMTI + JNI 两层，无裸内存 fallback）
// ============================================================================

// 查找静态字段（JNI GetStaticFieldID，手动遍历父类）
static jfieldID nativeUnsafe_findStaticFieldJNI(JNIEnv* env, jclass startClass,
                                                 const char* fieldName,
                                                 const char* expectedSig) {
    if (!env || !startClass || !fieldName) return nullptr;
    jclass currentClass = (jclass)env->NewLocalRef(startClass);
    while (currentClass != nullptr) {
        jfieldID fid = env->GetStaticFieldID(currentClass, fieldName, expectedSig ? expectedSig : "");
        if (fid) {
            env->DeleteLocalRef(currentClass);
            return fid;
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        jclass superClass = env->GetSuperclass(currentClass);
        env->DeleteLocalRef(currentClass);
        currentClass = superClass;
    }
    return nullptr;
}

// 查找静态字段（JVMTI GetClassFields + GetFieldModifiers 检查 ACC_STATIC，JNI fallback）
static jfieldID nativeUnsafe_findStaticField(JNIEnv* env, jclass startClass,
                                              const char* fieldName,
                                              const char* expectedSig) {
    if (!env || !startClass || !fieldName) return nullptr;

    // 第 1 层：JVMTI（查找字段名匹配 + 检查 ACC_STATIC = 0x0008）
    if (g_jvmti) {
        jclass currentClass = (jclass)env->NewLocalRef(startClass);
        while (currentClass != nullptr) {
            jint count = 0;
            jfieldID* fields = nullptr;
            jvmtiError err = g_jvmti->GetClassFields(currentClass, &count, &fields);
            if (err == JVMTI_ERROR_NONE && fields != nullptr) {
                for (int i = 0; i < count; i++) {
                    char* name = nullptr;
                    char* signature = nullptr;
                    char* generic = nullptr;
                    err = g_jvmti->GetFieldName(currentClass, fields[i],
                                                &name, &signature, &generic);
                    if (err == JVMTI_ERROR_NONE && name != nullptr && signature != nullptr) {
                        bool nameMatch = (strcmp(name, fieldName) == 0);
                        bool sigMatch = (expectedSig == nullptr ||
                                         strcmp(signature, expectedSig) == 0);
                        if (nameMatch && sigMatch) {
                            jint mods = 0;
                            err = g_jvmti->GetFieldModifiers(currentClass, fields[i], &mods);
                            if (err == JVMTI_ERROR_NONE && (mods & 0x0008)) { // ACC_STATIC
                                jfieldID result = fields[i];
                                g_jvmti->Deallocate((unsigned char*)name);
                                g_jvmti->Deallocate((unsigned char*)signature);
                                if (generic) g_jvmti->Deallocate((unsigned char*)generic);
                                g_jvmti->Deallocate((unsigned char*)fields);
                                env->DeleteLocalRef(currentClass);
                                return result;
                            }
                        }
                        g_jvmti->Deallocate((unsigned char*)name);
                        g_jvmti->Deallocate((unsigned char*)signature);
                        if (generic) g_jvmti->Deallocate((unsigned char*)generic);
                    }
                }
                g_jvmti->Deallocate((unsigned char*)fields);
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
            jclass superClass = env->GetSuperclass(currentClass);
            env->DeleteLocalRef(currentClass);
            currentClass = superClass;
        }
    }

    // 第 2 层：JNI GetStaticFieldID
    if (expectedSig) {
        jfieldID fid = nativeUnsafe_findStaticFieldJNI(env, startClass, fieldName, expectedSig);
        if (fid) return fid;
    } else {
        static const char* commonSigs[] = {
            "Ljava/lang/Object;", "Ljava/lang/String;",
            "I", "J", "Z", "F", "D", "B", "C", "S", nullptr
        };
        for (int i = 0; commonSigs[i] != nullptr; i++) {
            jfieldID fid = nativeUnsafe_findStaticFieldJNI(env, startClass, fieldName, commonSigs[i]);
            if (fid) return fid;
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }

    return nullptr;
}

// ===== 静态字段读写 native 实现 =====

extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getObjectStaticField(
    JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName)
{
    if (!targetClass || !fieldName) return nullptr;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return nullptr;
    jfieldID fid = nativeUnsafe_findStaticField(env, targetClass, name, nullptr);
    jobject result = nullptr;
    if (fid) {
        result = env->GetStaticObjectField(targetClass, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putObjectStaticField(
    JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName, jobject value)
{
    if (!targetClass || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jfieldID fid = nativeUnsafe_findStaticField(env, targetClass, name, nullptr);
    if (fid) {
        env->SetStaticObjectField(targetClass, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getLongStaticField(
    JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName)
{
    if (!targetClass || !fieldName) return 0;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return 0;
    jfieldID fid = nativeUnsafe_findStaticField(env, targetClass, name, "J");
    jlong result = 0;
    if (fid) {
        result = env->GetStaticLongField(targetClass, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putLongStaticField(
    JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName, jlong value)
{
    if (!targetClass || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jfieldID fid = nativeUnsafe_findStaticField(env, targetClass, name, "J");
    if (fid) {
        env->SetStaticLongField(targetClass, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getIntStaticField(
    JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName)
{
    if (!targetClass || !fieldName) return 0;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return 0;
    jfieldID fid = nativeUnsafe_findStaticField(env, targetClass, name, "I");
    jint result = 0;
    if (fid) {
        result = env->GetStaticIntField(targetClass, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putIntStaticField(
    JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName, jint value)
{
    if (!targetClass || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jfieldID fid = nativeUnsafe_findStaticField(env, targetClass, name, "I");
    if (fid) {
        env->SetStaticIntField(targetClass, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getBooleanStaticField(
    JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName)
{
    if (!targetClass || !fieldName) return JNI_FALSE;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return JNI_FALSE;
    jfieldID fid = nativeUnsafe_findStaticField(env, targetClass, name, "Z");
    jboolean result = JNI_FALSE;
    if (fid) {
        result = env->GetStaticBooleanField(targetClass, fid);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putBooleanStaticField(
    JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName, jboolean value)
{
    if (!targetClass || !fieldName) return;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return;
    jfieldID fid = nativeUnsafe_findStaticField(env, targetClass, name, "Z");
    if (fid) {
        env->SetStaticBooleanField(targetClass, fid, value);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// ===== 方法调用 native 实现 =====

extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_invokeMethod(
    JNIEnv* env, jclass cls, jobject obj, jstring methodName, jstring sig, jobjectArray args)
{
    if (!obj || !methodName || !sig) return nullptr;
    const char* name = env->GetStringUTFChars(methodName, nullptr);
    const char* sigStr = env->GetStringUTFChars(sig, nullptr);
    if (!name || !sigStr) {
        if (name) env->ReleaseStringUTFChars(methodName, name);
        if (sigStr) env->ReleaseStringUTFChars(sig, sigStr);
        return nullptr;
    }

    jclass objClass = env->GetObjectClass(obj);

    // 解析参数类型和返回类型（在释放 sigStr 之前完成）
    char paramTypes[32];
    int paramCount = nativeUnsafe_parseParamTypes(sigStr, paramTypes, 32);
    char returnType = nativeUnsafe_getReturnType(sigStr);

    // 第 1 层：JNI GetMethodID + CallXXXMethodA（搜索父类）
    jmethodID mid = env->GetMethodID(objClass, name, sigStr);
    if (!mid) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        jclass superClass = env->GetSuperclass(objClass);
        while (superClass != nullptr && !mid) {
            mid = env->GetMethodID(superClass, name, sigStr);
            if (!mid && env->ExceptionCheck()) env->ExceptionClear();
            if (!mid) {
                jclass next = env->GetSuperclass(superClass);
                env->DeleteLocalRef(superClass);
                superClass = next;
            }
        }
        if (superClass) env->DeleteLocalRef(superClass);
    }

    if (mid) {
        int argCount = (args != nullptr) ? env->GetArrayLength(args) : 0;
        if (paramCount == argCount) {
            jvalue* vals = nullptr;
            if (paramCount > 0) {
                vals = new jvalue[paramCount];
                for (int i = 0; i < paramCount; i++) {
                    jobject arg = env->GetObjectArrayElement(args, i);
                    vals[i] = nativeUnsafe_unbox(env, arg, paramTypes[i]);
                    if (arg) env->DeleteLocalRef(arg);
                }
            }
            jvalue retVal;
            memset(&retVal, 0, sizeof(retVal));
            switch (returnType) {
                case 'V': env->CallVoidMethodA(obj, mid, vals); break;
                case 'Z': retVal.z = env->CallBooleanMethodA(obj, mid, vals); break;
                case 'B': retVal.b = env->CallByteMethodA(obj, mid, vals); break;
                case 'C': retVal.c = env->CallCharMethodA(obj, mid, vals); break;
                case 'S': retVal.s = env->CallShortMethodA(obj, mid, vals); break;
                case 'I': retVal.i = env->CallIntMethodA(obj, mid, vals); break;
                case 'J': retVal.j = env->CallLongMethodA(obj, mid, vals); break;
                case 'F': retVal.f = env->CallFloatMethodA(obj, mid, vals); break;
                case 'D': retVal.d = env->CallDoubleMethodA(obj, mid, vals); break;
                default: retVal.l = env->CallObjectMethodA(obj, mid, vals); break;
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
            delete[] vals;
            env->ReleaseStringUTFChars(methodName, name);
            env->ReleaseStringUTFChars(sig, sigStr);
            env->DeleteLocalRef(objClass);
            return nativeUnsafe_box(env, returnType, retVal);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();

    // 第 2 层：JVM_InvokeMethod（jvm.dll 导出函数，绕过 JNI vtable）
    // args 数组直接传给 JVM_InvokeMethod（它内部会拆箱）
    jobject result = invokeViaJVMInvokeMethod(env, obj, objClass, name, sigStr, args, false);

    env->ReleaseStringUTFChars(methodName, name);
    env->ReleaseStringUTFChars(sig, sigStr);
    env->DeleteLocalRef(objClass);

    if (result) return result;
    return nativeUnsafe_box(env, returnType, jvalue{}); // 失败返回默认值
}

extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_invokeStatic(
    JNIEnv* env, jclass cls, jclass targetClass, jstring methodName, jstring sig, jobjectArray args)
{
    if (!targetClass || !methodName || !sig) return nullptr;
    const char* name = env->GetStringUTFChars(methodName, nullptr);
    const char* sigStr = env->GetStringUTFChars(sig, nullptr);
    if (!name || !sigStr) {
        if (name) env->ReleaseStringUTFChars(methodName, name);
        if (sigStr) env->ReleaseStringUTFChars(sig, sigStr);
        return nullptr;
    }

    char paramTypes[32];
    int paramCount = nativeUnsafe_parseParamTypes(sigStr, paramTypes, 32);
    char returnType = nativeUnsafe_getReturnType(sigStr);

    // 第 1 层：JNI GetStaticMethodID + CallStaticXXXMethodA
    jmethodID mid = env->GetStaticMethodID(targetClass, name, sigStr);
    if (!mid && env->ExceptionCheck()) env->ExceptionClear();

    if (mid) {
        int argCount = (args != nullptr) ? env->GetArrayLength(args) : 0;
        if (paramCount == argCount) {
            jvalue* vals = nullptr;
            if (paramCount > 0) {
                vals = new jvalue[paramCount];
                for (int i = 0; i < paramCount; i++) {
                    jobject arg = env->GetObjectArrayElement(args, i);
                    vals[i] = nativeUnsafe_unbox(env, arg, paramTypes[i]);
                    if (arg) env->DeleteLocalRef(arg);
                }
            }
            jvalue retVal;
            memset(&retVal, 0, sizeof(retVal));
            switch (returnType) {
                case 'V': env->CallStaticVoidMethodA(targetClass, mid, vals); break;
                case 'Z': retVal.z = env->CallStaticBooleanMethodA(targetClass, mid, vals); break;
                case 'B': retVal.b = env->CallStaticByteMethodA(targetClass, mid, vals); break;
                case 'C': retVal.c = env->CallStaticCharMethodA(targetClass, mid, vals); break;
                case 'S': retVal.s = env->CallStaticShortMethodA(targetClass, mid, vals); break;
                case 'I': retVal.i = env->CallStaticIntMethodA(targetClass, mid, vals); break;
                case 'J': retVal.j = env->CallStaticLongMethodA(targetClass, mid, vals); break;
                case 'F': retVal.f = env->CallStaticFloatMethodA(targetClass, mid, vals); break;
                case 'D': retVal.d = env->CallStaticDoubleMethodA(targetClass, mid, vals); break;
                default: retVal.l = env->CallStaticObjectMethodA(targetClass, mid, vals); break;
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
            delete[] vals;
            env->ReleaseStringUTFChars(methodName, name);
            env->ReleaseStringUTFChars(sig, sigStr);
            return nativeUnsafe_box(env, returnType, retVal);
        }
    }
    if (env->ExceptionCheck()) env->ExceptionClear();

    // 第 2 层：JVM_InvokeMethod（receiver=null，绕过 JNI vtable）
    jobject result = invokeViaJVMInvokeMethod(env, nullptr, targetClass, name, sigStr, args, true);

    env->ReleaseStringUTFChars(methodName, name);
    env->ReleaseStringUTFChars(sig, sigStr);

    if (result) return result;
    return nativeUnsafe_box(env, returnType, jvalue{});
}

// ===== 实例分配 =====

extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_allocateInstance(
    JNIEnv* env, jclass cls, jclass targetClass)
{
    if (!targetClass) return nullptr;
    jobject result = env->AllocObject(targetClass);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}

// ===== 对象地址 + 裸内存 =====

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_objectAddress(
    JNIEnv* env, jclass cls, jobject obj)
{
    guard_rebind_capture(env, REBIND_IDX_NATIVEUNSAFE);  // NativeUnsafe.init() 的测试点：捕获类引用
    if (!obj) return 0;
    void* oop = *(void**)obj;
    return (jlong)oop;
}

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getLongAtAddress(
    JNIEnv* env, jclass cls, jlong address)
{
    if (address == 0) return 0;
    return *(jlong*)address;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putLongAtAddress(
    JNIEnv* env, jclass cls, jlong address, jlong value)
{
    if (address == 0) return;
    *(jlong*)address = value;
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_getIntAtAddress(
    JNIEnv* env, jclass cls, jlong address)
{
    if (address == 0) return 0;
    return *(jint*)address;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_putIntAtAddress(
    JNIEnv* env, jclass cls, jlong address, jint value)
{
    if (address == 0) return;
    *(jint*)address = value;
}

/**
 * 校验裸地址是否为已提交的可写内存（VirtualQuery）。
 * 用途：Java 侧把实体 long 字段当堆外指针写之前先校验——字段值可能只是
 * 盐/nonce/MAC 而非真实指针，盲写非规范地址（x64 高 17 位非 0）触发 #GP，
 * 直接 fatal 崩溃 JVM（2026-08-20 12:07 SetHealthItem 攻击 91 凋灵实测：
 * Unsafe_SetInt 的 mov [rsi],eax 写 0x54bc3a755d080f51 → #GP → hs_err 读地址 -1）。
 */
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_isWritableAddress(
    JNIEnv* env, jclass cls, jlong address)
{
    // x64 用户态规范地址：高 17 位必须为 0；另拒绝过小地址（含 0 页与 64KB 以下空洞）
    if (address < 0x10000 || (address & 0xFFFF800000000000ULL) != 0ULL) return JNI_FALSE;
    MEMORY_BASIC_INFORMATION mbi;
    if (VirtualQuery((LPCVOID)(uintptr_t)address, &mbi, sizeof(mbi)) == 0) return JNI_FALSE;
    if (mbi.State != MEM_COMMIT) return JNI_FALSE;
    DWORD protect = mbi.Protect & 0xFF;
    if (protect == PAGE_READWRITE || protect == PAGE_EXECUTE_READWRITE
        || protect == PAGE_WRITECOPY || protect == PAGE_EXECUTE_WRITECOPY) {
        return JNI_TRUE;
    }
    return JNI_FALSE;
}

// ============================================================================
// ===== NativeUnsafe 扩展：字段/方法枚举、签名查询、偏移读写、数组、byte 写 =====
// 全部基于已有 JVMTI 能力（GetClassFields/GetFieldName/GetClassMethods/
// GetMethodName + g_fieldOffsetCache），只差暴露成 Java API。
// ============================================================================

/** 枚举类（含父类链）的全部字段名。返回 String[]；JVMTI 不可用返回 null（Java 侧回退反射）。 */
extern "C" JNIEXPORT jobjectArray JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetDeclaredFieldNames(
        JNIEnv* env, jclass cls, jclass targetClass)
{
    if (!g_jvmti || !targetClass) return nullptr;
    std::vector<std::string> names;
    jclass current = (jclass)env->NewLocalRef(targetClass);
    while (current != nullptr) {
        jint count = 0;
        jfieldID* fields = nullptr;
        if (g_jvmti->GetClassFields(current, &count, &fields) == JVMTI_ERROR_NONE && fields) {
            for (int i = 0; i < count; i++) {
                char* name = nullptr;
                if (g_jvmti->GetFieldName(current, fields[i], &name, nullptr, nullptr)
                        == JVMTI_ERROR_NONE && name) {
                    names.push_back(name);
                    g_jvmti->Deallocate((unsigned char*)name);
                }
            }
            g_jvmti->Deallocate((unsigned char*)fields);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        jclass superClass = env->GetSuperclass(current);
        env->DeleteLocalRef(current);
        current = superClass;
    }
    if (names.empty()) return nullptr;
    jclass stringCls = env->FindClass("java/lang/String");
    if (!stringCls || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jobjectArray result = env->NewObjectArray((jsize)names.size(), stringCls, nullptr);
    if (!result || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); env->DeleteLocalRef(stringCls); return nullptr; }
    for (size_t i = 0; i < names.size(); i++) {
        jstring s = env->NewStringUTF(names[i].c_str());
        if (s) { env->SetObjectArrayElement(result, (jsize)i, s); env->DeleteLocalRef(s); }
    }
    env->DeleteLocalRef(stringCls);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}

/** 查询字段签名（JNI 形式，如 "I"、"Ljava/lang/String;"）。找不到返回 null。 */
extern "C" JNIEXPORT jstring JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetFieldSig(
        JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName)
{
    if (!g_jvmti || !targetClass || !fieldName) return nullptr;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return nullptr;
    jstring result = nullptr;
    jclass current = (jclass)env->NewLocalRef(targetClass);
    while (current != nullptr && !result) {
        jint count = 0;
        jfieldID* fields = nullptr;
        if (g_jvmti->GetClassFields(current, &count, &fields) == JVMTI_ERROR_NONE && fields) {
            for (int i = 0; i < count; i++) {
                char* fname = nullptr;
                char* sig = nullptr;
                if (g_jvmti->GetFieldName(current, fields[i], &fname, &sig, nullptr)
                        == JVMTI_ERROR_NONE && fname && sig) {
                    if (strcmp(fname, name) == 0) {
                        result = env->NewStringUTF(sig);
                        g_jvmti->Deallocate((unsigned char*)fname);
                        g_jvmti->Deallocate((unsigned char*)sig);
                        break;
                    }
                    g_jvmti->Deallocate((unsigned char*)fname);
                    g_jvmti->Deallocate((unsigned char*)sig);
                }
            }
            g_jvmti->Deallocate((unsigned char*)fields);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        jclass superClass = env->GetSuperclass(current);
        env->DeleteLocalRef(current);
        current = superClass;
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}

/** 枚举类（含父类链）的全部方法名（去重）。JVMTI 不可用返回 null。 */
extern "C" JNIEXPORT jobjectArray JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetDeclaredMethodNames(
        JNIEnv* env, jclass cls, jclass targetClass)
{
    if (!g_jvmti || !targetClass) return nullptr;
    std::vector<std::string> names;
    std::set<std::string> seen;
    jclass current = (jclass)env->NewLocalRef(targetClass);
    while (current != nullptr) {
        jint count = 0;
        jmethodID* methods = nullptr;
        if (g_jvmti->GetClassMethods(current, &count, &methods) == JVMTI_ERROR_NONE && methods) {
            for (int i = 0; i < count; i++) {
                char* name = nullptr;
                char* sig = nullptr;
                if (g_jvmti->GetMethodName(methods[i], &name, &sig, nullptr)
                        == JVMTI_ERROR_NONE && name) {
                    if (seen.insert(std::string(name)).second) {
                        names.push_back(name);
                    }
                    g_jvmti->Deallocate((unsigned char*)name);
                    if (sig) g_jvmti->Deallocate((unsigned char*)sig);
                }
            }
            g_jvmti->Deallocate((unsigned char*)methods);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        jclass superClass = env->GetSuperclass(current);
        env->DeleteLocalRef(current);
        current = superClass;
    }
    if (names.empty()) return nullptr;
    jclass stringCls = env->FindClass("java/lang/String");
    if (!stringCls || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jobjectArray result = env->NewObjectArray((jsize)names.size(), stringCls, nullptr);
    if (!result || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); env->DeleteLocalRef(stringCls); return nullptr; }
    for (size_t i = 0; i < names.size(); i++) {
        jstring s = env->NewStringUTF(names[i].c_str());
        if (s) { env->SetObjectArrayElement(result, (jsize)i, s); env->DeleteLocalRef(s); }
    }
    env->DeleteLocalRef(stringCls);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}

/** 查询字段偏移：先查 g_fieldOffsetCache，未命中则 findField 并缓存。失败返回 -1。 */
extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativeFieldOffset(
        JNIEnv* env, jclass cls, jclass targetClass, jstring fieldName)
{
    if (!targetClass || !fieldName) return -1;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return -1;
    int offset = getCachedFieldOffset(env, targetClass, name, nullptr);
    if (offset < 0) {
        jfieldID fid = nativeUnsafe_findField(env, targetClass, name, nullptr);
        if (fid) {
            cacheFieldOffset(env, targetClass, name, nullptr, fid);
            offset = getCachedFieldOffset(env, targetClass, name, nullptr);
        }
    }
    env->ReleaseStringUTFChars(fieldName, name);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return (jlong)offset;
}

/** 按偏移读对象字段（引用类型）。offset 来自 nativeFieldOffset。 */
extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetObjectAt(
        JNIEnv* env, jclass cls, jobject obj, jlong offset)
{
    if (!obj || offset < 0) return nullptr;
    void* oop = *(void**)obj;
    if (!oop) return nullptr;
    jobject* fieldPtr = (jobject*)((char*)oop + offset);
    jobject result = *fieldPtr;
    return result ? (jobject)env->NewLocalRef(result) : nullptr;
}

/** 按偏移写对象字段（引用类型）。 */
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativePutObjectAt(
        JNIEnv* env, jclass cls, jobject obj, jlong offset, jobject value)
{
    if (!obj || offset < 0) return;
    void* oop = *(void**)obj;
    if (!oop) return;
    jobject* fieldPtr = (jobject*)((char*)oop + offset);
    *fieldPtr = value ? (jobject)env->NewGlobalRef(value) : nullptr;
}

/** 堆外 byte 粒度写（offHeapZero 等攻击用；调用方需先 isWritableAddress 校验）。 */
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativePutByteAtAddress(
        JNIEnv* env, jclass cls, jlong address, jbyte value)
{
    if (address == 0) return;
    *(jbyte*)address = value;
}

/** 数组长度（对象数组）。 */
extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetArrayLength(
        JNIEnv* env, jclass cls, jarray array)
{
    if (!array) return -1;
    return env->GetArrayLength(array);
}

/** 读对象数组元素。 */
extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetObjectArrayElement(
        JNIEnv* env, jclass cls, jobjectArray array, jint index)
{
    if (!array || index < 0) return nullptr;
    return env->GetObjectArrayElement(array, index);
}

/** 写对象数组元素。 */
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_NativeUnsafe_nativePutObjectArrayElement(
        JNIEnv* env, jclass cls, jobjectArray array, jint index, jobject value)
{
    if (!array || index < 0) return;
    env->SetObjectArrayElement(array, index, value);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// ============================================================================
// ==================== GuardCore：自愈守护核心（实现区）====================
// ============================================================================
// 针对三大已知弱点：
//  ① hook 被摘除/绕过 → vtable/inline hook 周期校验 + 恢复重装（含本 DLL .text 自校验，
//     敌方 patch 本 DLL 的 hook 函数体同样会被检出并整段还原）
//  ② native 被从 JVM 清掉 → 周期 RegisterNatives 重绑定（抗 UnregisterNatives /
//     敌方 RegisterNatives 劫持），类引用经高频调用点捕获 + GetLoadedClasses 兜底扫描
//  ③ KlassPtr 守护失效 → 轮询层与 DR 层统一升级为 8 字节宽度无关比较/恢复，
//     DR0+DR1 双槽覆盖 klass 字段全部 8 字节（见 KlassPtr 区，本区只负责对抗 DR 清除）
//
// 性能约束：所有检查节流（默认 1s 周期，可配），哈希分块（64KB/tick），
// 线程枚举/GetThreadContext 无需挂起，RegisterNatives 每 2s 一次（53 个方法，微秒级）。
// 稳定性约束：watchdog 纯 Win32（无 JNI、无 JVM 锁依赖），所有检查 try/catch 包裹，
// 任何一步失败绝不让线程死亡 —— 它是整个原生防线的最后一道闸。

// ==================== hook 快照注册与自愈 ====================

static void guard_register_hook(const char* name, void* addr, const BYTE* pristine, int patchLen, bool mhManaged) {
    if (!name || !addr || patchLen <= 0 || patchLen > 16) return;
    int idx = -1;
    for (int i = 0; i < GUARD_HOOK_MAX; i++) {
        if (g_guardHooks[i].name && std::strcmp(g_guardHooks[i].name, name) == 0) { idx = i; break; }
    }
    if (idx < 0) {
        for (int i = 0; i < GUARD_HOOK_MAX; i++) {
            if (!g_guardHooks[i].name) { idx = i; break; }
        }
    }
    if (idx < 0) return;
    GuardHookEntry& e = g_guardHooks[idx];
    e.name = name;
    e.addr = (BYTE*)addr;
    std::memcpy(e.pristine, pristine, patchLen);
    std::memcpy(e.installed, (BYTE*)addr, patchLen);
    e.patchLen = patchLen;
    e.mhManaged = mhManaged;
    e.armed = true;
    e.expectedJumpTarget = guard_parse_jump_target((BYTE*)addr);
    e.lastTamperLogTick = 0;
    e.tamperLogSuppressed = 0;
    e.hookHwBpEligible = guard_hook_is_critical(name);
    e.hookHwBpArmed = false;
    e.hookHwBpSlot = -1;
    e.hookHwBpAddr = 0;
    e.hookHwBpLen = 0;
    e.hookHwBpHits = 0;
    e.hookHwBpLastRip = 0;
    e.hookPageEligible = e.hookHwBpEligible ? 1 : 0;
    e.hookPageHits = 0;
    e.hookPageLastRip = 0;
    // 全部字段写完后再发布（full barrier），watchdog 只在 count 内迭代。
    // 注意：只能增不能减（同名覆盖不能把 count 缩小，否则后面的条目被 watchdog 漏检）。
    if (idx + 1 > InterlockedCompareExchange(&g_guardHookCount, 0, 0)) {
        InterlockedExchange(&g_guardHookCount, idx + 1);
    }
    fprintf(stderr, "[LOS] GuardCore: hook '%s' at %p registered for self-heal\n", name, addr);
}

static void guard_hook_set_armed(const char* name, bool armed) {
    int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
    for (int i = 0; i < n; i++) {
        if (g_guardHooks[i].name && std::strcmp(g_guardHooks[i].name, name) == 0) {
            g_guardHooks[i].armed = armed;
            return;
        }
    }
}

// 解析常见 x64 inline hook 跳转的绝对目标（E9 rel32 / 48 B8 imm64+FF E0 / FF 25 [rip+disp]）
static uintptr_t guard_parse_jump_target(BYTE* p) {
    if (p[0] == 0xE9) {
        INT32 rel = *(INT32*)(p + 1);
        return (uintptr_t)(p + 5) + (INT64)rel;
    }
    if (p[0] == 0x48 && p[1] == 0xB8) {
        uintptr_t t = *(uintptr_t*)(p + 2);
        if (p[10] == 0xFF && p[11] == 0xE0) return t;
    }
    if (p[0] == 0xFF && p[1] == 0x25) {
        INT32 disp = *(INT32*)(p + 2);
        uintptr_t slot = (uintptr_t)(p + 6) + (INT64)disp;
        __try {
            return *(uintptr_t*)slot;
        } __except (EXCEPTION_EXECUTE_HANDLER) {
            return 0;
        }
    }
    return 0;
}

static bool guard_addr_in_self_module(uintptr_t addr) {
    if (!addr) return false;
    HMODULE mod = nullptr;
    if (!GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            (LPCSTR)addr, &mod)) return false;
    return is_self_module(mod);
}

static void guard_target_module_name(uintptr_t addr, char* out, size_t outSize) {
    if (!out || outSize == 0) return;
    std::strncpy(out, "<unknown>", outSize - 1);
    out[outSize - 1] = '\\0';
    if (!addr) {
        std::strncpy(out, "<no-target>", outSize - 1);
        out[outSize - 1] = '\\0';
        return;
    }
    HMODULE mod = nullptr;
    if (!GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            (LPCSTR)addr, &mod)) {
        std::strncpy(out, "<anonymous>", outSize - 1);
        out[outSize - 1] = '\\0';
        return;
    }
    char path[MAX_PATH] = {0};
    if (!GetModuleFileNameA(mod, path, MAX_PATH)) {
        std::strncpy(out, "<module>", outSize - 1);
        out[outSize - 1] = '\\0';
        return;
    }
    const char* base = std::strrchr(path, '\\\\');
    base = base ? base + 1 : path;
    std::strncpy(out, base, outSize - 1);
    out[outSize - 1] = '\\0';
}

static bool guard_hook_is_critical(const char* name) {
    if (!name) return false;
    return std::strcmp(name, "jvmRedefineClasses") == 0
        || std::strcmp(name, "jvmRetransformClasses") == 0
        || std::strcmp(name, "instrumentRedefineClasses0") == 0
        || std::strcmp(name, "instrumentRetransformClasses0") == 0;
}

static bool guard_hook_entry_intersects(const GuardHookEntry& e, uintptr_t address) {
    if (!e.addr || e.patchLen <= 0 || !address) return false;
    uintptr_t begin = (uintptr_t)e.addr;
    uintptr_t end = begin + (uintptr_t)e.patchLen;
    return address >= begin && address < end;
}

static int guard_hook_find_entry_by_address(uintptr_t address, bool pageWatch) {
    int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
    for (int i = 0; i < n; ++i) {
        bool eligible = pageWatch ? (g_guardHooks[i].hookPageEligible != 0)
                                  : g_guardHooks[i].hookHwBpEligible;
        if (eligible && guard_hook_entry_intersects(g_guardHooks[i], address)) return i;
    }
    return -1;
}

static int guard_hook_find_page(uintptr_t pageBase) {
    int n = InterlockedCompareExchange(&g_hookPageCount, 0, 0);
    for (int i = 0; i < n; ++i) {
        if (g_hookPages[i].pageBase == pageBase) return i;
    }
    return -1;
}

static bool guard_hook_page_set_guard(uintptr_t pageBase, bool enabled) {
    if (!pageBase) return false;
    int idx = guard_hook_find_page(pageBase);
    if (idx < 0) return false;
    HookPageWatchEntry& page = g_hookPages[idx];
    if (page.armed == enabled) return true;
    DWORD protect = page.baseProtect & ~PAGE_GUARD;
    if (protect == 0 || protect == PAGE_NOACCESS) return false;
    DWORD desired = enabled ? (protect | PAGE_GUARD) : protect;
    DWORD oldProtect = 0;
    if (!VirtualProtect((void*)page.pageBase, g_hookPageSystemInfo.dwPageSize, desired, &oldProtect)) return false;
    page.armed = enabled;
    return true;
}

static void guard_hook_page_suppress_range(BYTE* addr, SIZE_T len, bool rearm) {
    if (!g_hookPageWatchActive || !addr || len == 0 || g_hookPageSystemInfo.dwPageSize == 0) return;
    uintptr_t first = (uintptr_t)addr & ~((uintptr_t)g_hookPageSystemInfo.dwPageSize - 1);
    uintptr_t last = ((uintptr_t)addr + len - 1) & ~((uintptr_t)g_hookPageSystemInfo.dwPageSize - 1);
    for (uintptr_t page = first;; page += g_hookPageSystemInfo.dwPageSize) {
        guard_hook_page_set_guard(page, false);
        if (page == last) break;
    }
    if (rearm) {
        for (uintptr_t page = first;; page += g_hookPageSystemInfo.dwPageSize) {
            guard_hook_page_set_guard(page, true);
            if (page == last) break;
        }
    }
}

static bool guard_write_hook_bytes(GuardHookEntry& e, const BYTE* bytes) {
    if (!e.addr || !bytes || e.patchLen <= 0 || e.patchLen > 16) return false;
    bool pageSuppressed = g_hookPageWatchActive && !t_hookPagePending;
    if (pageSuppressed) {
        t_hookPageInternalWrite = true;
        guard_hook_page_suppress_range(e.addr, (SIZE_T)e.patchLen, false);
    }
    DWORD oldProtect = 0;
    bool ok = VirtualProtect(e.addr, e.patchLen, PAGE_EXECUTE_READWRITE, &oldProtect) != FALSE;
    if (ok) {
        std::memcpy(e.addr, bytes, e.patchLen);
        DWORD ignored = 0;
        VirtualProtect(e.addr, e.patchLen, oldProtect, &ignored);
        FlushInstructionCache(GetCurrentProcess(), e.addr, e.patchLen);
        ok = std::memcmp(e.addr, bytes, e.patchLen) == 0;
    }
    if (pageSuppressed) {
        guard_hook_page_suppress_range(e.addr, (SIZE_T)e.patchLen, true);
        t_hookPageInternalWrite = false;
    }
    return ok;
}

static bool guard_hook_watch_write_entry(GuardHookEntry& e) {
    if (!e.addr || !e.armed) return false;
    return guard_write_hook_bytes(e, e.installed);
}

static DWORD64 guard_hwbp_enable_bit(int slot) {
    return slot >= 0 && slot < 4 ? ((DWORD64)1 << (slot * 2)) : 0;
}

static DWORD64 guard_hwbp_control_bits(int slot) {
    if (slot < 0 || slot > 3) return 0;
    return ((DWORD64)1 << (16 + slot * 4)) | ((DWORD64)3 << (18 + slot * 4));
}

static void guard_hook_assign_hwbp_slots() {
    if (!g_cfgHookHwBp || !g_guardCoreOwner) return;
    int nextSlot = 2; // DR0/DR1 reserved for the optional Klass watcher; use DR2/DR3 only.
    int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
    for (int i = 0; i < n; ++i) {
        GuardHookEntry& e = g_guardHooks[i];
        if (!e.hookHwBpEligible || !e.addr || e.patchLen <= 0) continue;
        e.hookHwBpSlot = -1;
        e.hookHwBpArmed = false;
        e.hookHwBpAddr = 0;
        e.hookHwBpLen = 0;
        uintptr_t a = (uintptr_t)e.addr;
        if ((a & 3u) != 0 || nextSlot > 3) continue;
        e.hookHwBpSlot = nextSlot++;
        e.hookHwBpAddr = a;
        e.hookHwBpLen = 4; // one aligned sentinel; remaining bytes stay covered by polling/page watch.
    }
}

static bool guard_hook_apply_hwbp_thread(HANDLE hThread) {
    CONTEXT ctx;
    ZeroMemory(&ctx, sizeof(ctx));
    ctx.ContextFlags = CONTEXT_DEBUG_REGISTERS;
    if (!GetThreadContext(hThread, &ctx)) return false;
    bool changed = false;
    int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
    for (int i = 0; i < n; ++i) {
        GuardHookEntry& e = g_guardHooks[i];
        int slot = e.hookHwBpSlot;
        if (!e.hookHwBpEligible || slot < 2 || slot > 3 || !e.hookHwBpAddr) continue;
        DWORD64 enable = guard_hwbp_enable_bit(slot);
        DWORD64 currentAddr = slot == 2 ? ctx.Dr2 : ctx.Dr3;
        if (ctx.Dr7 & enable) {
            // A matching LOS breakpoint is already armed; any other owner keeps the slot.
            if (currentAddr == e.hookHwBpAddr
                && (ctx.Dr7 & guard_hwbp_control_bits(slot)) == guard_hwbp_control_bits(slot)) {
                e.hookHwBpArmed = true;
            }
            continue;
        }
        if (slot == 2) ctx.Dr2 = e.hookHwBpAddr;
        else ctx.Dr3 = e.hookHwBpAddr;
        ctx.Dr7 |= enable | guard_hwbp_control_bits(slot);
        e.hookHwBpArmed = true;
        changed = true;
    }
    if (!changed) return true;
    ctx.Dr6 = 0;
    return SetThreadContext(hThread, &ctx) != FALSE;
}

static void guard_hook_refresh_hwbp_threads() {
    if (!g_cfgHookHwBp || !g_guardCoreOwner) return;
    guard_hook_assign_hwbp_slots();
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    if (snap == INVALID_HANDLE_VALUE) return;
    DWORD pid = GetCurrentProcessId();
    DWORD selfTid = GetCurrentThreadId();
    THREADENTRY32 te;
    te.dwSize = sizeof(te);
    if (Thread32First(snap, &te)) {
        do {
            if (te.th32OwnerProcessID != pid || te.th32ThreadID == selfTid) continue;
            HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_SET_CONTEXT,
                                  FALSE, te.th32ThreadID);
            if (!h) continue;
            if (SuspendThread(h) != (DWORD)-1) {
                guard_hook_apply_hwbp_thread(h);
                ResumeThread(h);
            }
            CloseHandle(h);
        } while (Thread32Next(snap, &te));
    }
    CloseHandle(snap);
    InterlockedIncrement(&g_hookHwBpRefreshCount);
}

static void guard_hook_page_refresh() {
    if (!g_cfgHookPageWatch || !g_guardCoreOwner) return;
    if (g_hookPageSystemInfo.dwPageSize == 0) GetSystemInfo(&g_hookPageSystemInfo);
    if (g_hookPageSystemInfo.dwPageSize == 0) return;
    int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
    for (int i = 0; i < n; ++i) {
        GuardHookEntry& e = g_guardHooks[i];
        if (!e.hookPageEligible || !e.addr || e.patchLen <= 0) continue;
        MEMORY_BASIC_INFORMATION mbi;
        if (VirtualQuery(e.addr, &mbi, sizeof(mbi)) != sizeof(mbi)
            || mbi.State != MEM_COMMIT
            || !(mbi.Protect & (PAGE_EXECUTE | PAGE_EXECUTE_READ | PAGE_EXECUTE_READWRITE | PAGE_EXECUTE_WRITECOPY))) {
            e.hookPageEligible = 0;
            continue;
        }
        uintptr_t regionEnd = (uintptr_t)mbi.BaseAddress + (uintptr_t)mbi.RegionSize;
        uintptr_t entryEnd = (uintptr_t)e.addr + (uintptr_t)e.patchLen;
        uintptr_t pageMask = (uintptr_t)g_hookPageSystemInfo.dwPageSize - 1;
        uintptr_t pageBase = (uintptr_t)e.addr & ~pageMask;
        uintptr_t lastPage = (entryEnd - 1) & ~pageMask;
        if (entryEnd < (uintptr_t)e.addr || entryEnd > regionEnd || lastPage != pageBase) {
            // 当前页表只登记单页；跨页入口保留轮询兜底，避免只保护半段 Hook。
            e.hookPageEligible = 0;
            continue;
        }
        int pageIdx = guard_hook_find_page(pageBase);
        if (pageIdx < 0) {
            int count = InterlockedCompareExchange(&g_hookPageCount, 0, 0);
            if (count >= HOOK_PAGE_WATCH_MAX) continue;
            pageIdx = count;
            g_hookPages[pageIdx].pageBase = pageBase;
            g_hookPages[pageIdx].baseProtect = mbi.Protect & ~PAGE_GUARD;
            g_hookPages[pageIdx].armed = false;
            g_hookPages[pageIdx].entryMask = 0;
            InterlockedExchange(&g_hookPageCount, count + 1);
        }
        g_hookPages[pageIdx].entryMask |= (1L << i);
        e.hookPageEligible = 1;
    }
    int pageCount = InterlockedCompareExchange(&g_hookPageCount, 0, 0);
    bool any = false;
    for (int i = 0; i < pageCount; ++i) {
        if (g_hookPages[i].entryMask && guard_hook_page_set_guard(g_hookPages[i].pageBase, true)) any = true;
    }
    if (any) g_hookPageWatchActive = true;
}

static void guard_hook_watch_install_veh() {
    if (g_hookWatchVehHandle || !g_guardCoreOwner || (!g_cfgHookHwBp && !g_cfgHookPageWatch)) return;
    g_hookWatchVehHandle = AddVectoredExceptionHandler(1, guard_hook_watch_veh);
    if (!g_hookWatchVehHandle) {
        g_hookHwBpActive = false;
        g_hookPageWatchActive = false;
    }
}

static LONG CALLBACK guard_hook_watch_veh(PEXCEPTION_POINTERS ep) {
    if (!ep || !ep->ExceptionRecord || !ep->ContextRecord || !g_guardCoreOwner) return EXCEPTION_CONTINUE_SEARCH;
    CONTEXT* ctx = ep->ContextRecord;
    if (ep->ExceptionRecord->ExceptionCode == EXCEPTION_SINGLE_STEP) {
        DWORD64 completionRip = ctx->Rip;
        if (t_hookHwBpPendingMask) {
            ctx->EFlags = (ctx->EFlags & ~(DWORD64)0x100) | (t_hookHwBpSavedEflags & (DWORD64)0x100);
            ctx->Dr7 = t_hookHwBpSavedDr7;
            ctx->Dr6 = 0;
            LONG mask = t_hookHwBpPendingMask;
            t_hookHwBpPendingMask = 0;
            for (int slot = 2; slot <= 3; ++slot) {
                if (!(mask & (1L << slot))) continue;
                int entry = t_hookHwBpPendingEntry[slot];
                t_hookHwBpPendingEntry[slot] = -1;
                int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
                if (entry >= 0 && entry < n) {
                    GuardHookEntry& e = g_guardHooks[entry];
                    // 保留命中异常时记录的写入指令 RIP；单步完成 RIP 已经位于写入之后。
                    if (!e.hookHwBpLastRip) e.hookHwBpLastRip = completionRip;
                    if (guard_hook_watch_write_entry(e)) {
                        InterlockedIncrement(&e.hookHwBpHits);
                    }
                }
                if (entry >= 0 && entry < n && g_guardHooks[entry].hookHwBpSlot == slot) {
                    ctx->Dr7 |= guard_hwbp_enable_bit(slot) | guard_hwbp_control_bits(slot);
                }
            }
            return EXCEPTION_CONTINUE_EXECUTION;
        }
        if (t_hookPagePending) {
            ctx->EFlags = (ctx->EFlags & ~(DWORD64)0x100) | (t_hookPageSavedEflags & (DWORD64)0x100);
            ctx->Dr6 = 0;
            int entry = t_hookPagePendingEntry;
            bool writeEntry = t_hookPagePendingWrite;
            uintptr_t pageBase = t_hookPagePendingBase;
            t_hookPagePending = 0;
            t_hookPagePendingEntry = -1;
            t_hookPagePendingWrite = false;
            t_hookPagePendingBase = 0;
            if (writeEntry && entry >= 0 && entry < InterlockedCompareExchange(&g_guardHookCount, 0, 0)) {
                GuardHookEntry& e = g_guardHooks[entry];
                e.hookPageLastRip = e.hookPageLastRip ? e.hookPageLastRip : completionRip;
                if (guard_hook_watch_write_entry(e)) InterlockedIncrement(&e.hookPageHits);
            }
            if (pageBase) guard_hook_page_set_guard(pageBase, true);
            return EXCEPTION_CONTINUE_EXECUTION;
        }
        // HWBP 写命中：先暂时关闭 LOS 自己占用的 DR2/DR3，
        // 让当前写指令完成，再由上面的 pending 分支恢复入口字节。
        if (g_hookHwBpActive) {
            DWORD64 dr6 = ctx->Dr6;
            int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
            for (int slot = 2; slot <= 3; ++slot) {
                if (!(dr6 & ((DWORD64)1 << slot))) continue;
                int hitEntry = -1;
                DWORD64 slotAddress = slot == 2 ? ctx->Dr2 : ctx->Dr3;
                for (int i = 0; i < n; ++i) {
                    if (g_guardHooks[i].hookHwBpSlot == slot
                        && g_guardHooks[i].hookHwBpArmed
                        && slotAddress == (DWORD64)g_guardHooks[i].hookHwBpAddr) {
                        hitEntry = i;
                        break;
                    }
                }
                if (hitEntry < 0) continue;
                t_hookHwBpPendingMask |= (1L << slot);
                t_hookHwBpPendingEntry[slot] = hitEntry;
                g_guardHooks[hitEntry].hookHwBpLastRip = ctx->Rip;
                t_hookHwBpSavedDr7 = ctx->Dr7;
                t_hookHwBpSavedEflags = ctx->EFlags;
                ctx->Dr7 &= ~guard_hwbp_enable_bit(slot);
                ctx->Dr6 = 0;
                ctx->EFlags |= (DWORD64)0x100;
                return EXCEPTION_CONTINUE_EXECUTION;
            }
        }
        return EXCEPTION_CONTINUE_SEARCH;
    }
    if (ep->ExceptionRecord->ExceptionCode == EXCEPTION_GUARD_PAGE && g_hookPageWatchActive) {
        ULONG_PTR access = ep->ExceptionRecord->NumberParameters > 0 ? ep->ExceptionRecord->ExceptionInformation[0] : 0;
        uintptr_t fault = ep->ExceptionRecord->NumberParameters > 1 ? (uintptr_t)ep->ExceptionRecord->ExceptionInformation[1] : 0;
        uintptr_t pageBase = fault & ~((uintptr_t)g_hookPageSystemInfo.dwPageSize - 1);
        int pageIdx = guard_hook_find_page(pageBase);
        if (pageIdx < 0) return EXCEPTION_CONTINUE_SEARCH;
        g_hookPages[pageIdx].armed = false;
        // PAGE_GUARD 在异常发生时已经被系统清除。无论是取指、读取还是写入，
        // 都必须先用 TF 放行当前指令，不能在这里立即重新布防，否则当前指令会反复触发异常。
        int entry = guard_hook_find_entry_by_address(fault, true);
        bool externalWrite = access == 1 && entry >= 0 && !t_hookPageInternalWrite;
        t_hookPagePending = 1;
        t_hookPagePendingEntry = externalWrite ? entry : -1;
        t_hookPagePendingBase = pageBase;
        t_hookPagePendingWrite = externalWrite;
        t_hookPageSavedEflags = ctx->EFlags;
        if (externalWrite) {
            g_guardHooks[entry].hookPageLastRip = ctx->Rip;
            InterlockedIncrement(&g_hookPageFaultCount);
        }
        ctx->EFlags |= (DWORD64)0x100;
        return EXCEPTION_CONTINUE_EXECUTION;
    }
    return EXCEPTION_CONTINUE_SEARCH;
}

static void guard_hook_watch_report() {
    if (!g_cfgHookHwBp && !g_cfgHookPageWatch) return;
    static ULONGLONG lastReport = 0;
    ULONGLONG now = GetTickCount64();
    if (now - lastReport < 5000) return;
    lastReport = now;
    int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
    for (int i = 0; i < n; ++i) {
        GuardHookEntry& e = g_guardHooks[i];
        LONG hw = InterlockedCompareExchange(&e.hookHwBpHits, 0, 0);
        LONG pg = InterlockedCompareExchange(&e.hookPageHits, 0, 0);
        if (hw == 0 && pg == 0) continue;
        char moduleName[MAX_PATH];
        DWORD64 rip = e.hookHwBpLastRip ? e.hookHwBpLastRip : e.hookPageLastRip;
        guard_target_module_name((uintptr_t)rip, moduleName, sizeof(moduleName));
        fprintf(stderr, "[LOS] HookWatch: %s hwbp=%ld page=%ld writerRip=%p writerModule=%s\n",
                e.name ? e.name : "?", hw, pg, (void*)(uintptr_t)rip, moduleName);
    }
}

static void guard_hook_watch_refresh() {
    if (!g_guardCoreOwner || (!g_cfgHookHwBp && !g_cfgHookPageWatch)) return;
    guard_hook_watch_install_veh();
    if (g_cfgHookHwBp) {
        guard_hook_refresh_hwbp_threads();
        g_hookHwBpActive = true;
    }
    if (g_cfgHookPageWatch) guard_hook_page_refresh();
    guard_hook_watch_report();
}

static void guard_hook_watch_shutdown() {
    int n = InterlockedCompareExchange(&g_hookPageCount, 0, 0);
    for (int i = 0; i < n; ++i) guard_hook_page_set_guard(g_hookPages[i].pageBase, false);
    g_hookHwBpActive = false;
    g_hookPageWatchActive = false;
    if (g_hookWatchVehHandle) {
        RemoveVectoredExceptionHandler(g_hookWatchVehHandle);
        g_hookWatchVehHandle = nullptr;
    }
}

static void guard_heal_inline_hook(GuardHookEntry& e) {
    // 先判断当前入口是否仍然跳到 LOS；外部 Hook 可能使用匿名 relay，
    // 因此只有已知 LOS 模块或已记录 relay 才视为仍有效。
    uintptr_t currentTarget = guard_parse_jump_target(e.addr);
    if (guard_addr_in_self_module(currentTarget)) {
        std::memcpy(e.installed, e.addr, e.patchLen);
        e.expectedJumpTarget = currentTarget;
        return;
    }
    if (e.expectedJumpTarget != 0 && currentTarget == e.expectedJumpTarget) {
        std::memcpy(e.installed, e.addr, e.patchLen);
        return;
    }

    // 不再调用 MH_DisableHook/MH_EnableHook。那些调用会再次进入 MinHook
    // 的全局状态机，和正在重写入口的外部保护器互相覆盖，形成固定周期抖动。
    // installed 是在 MinHook 成功启用后保存的完整 LOS 跳转，直接恢复它即可；
    // MinHook 的 trampoline/relay 仍由本进程持有，调用链不需要重新创建。
    const bool restored = guard_write_hook_bytes(e, e.mhManaged ? e.installed : e.pristine);
    uintptr_t healedTarget = guard_parse_jump_target(e.addr);
    if (!restored || (e.mhManaged && !healedTarget)) {
        char moduleName[MAX_PATH];
        guard_target_module_name(currentTarget, moduleName, sizeof(moduleName));
        LONG64 now = (LONG64)GetTickCount64();
        LONG64 last = InterlockedCompareExchange64(&e.lastTamperLogTick, 0, 0);
        if (last == 0 || now - last >= 5000) {
            InterlockedExchange64(&e.lastTamperLogTick, now);
            fprintf(stderr, "[LOS] GuardCore: hook '%s' restore failed (target=%p module=%s)\\n",
                    e.name ? e.name : "?", (void*)currentTarget, moduleName);
        }
        return;
    }

    e.expectedJumpTarget = healedTarget;
    InterlockedIncrement(&g_guardHookTamperCount);
    LONG64 now = (LONG64)GetTickCount64();
    LONG64 last = InterlockedCompareExchange64(&e.lastTamperLogTick, 0, 0);
    if (last == 0 || now - last >= 1000) {
        LONG64 suppressed = InterlockedExchange(&e.tamperLogSuppressed, 0);
        InterlockedExchange64(&e.lastTamperLogTick, now);
        char moduleName[MAX_PATH];
        guard_target_module_name(currentTarget, moduleName, sizeof(moduleName));
        fprintf(stderr, "[LOS] GuardCore: hook '%s' overwritten by target=%p module=%s — LOS bytes restored (tamper=%ld, suppressed=%lld)\\n",
                e.name ? e.name : "?", (void*)currentTarget, moduleName,
                InterlockedCompareExchange(&g_guardHookTamperCount, 0, 0), (long long)suppressed);
    } else {
        InterlockedIncrement(&e.tamperLogSuppressed);
    }
}

static void guard_check_inline_hooks() {
    if (g_guardExitAllowing) return;   // LOS 合法退出进行中：exit hook 不重装
    int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
    for (int i = 0; i < n; i++) {
        GuardHookEntry& e = g_guardHooks[i];
        if (!e.armed || !e.addr || !e.name) continue;
        if (std::memcmp(e.addr, e.installed, e.patchLen) != 0) {
            guard_heal_inline_hook(e);
        }
    }
}

// ==================== vtable hook 校验与恢复 ====================

static void guard_heal_getenv_vtable() {
    if (!g_jvm || !g_orig_GetEnv) return;
    void** vt = *(void***)g_jvm;
    if (!vt || vt[6] == (void*)hooked_GetEnv) return;
    DWORD old;
    if (VirtualProtect(&vt[6], sizeof(void*), PAGE_READWRITE, &old)) {
        vt[6] = (void*)hooked_GetEnv;
        VirtualProtect(&vt[6], sizeof(void*), old, &old);
        g_getEnvHooked = true;
        InterlockedIncrement(&g_guardHookTamperCount);
        fprintf(stderr, "[LOS] GuardCore: GetEnv vtable[6] restored (unhook detected)\n");
    }
}

// 重打 jvmti vtable hook 指针（绝不重抓 g_orig_* —— 防敌方把假指针注入原始引用）
static void guard_repatch_jvmti_vtable(jvmtiEnv* env) {
    if (!env || !g_orig_jvmti_RedefineClasses) return;
    jvmtiInterface_1_* iface = *(jvmtiInterface_1_**)env;
    if (!iface) return;
    void** vtable = (void**)iface;
    DWORD oldProtect;
    if (!VirtualProtect(vtable, 256 * sizeof(void*), PAGE_READWRITE, &oldProtect)) return;
    iface->RedefineClasses    = (JvmtiRedefineClassesFn)hooked_jvmti_RedefineClasses;
    iface->RetransformClasses = (JvmtiRetransformClassesFn)hooked_jvmti_RetransformClasses;
    if (g_enhancedHooksInstalled > 0) {
        vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)]    = (void*)hooked_jvmti_SetEventNotificationMode;
        vtable[JVMTI_VT_IDX_OF(IsModifiableClass)]           = (void*)hooked_jvmti_IsModifiableClass;
        vtable[JVMTI_VT_IDX_OF(GetClassMethods)]             = (void*)hooked_jvmti_GetClassMethods;
        vtable[JVMTI_VT_IDX_OF(GetClassFields)]              = (void*)hooked_jvmti_GetClassFields;
        vtable[JVMTI_VT_IDX_OF(GetBytecodes)]                = (void*)hooked_jvmti_GetBytecodes;
        vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)]            = (void*)hooked_jvmti_GetLoadedClasses;
        vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)]       = (void*)hooked_jvmti_GetClassLoaderClasses;
        vtable[JVMTI_VT_IDX_OF(IterateOverHeap)]             = (void*)hooked_jvmti_IterateOverHeap;
        vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)] = (void*)hooked_jvmti_IterateOverInstancesOfClass;
    }
    VirtualProtect(vtable, 256 * sizeof(void*), oldProtect, &oldProtect);
}

static void guard_check_vtable_hooks() {
    guard_heal_getenv_vtable();
    if (g_jvmti && g_orig_jvmti_RedefineClasses) {
        jvmtiInterface_1_* iface = *(jvmtiInterface_1_**)g_jvmti;
        if (iface && iface->RedefineClasses != (JvmtiRedefineClassesFn)hooked_jvmti_RedefineClasses) {
            guard_repatch_jvmti_vtable(g_jvmti);
            InterlockedIncrement(&g_guardHookTamperCount);
            fprintf(stderr, "[LOS] GuardCore: main jvmti vtable restored (unhook detected)\n");
        }
    }
    if (g_eop_jvmti_env && g_orig_jvmti_RedefineClasses) {
        jvmtiInterface_1_* iface = *(jvmtiInterface_1_**)g_eop_jvmti_env;
        if (iface && iface->RedefineClasses != (JvmtiRedefineClassesFn)hooked_jvmti_RedefineClasses) {
            guard_repatch_jvmti_vtable(g_eop_jvmti_env);
            InterlockedIncrement(&g_guardHookTamperCount);
            fprintf(stderr, "[LOS] GuardCore: EOP jvmti vtable restored (unhook detected)\n");
        }
    }
}

// ==================== 本 DLL .text 完整性（防 hook 函数体被 patch）====================

static UINT64 guard_fnv1a(const BYTE* p, SIZE_T n, UINT64 h) {
    for (SIZE_T i = 0; i < n; i++) {
        h ^= p[i];
        h *= 1099511628211ULL;
    }
    return h;
}

static void guard_capture_self_text() {
    if (g_guardTextCaptured) return;
    HMODULE self = g_selfModule;
    if (!self) self = GetModuleHandleA("los_klass_guard_x64.dll");
    if (!self) return;
    BYTE* base = (BYTE*)self;
    __try {
        IMAGE_DOS_HEADER* dos = (IMAGE_DOS_HEADER*)base;
        if (dos->e_magic != IMAGE_DOS_SIGNATURE) return;
        IMAGE_NT_HEADERS* nt = (IMAGE_NT_HEADERS*)(base + dos->e_lfanew);
        if (nt->Signature != IMAGE_NT_SIGNATURE) return;
        IMAGE_SECTION_HEADER* sec = IMAGE_FIRST_SECTION(nt);
        for (int i = 0; i < nt->FileHeader.NumberOfSections; i++) {
            if ((sec[i].Characteristics & IMAGE_SCN_MEM_EXECUTE)
                && !(sec[i].Characteristics & IMAGE_SCN_MEM_WRITE)) {
                SIZE_T vs = sec[i].Misc.VirtualSize;
                if (vs == 0) vs = sec[i].SizeOfRawData;
                if (vs == 0 || vs > 0x4000000) continue;   // 上限 64MB，防御畸形头
                g_guardTextBase = (uintptr_t)base + sec[i].VirtualAddress;
                g_guardTextSize = vs;
                break;
            }
        }
    } __except (EXCEPTION_EXECUTE_HANDLER) {
        return;
    }
    if (!g_guardTextSize) return;
    g_guardTextBackup = (BYTE*)VirtualAlloc(nullptr, g_guardTextSize, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    if (!g_guardTextBackup) { g_guardTextSize = 0; return; }
    __try {
        std::memcpy(g_guardTextBackup, (const void*)g_guardTextBase, g_guardTextSize);
    } __except (EXCEPTION_EXECUTE_HANDLER) {
        VirtualFree(g_guardTextBackup, 0, MEM_RELEASE);
        g_guardTextBackup = nullptr;
        g_guardTextSize = 0;
        return;
    }
    g_guardTextHashBase = guard_fnv1a((const BYTE*)g_guardTextBase, g_guardTextSize, 1469598103934665603ULL);
    g_guardTextHashCur = 1469598103934665603ULL;   // FNV offset basis — 分块累计的起点必须与基线一致
    g_guardTextHashCursor = 0;
    g_guardTextCaptured = true;
    fprintf(stderr, "[LOS] GuardCore: .text captured (%p, %zu bytes, hash=0x%llx)\n",
            (void*)g_guardTextBase, (size_t)g_guardTextSize, (unsigned long long)g_guardTextHashBase);
}

// 分块哈希（64KB/tick）：整段校验一遍后若不一致 → 从内存备份整段还原
static void guard_text_integrity_chunk() {
    if (!g_guardTextCaptured) { guard_capture_self_text(); return; }
    const SIZE_T CHUNK = 65536;
    SIZE_T start = g_guardTextHashCursor;
    SIZE_T end = start + CHUNK;
    if (end > g_guardTextSize) end = g_guardTextSize;
    if (end > start) {
        g_guardTextHashCur = guard_fnv1a((const BYTE*)g_guardTextBase + start, end - start, g_guardTextHashCur);
        g_guardTextHashCursor = end;
    }
    if (g_guardTextHashCursor >= g_guardTextSize) {
        g_guardTextHashCursor = 0;
        if (g_guardTextHashCur != g_guardTextHashBase) {
            DWORD old;
            if (VirtualProtect((void*)g_guardTextBase, g_guardTextSize, PAGE_EXECUTE_READWRITE, &old)) {
                std::memcpy((void*)g_guardTextBase, g_guardTextBackup, g_guardTextSize);
                VirtualProtect((void*)g_guardTextBase, g_guardTextSize, old, &old);
                FlushInstructionCache(GetCurrentProcess(), (void*)g_guardTextBase, g_guardTextSize);
                InterlockedIncrement(&g_guardTextTamperCount);
                fprintf(stderr, "[LOS] GuardCore: .text TAMPERED — restored from backup (count=%ld)\n",
                        InterlockedCompareExchange(&g_guardTextTamperCount, 0, 0));
            }
        }
        g_guardTextHashCur = 1469598103934665603ULL;   // 新一轮分块累计：从 FNV offset basis 起算
    }
}

// ==================== 反调试 ====================

static void guard_check_debugger() {
    if (!g_cfgAntiDebug) return;
    static bool lastDetected = false;
    bool detected = false;

    BOOL remoteDbg = FALSE;
    if (CheckRemoteDebuggerPresent(GetCurrentProcess(), &remoteDbg) && remoteDbg) detected = true;

    typedef LONG (NTAPI* NtQIPFn)(HANDLE, ULONG, PVOID, ULONG, PULONG);
    static NtQIPFn pNtQIP = nullptr;
    if (!pNtQIP) {
        HMODULE ntdll = GetModuleHandleW(L"ntdll.dll");
        if (ntdll) pNtQIP = (NtQIPFn)GetProcAddress(ntdll, "NtQueryInformationProcess");
    }
    if (pNtQIP) {
        DWORD64 debugPort = 0; ULONG retLen = 0;
        if (pNtQIP(GetCurrentProcess(), 7 /*ProcessDebugPort*/, &debugPort, sizeof(debugPort), &retLen) >= 0
            && debugPort != 0) detected = true;
        HANDLE dbgObj = nullptr;
        if (pNtQIP(GetCurrentProcess(), 30 /*ProcessDebugObjectHandle*/, &dbgObj, sizeof(dbgObj), &retLen) >= 0
            && dbgObj != nullptr) detected = true;
    }

    if (detected && !lastDetected) {
        InterlockedIncrement(&g_guardDebugDetectCount);
        fprintf(stderr, "[LOS] GuardCore: DEBUGGER DETECTED (BeingDebugged/Port/ObjectHandle)\n");
    }
    lastDetected = detected;
}

static bool guard_dr_slot_active(DWORD64 dr7, int slot) {
    if (!(dr7 & ((DWORD64)1 << slot))) return false;
    DWORD64 rw = (dr7 >> (16 + slot * 4)) & 0x3;
    return rw != 0;
}

static void guard_check_threads() {
    if (!g_guardTextCaptured) return;   // 需要 .text 范围判断 DR 落点
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    if (snap == INVALID_HANDLE_VALUE) return;
    DWORD pid = GetCurrentProcessId();
    THREADENTRY32 te;
    te.dwSize = sizeof(te);
    bool foreignDrLogged = false;
    bool remoteThreadLogged = false;

    typedef LONG (NTAPI* NtQITFn)(HANDLE, LONG, PVOID, ULONG, PULONG);
    static NtQITFn pNtQIT = nullptr;
    if (!pNtQIT) {
        HMODULE ntdll = GetModuleHandleW(L"ntdll.dll");
        if (ntdll) pNtQIT = (NtQITFn)GetProcAddress(ntdll, "NtQueryInformationThread");
    }

    if (Thread32First(snap, &te)) {
        do {
            if (te.th32OwnerProcessID != pid) continue;
            HANDLE h = OpenThread(THREAD_GET_CONTEXT | THREAD_QUERY_INFORMATION, FALSE, te.th32ThreadID);
            if (!h) continue;

            // 1) 敌方 DR 硬件断点落在本 DLL .text（调试器 / 敌方 native 对我方代码下断）
            CONTEXT ctx;
            ZeroMemory(&ctx, sizeof(ctx));
            ctx.ContextFlags = CONTEXT_DEBUG_REGISTERS;
            if (GetThreadContext(h, &ctx)) {
                DWORD64 drs[4] = { ctx.Dr0, ctx.Dr1, ctx.Dr2, ctx.Dr3 };
                for (int s = 0; s < 4; s++) {
                    if (!guard_dr_slot_active(ctx.Dr7, s)) continue;
                    uintptr_t a = (uintptr_t)drs[s];
                    if (a >= g_guardTextBase && a < g_guardTextBase + g_guardTextSize) {
                        InterlockedIncrement(&g_guardForeignDrCount);
                        if (!foreignDrLogged) {
                            foreignDrLogged = true;
                            fprintf(stderr, "[LOS] GuardCore: hostile hardware breakpoint on our .text (DR%d=0x%llx, tid=%lu)\n",
                                    s, (unsigned long long)a, te.th32ThreadID);
                        }
                    }
                }
            }

            // 2) 模块外线程起始地址（shellcode 线程）
            if (pNtQIT) {
                void* start = nullptr; ULONG ret = 0;
                if (pNtQIT(h, 9 /*ThreadQuerySetWin32StartAddress*/, &start, sizeof(start), &ret) >= 0 && start) {
                    HMODULE m = nullptr;
                    if (!GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS
                                                | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                                            (LPCSTR)start, &m) || !m) {
                        InterlockedIncrement(&g_guardRemoteThreadCount);
                        if (!remoteThreadLogged) {
                            remoteThreadLogged = true;
                            fprintf(stderr, "[LOS] GuardCore: suspicious module-less thread start=0x%llx (tid=%lu)\n",
                                    (unsigned long long)(uintptr_t)start, te.th32ThreadID);
                        }
                    }
                }
            }
            CloseHandle(h);
        } while (Thread32Next(snap, &te));
    }
    CloseHandle(snap);
}

// ==================== JSNI poller 心跳监控（防挂起/被杀）====================

static void guard_check_poller_liveness() {
    static LONG64 lastBeat = -1;
    static ULONGLONG stallStart = 0;
    LONG64 beat = InterlockedCompareExchange64(&g_pollerHeartbeat, 0, 0);
    if (beat == lastBeat) {
        if (!stallStart) stallStart = GetTickCount64();
        if (GetTickCount64() - stallStart > 15000) {
            LONG respawns = InterlockedCompareExchange(&g_guardRespawnPollerCount, 0, 0);
            if (g_jsniPollerRunning && respawns < 3) {
                InterlockedIncrement(&g_guardRespawnPollerCount);
                g_jsniPollerRunning = false;
                start_jsni_poller();
                fprintf(stderr, "[LOS] GuardCore: JSNI poller stalled — respawned (count=%ld)\n", respawns + 1);
            }
            stallStart = GetTickCount64();
        }
    } else {
        lastBeat = beat;
        stallStart = 0;
    }
}

// ==================== watchdog 主循环 ====================

/**
 * GuardCore 进程级单实例选主。
 *
 * 同一 JVM 会因 service layer / transformer layer / 热重载等加载多份 native DLL。
 * 每份 DLL 的 g_orig_* 与 installed hook 字节基线彼此独立；若每份都跑 watchdog，
 * A 安装自己的 hook 后 B 会把它判作摘钩并反写，随后 A 再反写，形成无限自愈抖动。
 * 命名共享内存 CAS 让首个启用 native-guard 的实例持有 watchdog，其他实例保留 JNI
 * 导出与自身状态，但不参与全局 hook 自愈。DLL 在进程生命周期内不卸载，无需交还所有权。
 */
static bool guard_core_try_become_owner() {
    if (g_guardCoreOwner) return true;
    if (!g_guardCoreOwnerFlag) {
        g_guardCoreOwnerMap = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE,
                                                  0, sizeof(LONG), "LOS_GuardCore_Owner");
        if (!g_guardCoreOwnerMap) return false;
        DWORD createErr = GetLastError();
        g_guardCoreOwnerFlag = (volatile LONG*)MapViewOfFile(g_guardCoreOwnerMap, FILE_MAP_ALL_ACCESS,
                                                              0, 0, sizeof(LONG));
        if (!g_guardCoreOwnerFlag) return false;
        if (createErr != ERROR_ALREADY_EXISTS) {
            *const_cast<LONG*>(g_guardCoreOwnerFlag) = 0;
        }
    }
    LONG prev = InterlockedCompareExchange(const_cast<LONG*>(g_guardCoreOwnerFlag), 1, 0);
    g_guardCoreOwner = (prev == 0);
    return g_guardCoreOwner;
}

static DWORD WINAPI guard_watchdog_thread(LPVOID) {
    if (g_cfgAntiDebugHideThreads) {
        typedef LONG (NTAPI* NtSITFn)(HANDLE, LONG, PVOID, ULONG);
        HMODULE ntdll = GetModuleHandleW(L"ntdll.dll");
        if (ntdll) {
            NtSITFn pNtSIT = (NtSITFn)GetProcAddress(ntdll, "NtSetInformationThread");
            if (pNtSIT) pNtSIT(GetCurrentThread(), 17 /*ThreadHideFromDebugger*/, nullptr, 0);
        }
    }
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_ABOVE_NORMAL);
    guard_capture_self_text();
    fprintf(stderr, "[LOS] GuardCore: watchdog thread started (tid=%lu, interval=%dms)\n",
            GetCurrentThreadId(), (int)g_cfgGuardIntervalMs);
    UINT64 tick = 0;
    while (g_guardThreadRunning) {
            try {
                guard_check_vtable_hooks();       // 每 tick：vtable 摘除检测+恢复
                guard_check_inline_hooks();       // 每 tick：inline hook 字节校验+重装
                if ((tick % 2) == 0) guard_hook_watch_refresh(); // 实验性 HWBP/PAGE_GUARD 监视
                guard_check_poller_liveness();    // 每 tick：poller 心跳（15s 无心跳重生）
            guard_text_integrity_chunk();     // 每 tick：分块哈希 .text（整轮不一致→还原）
            if ((tick % 3) == 0) guard_check_debugger();   // 3s：反调试检测
            if ((tick % 5) == 0) guard_check_threads();    // 5s：敌方 DR / shellcode 线程
        } catch (...) {
            // watchdog 绝不允许死 —— 它是最后一道防线，异常静默吞掉下轮重试
        }
        InterlockedIncrement64(&g_guardAliveCounter);
        Sleep((DWORD)g_cfgGuardIntervalMs);
        tick++;
    }
    return 0;
}

static void guard_core_start() {
    if (!g_cfgNativeGuard) {
        fprintf(stderr, "[LOS] GuardCore: disabled by los.ini (native-guard=false)\n");
        return;
    }
    if (!guard_core_try_become_owner()) {
        fprintf(stderr, "[LOS] GuardCore: owner is another LOS instance, passive watchdog disabled\n");
        return;
    }
    if (g_guardThreadRunning) return;
    g_guardThreadRunning = true;
    g_guardThread = CreateThread(nullptr, 0, guard_watchdog_thread, nullptr, 0, nullptr);
    if (!g_guardThread) {
        g_guardThreadRunning = false;
        fprintf(stderr, "[LOS] GuardCore: watchdog thread creation FAILED\n");
    }
}

static void guard_core_stop() {
    g_guardThreadRunning = false;   // watchdog 在下一个 Sleep 边界自行退出
}

static void guard_core_allow_exit() {
    g_guardExitAllowing = true;
}

// ==================== native 重绑定（抗 UnregisterNatives / 劫持）====================

// 前向声明（nativeGetGuardStatus 实现在本区末尾）
extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetGuardStatus(JNIEnv* env, jclass cls);

static JNINativeMethod g_rebind_ts_methods[] = {
    {(char*)"nativeInitInstrumentationGuard", (char*)"([Ljava/lang/String;)Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeInitInstrumentationGuard},
    {(char*)"nativeRetryInstrNatives", (char*)"()Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeRetryInstrNatives},
    {(char*)"nativeGetEnvHookStatus", (char*)"()I", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeGetEnvHookStatus},
    {(char*)"nativeGetBlockedTransformCount", (char*)"()I", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeGetBlockedTransformCount},
    {(char*)"nativeRegisterOriginal", (char*)"(Ljava/lang/String;[B)V", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeRegisterOriginal},
    {(char*)"nativeGetLosRestoreCount", (char*)"()I", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeGetLosRestoreCount},
    {(char*)"nativeGetLosHookCalls", (char*)"()I", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeGetLosHookCalls},
    {(char*)"nativeGetLosBlockCount", (char*)"()I", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeGetLosBlockCount},
    {(char*)"nativeIsJarScanSucceeded", (char*)"()Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeIsJarScanSucceeded},
    {(char*)"nativeIsTampered", (char*)"(Ljava/lang/String;[B)Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeIsTampered},
    {(char*)"nativeRestore", (char*)"(Ljava/lang/String;)Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeRestore},
    {(char*)"nativeIsConfigHandled", (char*)"(Ljava/lang/String;)Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeIsConfigHandled},
    {(char*)"nativeGetConfig", (char*)"(Ljava/lang/String;)Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeGetConfig},
    {(char*)"nativeEnableAntiMethodHandle", (char*)"()Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeEnableAntiMethodHandle},
    {(char*)"nativeDefineAmhBridge", (char*)"([B)Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeDefineAmhBridge},
    {(char*)"nativeDefineBootClass", (char*)"(Ljava/lang/String;[B)Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeDefineBootClass},
    {(char*)"nativeDumpResolveBytecode", (char*)"(Ljava/lang/Class;)V", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeDumpResolveBytecode},
    {(char*)"nativeReplaceClass", (char*)"(Ljava/lang/Object;Ljava/lang/Class;)Z", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeReplaceClass},
    {(char*)"nativeGetObjectAddress", (char*)"(Ljava/lang/Object;)J", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeGetObjectAddress},
    {(char*)"nativeGetGuardStatus", (char*)"()J", (void*)&Java_com_lx_loveofszh_service_TransformService_nativeGetGuardStatus},
};

static JNINativeMethod g_rebind_nu_methods[] = {
    {(char*)"getObjectField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getObjectField},
    {(char*)"putObjectField", (char*)"(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putObjectField},
    {(char*)"getLongField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)J", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getLongField},
    {(char*)"putLongField", (char*)"(Ljava/lang/Object;Ljava/lang/String;J)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putLongField},
    {(char*)"getIntField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)I", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getIntField},
    {(char*)"putIntField", (char*)"(Ljava/lang/Object;Ljava/lang/String;I)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putIntField},
    {(char*)"getBooleanField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)Z", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getBooleanField},
    {(char*)"putBooleanField", (char*)"(Ljava/lang/Object;Ljava/lang/String;Z)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putBooleanField},
    {(char*)"putShortField", (char*)"(Ljava/lang/Object;Ljava/lang/String;S)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putShortField},
    {(char*)"putByteField", (char*)"(Ljava/lang/Object;Ljava/lang/String;B)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putByteField},
    {(char*)"getFloatField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)F", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getFloatField},
    {(char*)"putFloatField", (char*)"(Ljava/lang/Object;Ljava/lang/String;F)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putFloatField},
    {(char*)"getDoubleField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)D", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getDoubleField},
    {(char*)"putDoubleField", (char*)"(Ljava/lang/Object;Ljava/lang/String;D)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putDoubleField},
    {(char*)"getObjectStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getObjectStaticField},
    {(char*)"putObjectStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Object;)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putObjectStaticField},
    {(char*)"getLongStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;)J", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getLongStaticField},
    {(char*)"putLongStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;J)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putLongStaticField},
    {(char*)"getIntStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;)I", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getIntStaticField},
    {(char*)"putIntStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;I)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putIntStaticField},
    {(char*)"getBooleanStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;)Z", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getBooleanStaticField},
    {(char*)"putBooleanStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;Z)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putBooleanStaticField},
    {(char*)"invokeMethod", (char*)"(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_invokeMethod},
    {(char*)"invokeStatic", (char*)"(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_invokeStatic},
    {(char*)"allocateInstance", (char*)"(Ljava/lang/Class;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_allocateInstance},
    {(char*)"objectAddress", (char*)"(Ljava/lang/Object;)J", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_objectAddress},
    {(char*)"getLongAtAddress", (char*)"(J)J", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getLongAtAddress},
    {(char*)"putLongAtAddress", (char*)"(JJ)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putLongAtAddress},
    {(char*)"getIntAtAddress", (char*)"(J)I", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_getIntAtAddress},
    {(char*)"putIntAtAddress", (char*)"(JI)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_putIntAtAddress},
    {(char*)"isWritableAddress", (char*)"(J)Z", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_isWritableAddress},
    {(char*)"nativeGetDeclaredFieldNames", (char*)"(Ljava/lang/Class;)[Ljava/lang/String;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetDeclaredFieldNames},
    {(char*)"nativeGetFieldSig", (char*)"(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/String;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetFieldSig},
    {(char*)"nativeGetDeclaredMethodNames", (char*)"(Ljava/lang/Class;)[Ljava/lang/String;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetDeclaredMethodNames},
    {(char*)"nativeFieldOffset", (char*)"(Ljava/lang/Class;Ljava/lang/String;)J", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativeFieldOffset},
    {(char*)"nativeGetObjectAt", (char*)"(Ljava/lang/Object;J)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetObjectAt},
    {(char*)"nativePutObjectAt", (char*)"(Ljava/lang/Object;JLjava/lang/Object;)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativePutObjectAt},
    {(char*)"nativePutByteAtAddress", (char*)"(JB)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativePutByteAtAddress},
    {(char*)"nativeGetArrayLength", (char*)"(Ljava/lang/Object;)I", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetArrayLength},
    {(char*)"nativeGetObjectArrayElement", (char*)"(Ljava/lang/Object;I)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativeGetObjectArrayElement},
    {(char*)"nativePutObjectArrayElement", (char*)"(Ljava/lang/Object;ILjava/lang/Object;)V", (void*)&Java_com_lx_loveofszh_service_NativeUnsafe_nativePutObjectArrayElement},
};

static JNINativeMethod g_rebind_bridge_methods[] = {
    {(char*)"nativeDecrypt", (char*)"(Ljava/lang/String;[B)[B", (void*)&Java_com_lx_loveofszh_service_LOSNativeBridge_nativeDecrypt},
};

static JNINativeMethod g_rebind_earlywindow_methods[] = {
    {(char*)"nativeAllowExit", (char*)"(I)V", (void*)&Java_com_lx_loveofszh_service_LOSEarlyWindowProvider_nativeAllowExit},
};

static JNINativeMethod g_rebind_resdec_methods[] = {
    {(char*)"dec", (char*)"(Ljava/lang/String;[B)[B", (void*)&Java_com_lx_loveofszh_nativebridge_LosResDec_dec},
};

// ClientDeathPlayer 的 getHealth/getMaxHealth/isAlive 改为 native 方法：
// JVMTI RedefineClasses/RetransformClasses 不允许改变 native 修饰符，
// 因此 EOP 想 redefine 成 return 20.0f（native→非 native）会被 JVM 直接拒绝。
// 注意：方法名必须用 reobf 后的 SRG 名（getHealth→m_21223_, getMaxHealth→m_21233_, isAlive→m_6084_），
// 否则 RegisterNatives 匹配不到运行时方法 → UnsatisfiedLinkError。
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_ReClasses_Client_ClientDeathPlayer_m_21223_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 0.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_ReClasses_Client_ClientDeathPlayer_m_21233_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 0.0f;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_ReClasses_Client_ClientDeathPlayer_m_6084_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return JNI_FALSE;
}

extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_ReClasses_Server_ServerDeathPlayer_m_21223_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 0.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_ReClasses_Server_ServerDeathPlayer_m_21233_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 0.0f;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_ReClasses_Server_ServerDeathPlayer_m_6084_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return JNI_FALSE;
}

static JNINativeMethod g_rebind_cdp_methods[] = {
    {(char*)"m_21223_", (char*)"()F", (void*)&Java_com_lx_loveofszh_ReClasses_Client_ClientDeathPlayer_m_21223_},
    {(char*)"m_21233_", (char*)"()F", (void*)&Java_com_lx_loveofszh_ReClasses_Client_ClientDeathPlayer_m_21233_},
    {(char*)"m_6084_", (char*)"()Z", (void*)&Java_com_lx_loveofszh_ReClasses_Client_ClientDeathPlayer_m_6084_},
};

static JNINativeMethod g_rebind_sdp_methods[] = {
    {(char*)"m_21223_", (char*)"()F", (void*)&Java_com_lx_loveofszh_ReClasses_Server_ServerDeathPlayer_m_21223_},
    {(char*)"m_21233_", (char*)"()F", (void*)&Java_com_lx_loveofszh_ReClasses_Server_ServerDeathPlayer_m_21233_},
    {(char*)"m_6084_", (char*)"()Z", (void*)&Java_com_lx_loveofszh_ReClasses_Server_ServerDeathPlayer_m_6084_},
};

// ClientGodPlayer / ServerGodPlayer 的 getHealth/getMaxHealth 同样 native 化（满血 20.0f）
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_ReClasses_Client_ClientGodPlayer_m_21223_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 20.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_ReClasses_Client_ClientGodPlayer_m_21233_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 20.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_ReClasses_Server_ServerGodPlayer_m_21223_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 20.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_ReClasses_Server_ServerGodPlayer_m_21233_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 20.0f;
}

static JNINativeMethod g_rebind_cgp_methods[] = {
    {(char*)"m_21223_", (char*)"()F", (void*)&Java_com_lx_loveofszh_ReClasses_Client_ClientGodPlayer_m_21223_},
    {(char*)"m_21233_", (char*)"()F", (void*)&Java_com_lx_loveofszh_ReClasses_Client_ClientGodPlayer_m_21233_},
};

static JNINativeMethod g_rebind_sgp_methods[] = {
    {(char*)"m_21223_", (char*)"()F", (void*)&Java_com_lx_loveofszh_ReClasses_Server_ServerGodPlayer_m_21223_},
    {(char*)"m_21233_", (char*)"()F", (void*)&Java_com_lx_loveofszh_ReClasses_Server_ServerGodPlayer_m_21233_},
};

static volatile LONG g_rebindEntriesInited = 0;

static void guard_rebind_init_entries() {
    if (InterlockedCompareExchange(&g_rebindEntriesInited, 0, 0) != 0) return;
    RebindEntry& e0 = g_rebindEntries[REBIND_IDX_TRANSFORMSERVICE];
    e0.className = "com/lx/loveofszh/service/TransformService";
    e0.cls = nullptr; e0.methods = g_rebind_ts_methods;
    e0.methodCount = (jint)(sizeof(g_rebind_ts_methods) / sizeof(JNINativeMethod));
    e0.failCount = 0; e0.retryBackoff = 0; e0.scanMissCount = 0;

    RebindEntry& e1 = g_rebindEntries[REBIND_IDX_NATIVEUNSAFE];
    e1.className = "com/lx/loveofszh/service/NativeUnsafe";
    e1.cls = nullptr; e1.methods = g_rebind_nu_methods;
    e1.methodCount = (jint)(sizeof(g_rebind_nu_methods) / sizeof(JNINativeMethod));
    e1.failCount = 0; e1.retryBackoff = 0; e1.scanMissCount = 0;

    RebindEntry& e2 = g_rebindEntries[REBIND_IDX_LOSNATIVEBRIDGE];
    e2.className = "com/lx/loveofszh/service/LOSNativeBridge";
    e2.cls = nullptr; e2.methods = g_rebind_bridge_methods;
    e2.methodCount = (jint)(sizeof(g_rebind_bridge_methods) / sizeof(JNINativeMethod));
    e2.failCount = 0; e2.retryBackoff = 0; e2.scanMissCount = 0;

    RebindEntry& e3 = g_rebindEntries[REBIND_IDX_EARLYWINDOW];
    e3.className = "com/lx/loveofszh/service/LOSEarlyWindowProvider";
    e3.cls = nullptr; e3.methods = g_rebind_earlywindow_methods;
    e3.methodCount = (jint)(sizeof(g_rebind_earlywindow_methods) / sizeof(JNINativeMethod));
    e3.failCount = 0; e3.retryBackoff = 0; e3.scanMissCount = 0;

    RebindEntry& e4 = g_rebindEntries[REBIND_IDX_LOSRESDEC];
    e4.className = "com/lx/loveofszh/nativebridge/LosResDec";
    e4.cls = nullptr; e4.methods = g_rebind_resdec_methods;
    e4.methodCount = (jint)(sizeof(g_rebind_resdec_methods) / sizeof(JNINativeMethod));
    e4.failCount = 0; e4.retryBackoff = 0; e4.scanMissCount = 0;

    RebindEntry& e5 = g_rebindEntries[REBIND_IDX_CLIENTDEATHPLAYER];
    e5.className = "com/lx/loveofszh/ReClasses/Client/ClientDeathPlayer";
    e5.cls = nullptr; e5.methods = g_rebind_cdp_methods;
    e5.methodCount = (jint)(sizeof(g_rebind_cdp_methods) / sizeof(JNINativeMethod));
    e5.failCount = 0; e5.retryBackoff = 0; e5.scanMissCount = 0;

    RebindEntry& e6 = g_rebindEntries[REBIND_IDX_CLIENTGODPLAYER];
    e6.className = "com/lx/loveofszh/ReClasses/Client/ClientGodPlayer";
    e6.cls = nullptr; e6.methods = g_rebind_cgp_methods;
    e6.methodCount = (jint)(sizeof(g_rebind_cgp_methods) / sizeof(JNINativeMethod));
    e6.failCount = 0; e6.retryBackoff = 0; e6.scanMissCount = 0;

    RebindEntry& e7 = g_rebindEntries[REBIND_IDX_SERVERGODPLAYER];
    e7.className = "com/lx/loveofszh/ReClasses/Server/ServerGodPlayer";
    e7.cls = nullptr; e7.methods = g_rebind_sgp_methods;
    e7.methodCount = (jint)(sizeof(g_rebind_sgp_methods) / sizeof(JNINativeMethod));
    e7.failCount = 0; e7.retryBackoff = 0; e7.scanMissCount = 0;

    RebindEntry& e8 = g_rebindEntries[REBIND_IDX_SERVERDEATHPLAYER];
    e8.className = "com/lx/loveofszh/ReClasses/Server/ServerDeathPlayer";
    e8.cls = nullptr; e8.methods = g_rebind_sdp_methods;
    e8.methodCount = (jint)(sizeof(g_rebind_sdp_methods) / sizeof(JNINativeMethod));
    e8.failCount = 0; e8.retryBackoff = 0; e8.scanMissCount = 0;

    InterlockedExchange(&g_rebindEntriesInited, 1);   // full barrier 发布
}

static volatile LONG g_rebindLockInitFlag = 0;

static void guard_rebind_ensure_lock() {
    // CAS 单次初始化 — 并发捕获路径（多个 Java 线程首调）不允许两个线程同时 InitializeCriticalSection
    if (InterlockedCompareExchange(&g_rebindLockInitFlag, 1, 0) == 0) {
        InitializeCriticalSection(&g_rebindLock);
    }
}

// 高频调用点捕获：调用方类加载器上下文必然能解析自身类（无类加载器歧义）
static void guard_rebind_capture(JNIEnv* env, int idx) {
    if (!env || idx < 0 || idx >= REBIND_ENTRY_COUNT) return;
    guard_rebind_init_entries();
    RebindEntry& e = g_rebindEntries[idx];
    if (e.cls) return;
    guard_rebind_ensure_lock();
    EnterCriticalSection(&g_rebindLock);
    if (!e.cls) {
        jclass c = env->FindClass(e.className);
        if (c && !env->ExceptionCheck()) {
            jclass g = (jclass)env->NewGlobalRef(c);
            if (g) e.cls = g;
            env->DeleteLocalRef(c);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    LeaveCriticalSection(&g_rebindLock);
}

// 兜底扫描：类引用始终未捕获（对应 native 从未被调用）时用 GetLoadedClasses 全量查找
static void guard_rebind_scan_missing(JNIEnv* env, RebindEntry& e) {
    if (!g_jvmti || e.cls) return;
    jint count = 0;
    jclass* classes = nullptr;
    jvmtiError err = (g_orig_jvmti_GetLoadedClasses
            ? g_orig_jvmti_GetLoadedClasses(g_jvmti, &count, &classes)
            : g_jvmti->GetLoadedClasses(&count, &classes));
    if (err != JVMTI_ERROR_NONE || !classes) return;
    char expected[256];
    _snprintf_s(expected, sizeof(expected), _TRUNCATE, "L%s;", e.className);
    for (jint i = 0; i < count; i++) {
        char* sig = nullptr;
        if (g_jvmti->GetClassSignature(classes[i], &sig, nullptr) == JVMTI_ERROR_NONE && sig) {
            if (std::strcmp(sig, expected) == 0) {
                jclass g = (jclass)env->NewGlobalRef(classes[i]);
                if (g) e.cls = g;
                g_jvmti->Deallocate((unsigned char*)sig);
                break;
            }
            g_jvmti->Deallocate((unsigned char*)sig);
        }
    }
    g_jvmti->Deallocate((unsigned char*)classes);
}

// poller 线程每 5ms 调用；内部 2s 节流。RegisterNatives 幂等重注册，
// 直接覆盖敌方 UnregisterNatives 造成的空绑定与敌方 RegisterNatives 劫持。
static void guard_rebind_tick(JNIEnv* env) {
    if (!g_cfgNativeGuard) return;
    if (!env || !g_jvm) return;
    static int s_tick = 0;
    if (++s_tick < 400) return;   // 400 × 5ms = 2s
    s_tick = 0;

    guard_rebind_init_entries();
    guard_rebind_ensure_lock();

    for (int i = 0; i < REBIND_ENTRY_COUNT; i++) {
        RebindEntry& e = g_rebindEntries[i];
        if (InterlockedCompareExchange(&e.retryBackoff, 0, 0) != 0) {
            InterlockedDecrement(&e.retryBackoff);
            continue;
        }
        EnterCriticalSection(&g_rebindLock);
        jclass cls = e.cls;
        LeaveCriticalSection(&g_rebindLock);
        if (!cls) {
            // 未捕获：每 5 个 tick（10s）兜底扫描一次（ClientDeathPlayer 等 ModClassLoader 类
            // FindClass 用系统类加载器找不到，只能靠 GetLoadedClasses 兜底，故缩短到 10s）
            if (InterlockedIncrement(&e.scanMissCount) >= 5) {
                InterlockedExchange(&e.scanMissCount, 0);
                guard_rebind_scan_missing(env, e);
            }
            continue;
        }
        jint rc = env->RegisterNatives(cls, (JNINativeMethod*)e.methods, e.methodCount);
        if (rc == JNI_OK) {
            InterlockedIncrement(&g_guardRebindCount);
        } else {
            if (env->ExceptionCheck()) env->ExceptionClear();
            InterlockedIncrement(&e.failCount);
            InterlockedIncrement(&g_guardRebindFailCount);
            InterlockedExchange(&e.retryBackoff, 5);   // 5 × 2s = 10s 退避重试
            static volatile LONG s_logCount = 0;
            if (InterlockedIncrement(&s_logCount) <= 10) {
                fprintf(stderr, "[LOS] GuardCore: rebind FAILED for %s (rc=%d) — class possibly redefined by enemy\n",
                        e.className, (int)rc);
            }
        }
    }
}

// ==================== 守护状态查询（Java 层诊断）====================
// 返回打包计数器：
//   bits 48-55 rebindCount, 40-47 rebindFail, 32-39 remoteThread,
//   24-31 foreignDr, 16-23 debugDetect, 8-15 textTamper, 0-7 hookTamper
extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetGuardStatus(
    JNIEnv* env, jclass cls)
{
    guard_rebind_capture(env, REBIND_IDX_TRANSFORMSERVICE);
    return ((jlong)(InterlockedCompareExchange(&g_guardRebindCount, 0, 0) & 0xFF) << 48)
         | ((jlong)(InterlockedCompareExchange(&g_guardRebindFailCount, 0, 0) & 0xFF) << 40)
         | ((jlong)(InterlockedCompareExchange(&g_guardRemoteThreadCount, 0, 0) & 0xFF) << 32)
         | ((jlong)(InterlockedCompareExchange(&g_guardForeignDrCount, 0, 0) & 0xFF) << 24)
         | ((jlong)(InterlockedCompareExchange(&g_guardDebugDetectCount, 0, 0) & 0xFF) << 16)
         | ((jlong)(InterlockedCompareExchange(&g_guardTextTamperCount, 0, 0) & 0xFF) << 8)
         | (jlong)(InterlockedCompareExchange(&g_guardHookTamperCount, 0, 0) & 0xFF);
}
