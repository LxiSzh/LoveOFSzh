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
static bool g_cfgLoaded = false;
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
        fprintf(stderr, "[LOS] config loaded from: %s\n", foundPath.c_str());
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

    fprintf(stderr, "[LOS] config: disable-gdi=%d disable-window=%d bind-swap-buffers=%d\n",
        (int)g_cfgDisableGdi, (int)g_cfgDisableWindow, (int)g_cfgBindSwapBuffers);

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
// jvmtiInterface_1_ struct: spec#1=reserved[0], spec#2=SetEventNotificationMode[1], ..., spec#87=RedefineClasses[86], ..., spec#122=SetEventCallbacks[121], ..., spec#152=RetransformClasses[151]
#define JVMTI_VT_IDX_SetEventCallbacks    121
#define JVMTI_VT_IDX_RedefineClasses       86
#define JVMTI_VT_IDX_RetransformClasses   151

// Original jvmti function pointers
typedef jvmtiError (JNICALL *JvmtiSetEventCallbacksFn)(jvmtiEnv*, const jvmtiEventCallbacks*, jint);
typedef jvmtiError (JNICALL *JvmtiRedefineClassesFn)(jvmtiEnv*, jint, const jvmtiClassDefinition*);
typedef jvmtiError (JNICALL *JvmtiRetransformClassesFn)(jvmtiEnv*, jint, const jclass*);

static JvmtiSetEventCallbacksFn  g_orig_jvmti_SetEventCallbacks  = nullptr;
static JvmtiRedefineClassesFn    g_orig_jvmti_RedefineClasses    = nullptr;
static JvmtiRetransformClassesFn g_orig_jvmti_RetransformClasses = nullptr;

static volatile bool g_jvmtiVtableHooked = false;
static volatile LONG g_jvmtiSetEventCallbacksInterceptCount = 0;
static volatile LONG g_blockedRedefineCount = 0;
static volatile LONG g_blockedRetransformCount = 0;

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
static jfieldID g_jsni_normalRenderFlag = nullptr; // JSNI.normalRenderFlag 字段 ID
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

// ---- wglSwapBuffers hook ----
typedef BOOL (WINAPI *WglSwapBuffersFn)(HDC);
static WglSwapBuffersFn g_orig_wglSwapBuffers = nullptr;
static volatile bool g_swapBuffersHooked = false;
// 保存原始函数前几字节（用于 unhook-call-rehook）
static BYTE g_swap_orig_bytes[20];
static int g_swap_orig_patchLen = 0;
static BYTE* g_swap_orig_addr = nullptr;

// ---- JSNI forward declarations ----
static bool init_jsni(JNIEnv* env);
static void poll_jsni(JNIEnv* env);
static bool call_jsni_classload_hook(JNIEnv* env, jclass classBeingRedefined,
    jobject loader, const char* name, jobject protectionDomain,
    jint classDataLen, const unsigned char* classData,
    jint* outLen, unsigned char** outData);
static BOOL WINAPI hooked_wglSwapBuffers(HDC hdc);
static void JNICALL classFileLoadHook(jvmtiEnv* jvmti, JNIEnv* jni,
    jclass classBeingRedefined, jobject loader, const char* name,
    jobject protectionDomain, jint classDataLen, const unsigned char* classData,
    jint* newClassDataLen, unsigned char** newClassData);

// ---- JSNI command handlers ----
static void jsni_handle_ClassLoadHook(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_BindSwapBuffers(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_DefineClass(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_Return(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_ReturnLibAll(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RetransformClass(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RetransformClassLOS(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RetransformClassesLOSBatch(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RedefineClass(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_GetClassInstances(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_DisableWindow(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetDisableWindow(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_ReapplyMixinPro(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetEOPPresent(JNIEnv* env, jobjectArray args, jint argCount);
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
// 在指定 HDC 上用 GDI 绘制 LoveOFSzh 死亡界面（swap 之后调用，hdc 来自 wglSwapBuffers 参数）
static void drawDeathScreenGdiOnHdc(HDC hdc);
// DeathItem2 syscall+分层窗口覆盖层 — 激活时创建窗口+首次推送
static void deathOverlayActivate();
// 每帧检查窗口 rect 变化重推（由 hooked_wglSwapBuffers swap 后调用）
static void deathOverlayFrameUpdate();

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
        if (g_jvmti->GetLoadedClasses(&classCount, &classes) == JVMTI_ERROR_NONE) {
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

    if (!g_jsni_cmd || !g_jsni_args || !g_jsni_result) {
        return false;
    }

    // 获取 normalRenderFlag 字段 ID — poller 每次轮询读取此字段设置 g_inNormalRender
    // 替代 JSNI.request("SetNormalRender") 自旋等待和 RegisterNatives（后者导致 GC 崩溃）
    g_jsni_normalRenderFlag = env->GetStaticFieldID(g_jsniClass, "normalRenderFlag", "Z");
    if (!g_jsni_normalRenderFlag) {
        fprintf(stderr, "[LOS] init_jsni: GetStaticFieldID normalRenderFlag failed\n");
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
                                fprintf(stderr, "[LOS] init_jsni: JSNI class ClassLoader=%s\n", chars);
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
    fprintf(stderr, "[LOS] init_jsni: JSNI bridge ready\n");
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
            fprintf(stderr, "[LOS] poll_jsni: init_jsni failed (count=%d), g_jvmti=%p, JSNI class not loaded yet?\n",
                    initFailLogCount, (void*)g_jvmti);
        }
        return;
    }

    // 重入保护：如果当前线程正在处理 JSNI 命令，直接返回，避免 ClassFileLoadHook 递归
    if (g_poll_jsni_in_progress) return;

    // 读取 JSNI.normalRenderFlag 并同步到 g_inNormalRender（每 5ms 一次）
    // 替代 JSNI.request("SetNormalRender") 自旋等待 — Java 端直接写字段，poller 读取
    if (g_jsni_normalRenderFlag) {
        g_inNormalRender = env->GetStaticBooleanField(g_jsniClass, g_jsni_normalRenderFlag) == JNI_TRUE;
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
        if (pollerSeenLogCount < 20) {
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
                       std::strcmp(cmd, "RetransformClassesLOSBatch") == 0 ||
                       std::strcmp(cmd, "RedefineClass") == 0 ||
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

    // 重入保护 — 仅对会触发 classFileLoadHook 递归的命令生效
    // ReapplyMixinPro/RetransformClass/RetransformClassLOS: 调用 RetransformClasses → classFileLoadHook → poll_jsni → 无限递归
    // RedefineClass: 调用 RedefineClasses → classFileLoadHook → poll_jsni → RedefineClasses(失败) → 递归自然终止
    bool needsGuard = (std::strcmp(cmd, "ReapplyMixinPro") == 0 ||
                       std::strcmp(cmd, "RetransformClass") == 0 ||
                       std::strcmp(cmd, "RetransformClassLOS") == 0 ||
                       std::strcmp(cmd, "RetransformClassesLOSBatch") == 0);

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
            // flag 卡在 1 — 可能是上一次命令异常退出未清除。
            // 为了避免 Java 端永久自旋，强制清除 flag 并重试一次。
            fprintf(stderr, "[LOS] poll_jsni: g_jsniProcessingFlag stuck at 1, force-resetting for cmd='%s'\n", cmd);
            InterlockedExchange(const_cast<LONG*>(g_jsniProcessingFlag), 0);
            if (InterlockedCompareExchange(const_cast<LONG*>(g_jsniProcessingFlag), 1, 0) != 0) {
                env->ReleaseStringUTFChars(jcmd, cmd);
                return;
            }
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
        else if (std::strcmp(cmd, "RetransformClassesLOSBatch") == 0) {
            jsni_handle_RetransformClassesLOSBatch(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "RedefineClass") == 0) {
            jsni_handle_RedefineClass(env, jargs, argCount);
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

    while (g_jsniPollerRunning) {
        poll_jsni(env);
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

    // ---- 安装 wglSwapBuffers inline hook ----
    // 使用 unhook-call-rehook 策略（不用 trampoline），避免 RIP 相对寻址指令在跳板中失效
    if (!g_swapBuffersHooked) {
        HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
        if (opengl32) {
            g_orig_wglSwapBuffers = (WglSwapBuffersFn)GetProcAddress(opengl32, "wglSwapBuffers");
            if (g_orig_wglSwapBuffers) {
                BYTE* orig = (BYTE*)g_orig_wglSwapBuffers;
                int patchLen = 0;
                while (patchLen < 14) { patchLen += x64_insn_len(orig + patchLen); }

                // 保存原始字节（用于后续 unhook-call-rehook）
                std::memcpy(g_swap_orig_bytes, orig, patchLen);
                g_swap_orig_patchLen = patchLen;
                g_swap_orig_addr = orig;

                // 安装跳转到 hooked_wglSwapBuffers
                DWORD old;
                VirtualProtect(orig, 14, PAGE_EXECUTE_READWRITE, &old);
                orig[0] = 0xFF;
                orig[1] = 0x25;
                *(DWORD*)(orig + 2) = 0;
                *(BYTE**)(orig + 6) = (BYTE*)hooked_wglSwapBuffers;
                VirtualProtect(orig, 14, old, &old);

                g_swapBuffersHooked = true;
            }
        }
    }
}

/**
 * hooked_wglSwapBuffers — wglSwapBuffers 的 inline hook 处理函数。
 * 先调用 Java 回调，再用 unhook-call-rehook 调用原始函数。
 * 不使用 trampoline，避免 RIP 相对寻址指令在跳板中失效。
 */
static BOOL WINAPI hooked_wglSwapBuffers(HDC hdc) {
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

    jvmtiError err = g_jvmti->RetransformClasses(1, &cls);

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

    jvmtiError err = g_jvmti->RedefineClasses(1, &def);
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
 * GetClassInstances — 获取 JVM 中所有已加载的类。
 * args[0] = Class (用于创建结果数组的 Class 类型，通常传 Class.class)
 *
 * 返回 Class[] 数组。
 */
static void jsni_handle_GetClassInstances(JNIEnv* env, jobjectArray args, jint argCount) {
    if (!g_jvmti) return;

    jint classCount = 0;
    jclass* classes = nullptr;

    jvmtiError err = g_jvmti->GetLoadedClasses(&classCount, &classes);
    if (err != JVMTI_ERROR_NONE) return;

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
    if (g_jvmti->GetLoadedClasses(&classCount, &classes) != JVMTI_ERROR_NONE) {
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
        if (MH_CreateHook(glClearAddr, &hook_glClear, (LPVOID*)&g_orig_glClear) != MH_OK) {
            fprintf(stderr, "[LOS] SetRenderGuard: MH_CreateHook glClear failed\n");
            return;
        }
        if (MH_EnableHook(glClearAddr) != MH_OK) {
            fprintf(stderr, "[LOS] SetRenderGuard: MH_EnableHook glClear failed\n");
            return;
        }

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
                    fprintf(stderr, "[LOS] SetRenderGuard: glfwSwapBuffers hooked at %p\n", glfwSwapBuffersAddr);
                }
            }
        }

        g_renderGuardEnabled = true;
        fprintf(stderr, "[LOS] SetRenderGuard: enabled, GL 1.1 + ext + wglGetProcAddress + glfwSwapBuffers hooked\n");
    } else if (!enable && g_renderGuardEnabled) {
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
        // 激活：创建分层窗口 + 首次推送
        deathOverlayActivate();
    }
}

// ==================== DeathItem2 syscall + 分层窗口渲染器 ====================
// 独立 WS_EX_LAYERED|TOPMOST 窗口覆盖 MC，DIB 离屏渲染 + NtUserUpdateLayeredWindow
// 直接 syscall 推送，绕过 user32/win32u 用户态 hook。

static HWND g_deathHwnd = nullptr;          // 分层窗口句柄
static HDC  g_deathMemDC = nullptr;         // 持久离屏 DC
static HBITMAP g_deathDib = nullptr;        // 32-bit ARGB DIB
static void* g_deathBits = nullptr;         // DIB 像素数据
static int  g_deathW = 0, g_deathH = 0;     // DIB 尺寸
static RECT g_deathLastRect = {0,0,0,0};    // 上次 MC 窗口 rect（检测变化）
static void* g_pfnNtUserUpdateLayeredWindow = nullptr; // syscall stub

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

/**
 * 创建/确保分层窗口 + DIB 就绪，同步到 MC 客户区位置尺寸（不含标题栏）。
 * 返回 true 表示就绪（含 DIB 已渲染）。
 */
static bool deathEnsureOverlay(HWND mcHwnd) {
    if (!mcHwnd) return false;
    RECT rc;
    if (!deathGetMcClientRect(&rc)) return false;
    int w = rc.right - rc.left;
    int h = rc.bottom - rc.top;
    if (w <= 0 || h <= 0) return false;

    if (!g_deathHwnd) {
        // 创建分层顶层窗口 — 独立于 MC 窗口，MC 的 GDI hook 管不到
        g_deathHwnd = CreateWindowExA(
            WS_EX_LAYERED | WS_EX_TOPMOST | WS_EX_TRANSPARENT | WS_EX_NOACTIVATE,
            "Static", "", WS_POPUP,
            rc.left, rc.top, w, h, nullptr, nullptr, GetModuleHandleA(nullptr), nullptr);
        if (!g_deathHwnd) {
            fprintf(stderr, "[LOS] DeathOverlay: CreateWindowEx failed %lu\n", GetLastError());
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
 * 每帧检查 MC 客户区 rect 是否变化，变化则重建 DIB + 重推。
 * 由 hooked_wglSwapBuffers 在 swap 之后调用。
 */
static void deathOverlayFrameUpdate() {
    if (!g_deathItem2Active || !g_deathHwnd) return;
    RECT rc;
    if (!deathGetMcClientRect(&rc)) return;
    if (memcmp(&rc, &g_deathLastRect, sizeof(RECT)) != 0) {
        // 窗口移动/缩放 — 重建 DIB + 重推
        HWND mc = deathFindMcHwnd();
        deathEnsureOverlay(mc);
        deathPushViaSyscall();
    }
}

/** 激活时调用：解析 syscall + 创建窗口 + 首次推送 */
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
    jvmtiError err = g_jvmti->GetLoadedClasses(&classCount, &classes);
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
        jvmtiError err = g_jvmti->RetransformClasses(batchLen, modifiable.data() + i);
        if (err == JVMTI_ERROR_NONE) {
            successCount += batchLen;
        } else {
            lastErr = err;
            // 如果整批失败，尝试逐个 retransform 以最大化成功率
            for (jint j = i; j < batchEnd; j++) {
                jvmtiError singleErr = g_jvmti->RetransformClasses(1, &modifiable[j]);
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

static bool is_return_address_self(void* retAddr) {
    HMODULE callerModule = NULL;
    if (!GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)retAddr, &callerModule)) {
        return false;
    }
    return is_self_module(callerModule);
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
        if (!is_return_address_self(_ReturnAddress())) {
            if (!g_eop_jvmti_env) {
                g_eop_jvmti_env = (jvmtiEnv*)*penv;
            }
            patch_foreign_env_vtable((jvmtiEnv*)*penv);
        }
        if (is_return_address_hostile(_ReturnAddress())) {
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

static jvmtiError JNICALL hooked_jvmti_SetEventCallbacks(jvmtiEnv* env, const jvmtiEventCallbacks* callbacks, jint size) {
    if (callbacks && callbacks->ClassFileLoadHook && !is_return_address_self(_ReturnAddress())) {
        InterlockedIncrement(&g_jvmtiSetEventCallbacksInterceptCount);
        jvmtiEventCallbacks safeCallbacks = *callbacks;
        safeCallbacks.ClassFileLoadHook = nullptr;
        return g_orig_jvmti_SetEventCallbacks(env, &safeCallbacks, size);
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

static jvmtiError JNICALL hooked_jvmti_RedefineClasses(jvmtiEnv* env, jint count, const jvmtiClassDefinition* defs) {
    if (count <= 0) return g_orig_jvmti_RedefineClasses(env, count, defs);
    int nonLosCount = 0;
    for (int i = 0; i < count; i++) {
        if (!is_los_class(env, defs[i].klass)) nonLosCount++;
    }
    if (nonLosCount == count) return g_orig_jvmti_RedefineClasses(env, count, defs);
    InterlockedAdd(&g_blockedRedefineCount, count - nonLosCount);
    if (nonLosCount == 0) return JVMTI_ERROR_NONE;
    jvmtiClassDefinition* filtered = (jvmtiClassDefinition*)malloc(nonLosCount * sizeof(jvmtiClassDefinition));
    if (!filtered) return JVMTI_ERROR_OUT_OF_MEMORY;
    int idx = 0;
    for (int i = 0; i < count; i++) {
        if (!is_los_class(env, defs[i].klass)) filtered[idx++] = defs[i];
    }
    jvmtiError result = g_orig_jvmti_RedefineClasses(env, nonLosCount, filtered);
    free(filtered);
    return result;
}

static jvmtiError JNICALL hooked_jvmti_RetransformClasses(jvmtiEnv* env, jint count, const jclass* classes) {
    if (count <= 0) return g_orig_jvmti_RetransformClasses(env, count, classes);
    int nonLosCount = 0;
    for (int i = 0; i < count; i++) {
        if (!is_los_class(env, classes[i])) nonLosCount++;
    }
    if (nonLosCount == count) return g_orig_jvmti_RetransformClasses(env, count, classes);
    InterlockedAdd(&g_blockedRetransformCount, count - nonLosCount);
    if (nonLosCount == 0) return JVMTI_ERROR_NONE;
    jclass* filtered = (jclass*)malloc(nonLosCount * sizeof(jclass));
    if (!filtered) return JVMTI_ERROR_OUT_OF_MEMORY;
    int idx = 0;
    for (int i = 0; i < count; i++) {
        if (!is_los_class(env, classes[i])) filtered[idx++] = classes[i];
    }
    jvmtiError result = g_orig_jvmti_RetransformClasses(env, nonLosCount, filtered);
    free(filtered);
    return result;
}

static bool install_jvmti_vtable_hooks(jvmtiEnv* jvmti) {
    if (g_jvmtiVtableHooked || !jvmti) return false;
    void** vtable = *(void***)jvmti;
    if (!vtable) return false;

    g_orig_jvmti_SetEventCallbacks  = (JvmtiSetEventCallbacksFn) vtable[JVMTI_VT_IDX_SetEventCallbacks];
    g_orig_jvmti_RedefineClasses    = (JvmtiRedefineClassesFn)   vtable[JVMTI_VT_IDX_RedefineClasses];
    g_orig_jvmti_RetransformClasses = (JvmtiRetransformClassesFn)vtable[JVMTI_VT_IDX_RetransformClasses];

    DWORD oldProtect;
    if (!VirtualProtect(vtable, 152 * sizeof(void*), PAGE_READWRITE, &oldProtect)) {
        return false;
    }

    // 不再 hook SetEventCallbacks — 新策略（SOURCE 修改法）需要 EOP 的 ClassFileLoadHook
    // 正常注册，否则 EOP 内部状态崩溃（jvm.dll+0x6e6d39 getDeclaredMethods0）。
    vtable[JVMTI_VT_IDX_RedefineClasses]    = (void*)hooked_jvmti_RedefineClasses;
    vtable[JVMTI_VT_IDX_RetransformClasses] = (void*)hooked_jvmti_RetransformClasses;

    VirtualProtect(vtable, 152 * sizeof(void*), oldProtect, &oldProtect);
    g_jvmtiVtableHooked = true;
    return true;
}

static void patch_foreign_env_vtable(jvmtiEnv* env) {
    if (!env || !g_orig_jvmti_SetEventCallbacks) return;
    void** vtable = *(void***)env;
    if (!vtable) return;

    if (vtable[JVMTI_VT_IDX_RedefineClasses] == (void*)hooked_jvmti_RedefineClasses) return;

    DWORD oldProtect;
    if (!VirtualProtect(vtable, 152 * sizeof(void*), PAGE_READWRITE, &oldProtect)) {
        return;
    }
    // 不再 hook SetEventCallbacks — 新策略（SOURCE 修改法）需要 EOP 的 ClassFileLoadHook
    // 正常注册，否则 EOP 内部状态崩溃（jvm.dll+0x6e6d39 getDeclaredMethods0）。
    vtable[JVMTI_VT_IDX_RedefineClasses]    = (void*)hooked_jvmti_RedefineClasses;
    vtable[JVMTI_VT_IDX_RetransformClasses] = (void*)hooked_jvmti_RetransformClasses;
    VirtualProtect(vtable, 152 * sizeof(void*), oldProtect, &oldProtect);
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
    fprintf(stderr, "[LOS] jar-scan: cwd='%s', g_configDir='%s'\n", cwd, g_configDir.c_str());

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

            bool isLos = (strncmp(nameChars, "com/lx/loveofszh/", 17) == 0);
            bool isClass = false;
            size_t nameLen = strlen(nameChars);
            if (nameLen >= 6 && isLos) {
                isClass = (strcmp(nameChars + nameLen - 6, ".class") == 0);
            }

            if (!isLos || !isClass) {
                env->ReleaseStringUTFChars(jname, nameChars);
                env->DeleteLocalRef(jname);
                env->DeleteLocalRef(entry);
                continue;
            }

            // 提前拷贝类名（内部格式 com/lx/loveofszh/...），后面不再访问 nameChars
            std::string className(nameChars, nameLen);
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
                    EnterCriticalSection(&g_class_cache_lock);
                    g_class_originals[className] = std::vector<unsigned char>(
                        (unsigned char*)data, (unsigned char*)data + blen);
                    LeaveCriticalSection(&g_class_cache_lock);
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
        fprintf(stderr, "[LOS] jar-scan: searching '%s'\n", modsDir.c_str());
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
            fprintf(stderr, "[LOS] jar-scan:   '%s' -> %d classes\n", utf8Name.c_str(), n);
            if (n > 0) {
                fprintf(stderr, "[LOS] jar-scan: found LOS jar '%s', cached %d classes\n",
                        utf8JarPath.c_str(), n);
                totalCached += n;
                break; // 只取第一个包含 LOS 类的 jar
            }
        } while (FindNextFileW(hFind, &fdw));
        fprintf(stderr, "[LOS] jar-scan:   searched %d jars in '%s'\n", jarCount, modsDir.c_str());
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
    fprintf(stderr, "[LOS] jar-scan done: totalCached=%d, succeeded=%d\n",
            totalCached, (int)g_jar_scan_succeeded);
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

    // LOS 类拦截：native 端在 JNI_OnLoad 时已扫描 mods/*.jar 并缓存所有 com/lx/loveofszh/*.class 原始字节码。
    // - 命中缓存：若当前字节码与缓存不同，返回缓存的原版字节码（拒绝 pig2mod 篡改）。
    // - 未命中 + retransform + 扫描成功：阻断（pig2mod 试图注入伪类）。
    // - 未命中 + 首次加载 或 扫描失败：放行并缓存当前字节码（避免误伤 jar-scan 漏掉的类导致 JSNI 等关键类加载失败）。
    if (g_class_cache_ready && *newClassData == nullptr) {
        std::string className(name);
        if (className.find("com/lx/loveofszh/") == 0) {
            InterlockedIncrement(&g_losHookCalls);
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

    if (g_clh_active && g_clh_class && g_clh_method) {
        jint jsniLen = 0;
        unsigned char* jsniData = nullptr;
        if (call_jsni_classload_hook(jni, classBeingRedefined, loader, name,
                protectionDomain, classDataLen, classData, &jsniLen, &jsniData)) {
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
        return;
    }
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
    fprintf(stderr, "[LOS] JNI_OnLoad start\n");
    g_jvm = vm;

    load_los_config();

    install_getenv_hook(vm);

    if (vm->GetEnv((void**)&g_jvmti, JVMTI_VERSION_1_2) != JNI_OK) {
        fprintf(stderr, "[LOS] JNI_OnLoad: GetEnv(JVMTI) failed, fallback to JNI-only\n");
        g_jvmti = nullptr;
    } else {
        fprintf(stderr, "[LOS] JNI_OnLoad: JVMTI ready\n");

        install_jvmti_vtable_hooks(g_jvmti);

        jvmtiCapabilities caps = {0};
        caps.can_retransform_classes = 1;
        caps.can_retransform_any_class = 1;
        caps.can_redefine_classes = 1;
        caps.can_redefine_any_class = 1;
        jvmtiError capErr = g_jvmti->AddCapabilities(&caps);
        if (capErr != JVMTI_ERROR_NONE) {
            fprintf(stderr, "[LOS] JNI_OnLoad: AddCapabilities failed: %d\n", (int)capErr);
            g_jvmti = nullptr;
        }

        if (g_jvmti) {
            jvmtiEventCallbacks callbacks = {0};
            callbacks.ClassFileLoadHook = &classFileLoadHook;
            g_jvmti->SetEventCallbacks(&callbacks, (jint)sizeof(callbacks));
            g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
            fprintf(stderr, "[LOS] JNI_OnLoad: ClassFileLoadHook registered\n");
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
            fprintf(stderr, "[LOS] JNI_OnLoad: jar-scan cached %d classes\n", n);
        } else {
            fprintf(stderr, "[LOS] JNI_OnLoad: GetEnv(JNI) failed, jar-scan skipped\n");
            g_jar_scan_done = true;
            g_jar_scan_succeeded = false;
        }
    }

    start_jsni_poller();
    fprintf(stderr, "[LOS] JNI_OnLoad done\n");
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
    return result == JNI_OK;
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
    fprintf(stderr, "[LOS] nativeInitInstrumentationGuard start\n");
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
            g_jvmti->AddCapabilities(&caps);
            install_jvmti_vtable_hooks(g_jvmti);
            jvmtiEventCallbacks cbs = {0};
            cbs.ClassFileLoadHook = &classFileLoadHook;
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
        fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: InstrumentationImpl found, attempting RetransformClasses\n");
        // InstrumentationImpl 已加载，需要 RetransformClasses 触发 ClassFileLoadHook
        jvmtiError err = g_jvmti->RetransformClasses(1, &instrImplClass);
        fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: RetransformClasses err=%d, g_instrBytecodeInjected=%d\n",
                (int)err, (int)g_instrBytecodeInjected);
        if (err == JVMTI_ERROR_NONE && g_instrBytecodeInjected) {
            // RetransformClasses 成功且字节码注入成功
            // 注册 native 方法（只有注入成功才存在 $$los_check 方法）
            if (register_instr_guard_natives(env)) {
                anySuccess = true;
                fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: register_instr_guard_natives success\n");
            } else {
                fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: register_instr_guard_natives failed\n");
            }
        } else if (err != JVMTI_ERROR_NONE) {
            // RetransformClasses 失败（如 JDK 17+ 启动后无法添加 can_retransform_any_class）
            // 无法注入字节码，降级到 Java 层 cleanupRegisteredTransformers()
            fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: RetransformClasses failed, cannot inject bytecode\n");
        }
        // 如果 RetransformClasses 成功但注入失败（g_instrBytecodeInjected 仍为 false），
        // 同样不注册 native，由 Java 层处理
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

    fprintf(stderr, "[LOS] nativeInitInstrumentationGuard done: %s\n", anySuccess ? "true" : "false");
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

    // 读取模板的 klass 指针（压缩指针，offset=8，4 字节）并写入目标对象
    int klassPtr = *(int*)((char*)templateOop + 8);
    *(int*)((char*)objOop + 8) = klassPtr;

    env->DeleteLocalRef(templateObj);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetObjectAddress(
    JNIEnv* env, jclass cls, jobject obj)
{
    if (!obj) return 0;
    // HotSpot: jobject 是 handle (oop*)，解引用得到 oop（对象地址）
    void* oop = *(void**)obj;
    return (jlong)oop;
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