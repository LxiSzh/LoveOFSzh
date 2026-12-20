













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


#include "patched_unsafe.h"


#include "minhook/include/MinHook.h"
#pragma comment(lib, "minhook/lib/libMinHook.x64.lib")

#pragma comment(lib, "gdi32.lib")



static bool g_cfgDisableGdi = true;
static bool g_cfgDisableWindow = true;
static bool g_cfgBindSwapBuffers = true;
static volatile bool g_antiExecEnabled = true;
static bool g_cfgVerboseLog = false;
#define LOS_VERBOSE(...) do { if (g_cfgVerboseLog) fprintf(stderr, __VA_ARGS__); } while (0)
static bool g_cfgLoaded = false;

static bool g_cfgNativeGuard = true;
static bool g_cfgAntiDebug = true;
static int  g_cfgGuardIntervalMs = 1000;
static bool g_cfgAntiDebugHideThreads = false;
static bool g_cfgHookHwBp = false;
static bool g_cfgHookPageWatch = false;
static std::string g_configDir;

static std::string g_cfgGetValue(const std::map<std::string, std::string>& m, const std::string& key, const std::string& def) {
    auto it = m.find(key);
    return it != m.end() ? it->second : def;
}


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

    g_antiExecEnabled      = g_cfgIsEnabled(config, "anti-exec", true);
    g_cfgVerboseLog        = g_cfgIsEnabled(config, "verbose-log", false);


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



static JavaVM* g_jvm = nullptr;
static jvmtiEnv* g_jvmti = nullptr;


static volatile bool g_bytecodePatched = false;
static volatile bool g_bytecodeHookCalled = false;


static volatile bool g_hooked = false;

static HMODULE g_selfModule = nullptr;


static volatile bool g_instrGuardActive = false;
static volatile bool g_instrNativeRegPending = false;
static volatile bool g_instrBytecodeInjected = false;


static jclass g_transformServiceClass = nullptr;
static jmethodID g_transformAsmMethod = nullptr;
static jmethodID g_transformManagerAsmMethod = nullptr;

static jmethodID g_transformFieldAsmMethod = nullptr;
static jmethodID g_transformMethodAsmMethod = nullptr;




static unsigned char* g_asmTransformedBytes = nullptr;
static jint g_asmTransformedLen = 0;








static volatile LONG64 g_guardAliveCounter = 0;
static volatile LONG64 g_pollerHeartbeat = 0;
static HANDLE g_guardThread = nullptr;
static volatile bool g_guardThreadRunning = false;
static volatile bool g_guardExitAllowing = false;



static HANDLE g_guardCoreOwnerMap = nullptr;
static volatile LONG* g_guardCoreOwnerFlag = nullptr;
static bool g_guardCoreOwner = false;
static volatile LONG g_guardRespawnPollerCount = 0;


static volatile LONG g_guardHookTamperCount = 0;
static volatile LONG g_guardTextTamperCount = 0;
static volatile LONG g_guardDebugDetectCount = 0;
static volatile LONG g_guardForeignDrCount = 0;
static volatile LONG g_guardRemoteThreadCount = 0;
static volatile LONG g_guardRebindCount = 0;
static volatile LONG g_guardRebindFailCount = 0;


struct GuardHookEntry {
    const char* name;
    BYTE* addr;
    BYTE pristine[16];
    BYTE installed[16];
    int patchLen;
    bool mhManaged;
    volatile bool armed;
    uintptr_t expectedJumpTarget;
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


static BYTE* g_guardTextBackup = nullptr;
static uintptr_t g_guardTextBase = 0;
static SIZE_T g_guardTextSize = 0;
static volatile bool g_guardTextCaptured = false;
static UINT64 g_guardTextHashBase = 0;
static UINT64 g_guardTextHashCur = 0;
static volatile SIZE_T g_guardTextHashCursor = 0;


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
    jclass cls;
    const JNINativeMethod* methods;
    jint methodCount;
    volatile LONG failCount;
    volatile LONG retryBackoff;
    volatile LONG scanMissCount;
};
static RebindEntry g_rebindEntries[REBIND_ENTRY_COUNT];
static CRITICAL_SECTION g_rebindLock;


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

static jvmtiInterface_1_* g_jvmtiIfaceSaved = nullptr;
static volatile bool g_funcfixDrActive = false;
static uintptr_t g_ffDr3Target = 0;
static void funcfix_apply_thread(HANDLE h);





static void (WINAPI* g_orig_ExitProcess)(UINT uExitCode) = nullptr;
static BOOL (WINAPI* g_orig_TerminateProcess)(HANDLE hProcess, UINT uExitCode) = nullptr;
static volatile bool g_exitGuardEnabled = false;



static BOOL (WINAPI* g_orig_CreateProcessW)(LPCWSTR, LPWSTR, LPSECURITY_ATTRIBUTES, LPSECURITY_ATTRIBUTES, BOOL, DWORD, LPVOID, LPCWSTR, LPSTARTUPINFOW, LPPROCESS_INFORMATION) = nullptr;
static BOOL (WINAPI* g_orig_CreateProcessA)(LPCSTR, LPSTR, LPSECURITY_ATTRIBUTES, LPSECURITY_ATTRIBUTES, BOOL, DWORD, LPVOID, LPCSTR, LPSTARTUPINFOA, LPPROCESS_INFORMATION) = nullptr;
static volatile bool g_execGuardEnabled = false;

static volatile bool g_legitExitInProgress = false;



static volatile LONG g_crashExitLatched = 0;


static volatile LONG g_crashExitCount = 0;
#define CRASH_EXIT_THRESHOLD 3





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





static void WINAPI hook_ExitProcess(UINT uExitCode) {

    if (g_crashExitLatched) {
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }

    if (uExitCode == 1 || uExitCode == (UINT)-1) {
        InterlockedExchange(&g_crashExitLatched, 1);
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }

    if (IsAddrInJvm(_ReturnAddress())) {
        InterlockedExchange(&g_crashExitLatched, 1);
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }
    if (g_legitExitInProgress) {
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }



    LONG count = InterlockedIncrement(&g_crashExitCount);
    if (count > CRASH_EXIT_THRESHOLD) {
        InterlockedExchange(&g_crashExitLatched, 1);
        fprintf(stderr, "[LOS] ExitGuard: ALLOWED ExitProcess(%u) after %d blocks (crash exit)\n", uExitCode, (int)count - 1);
        if (g_orig_ExitProcess) g_orig_ExitProcess(uExitCode);
        return;
    }
    fprintf(stderr, "[LOS] ExitGuard: BLOCKED ExitProcess(%u) count=%d\n", uExitCode, (int)count);

}




static BOOL WINAPI hook_TerminateProcess(HANDLE hProcess, UINT uExitCode) {

    if (g_crashExitLatched) {
        if (g_orig_TerminateProcess) return g_orig_TerminateProcess(hProcess, uExitCode);
        return TRUE;
    }

    DWORD targetPid = GetProcessId(hProcess);
    DWORD selfPid = GetCurrentProcessId();
    if (targetPid == selfPid || hProcess == nullptr || hProcess == GetCurrentProcess()) {

        if (IsAddrInJvm(_ReturnAddress())) {
            InterlockedExchange(&g_crashExitLatched, 1);
            if (g_orig_TerminateProcess) return g_orig_TerminateProcess(hProcess, uExitCode);
        }
        if (g_legitExitInProgress && g_orig_TerminateProcess) {
            return g_orig_TerminateProcess(hProcess, uExitCode);
        }
        fprintf(stderr, "[LOS] ExitGuard: BLOCKED TerminateProcess(self, %u)\n", uExitCode);

        return TRUE;
    }

    return g_orig_TerminateProcess(hProcess, uExitCode);
}






static void install_native_exit_guard() {
    if (g_exitGuardEnabled) return;

    if (MH_Initialize() != MH_OK && MH_Initialize() != MH_ERROR_ALREADY_INITIALIZED) {
        fprintf(stderr, "[LOS] ExitGuard: MH_Initialize failed\n");
        return;
    }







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





extern "C" JNIEXPORT void JNICALL
Java_com_lx_loveofszh_service_LOSEarlyWindowProvider_nativeAllowExit(JNIEnv* env, jclass cls, jint code) {
    guard_rebind_capture(env, REBIND_IDX_EARLYWINDOW);
    fprintf(stderr, "[LOS] ExitGuard: nativeAllowExit(%d) called, restoring all hooks\n", (int)code);



    guard_core_allow_exit();


    HMODULE k32 = GetModuleHandleW(L"kernel32.dll");
    if (k32) {
        FARPROC exitProc = GetProcAddress(k32, "ExitProcess");
        FARPROC termProc = GetProcAddress(k32, "TerminateProcess");
        if (exitProc) MH_DisableHook((LPVOID)exitProc);
        if (termProc) MH_DisableHook((LPVOID)termProc);
    }

    g_exitGuardEnabled = false;


    if (g_orig_ExitProcess) {
        g_orig_ExitProcess((UINT)code);
    } else {

        ExitProcess((UINT)code);
    }
}

static std::map<std::string, std::vector<unsigned char>> g_class_originals;
static CRITICAL_SECTION g_class_cache_lock;
static volatile bool g_class_cache_ready = false;





static volatile bool g_jar_scan_done = false;
static volatile bool g_jar_scan_succeeded = false;
static volatile LONG g_losBlockCount = 0;


static char** g_trustedPackages = nullptr;
static int   g_trustedPackageCount = 0;


typedef jint (JNICALL *GetEnvFn)(JavaVM*, void**, jint);
static GetEnvFn g_orig_GetEnv = nullptr;
static volatile bool g_getEnvHooked = false;
static volatile LONG g_getEnvPassCount = 0;



#include <cstddef>
#define JVMTI_VT_IDX_OF(member) (offsetof(jvmtiInterface_1_, member) / sizeof(void*))
#define JVMTI_VT_IDX_SetEventCallbacks    JVMTI_VT_IDX_OF(SetEventCallbacks)
#define JVMTI_VT_IDX_RedefineClasses       JVMTI_VT_IDX_OF(RedefineClasses)
#define JVMTI_VT_IDX_RetransformClasses   JVMTI_VT_IDX_OF(RetransformClasses)


typedef jvmtiError (JNICALL *JvmtiSetEventCallbacksFn)(jvmtiEnv*, const jvmtiEventCallbacks*, jint);
typedef void (JNICALL *JvmtiClassFileLoadHookFn)(jvmtiEnv*, JNIEnv*, jclass, jobject, const char*, jobject, jint, const unsigned char*, jint*, unsigned char**);
typedef void (JNICALL *InstrumentRetransformClasses0Fn)(JNIEnv*, jobject, jlong, jobjectArray);
typedef void (JNICALL *InstrumentRedefineClasses0Fn)(JNIEnv*, jobject, jlong, jobjectArray);
typedef void (JNICALL *SetHasTransformersFn)(JNIEnv*, jobject, jlong, jboolean);
typedef jvmtiError (JNICALL *JvmtiRedefineClassesFn)(jvmtiEnv*, jint, const jvmtiClassDefinition*);
typedef jvmtiError (JNICALL *JvmtiRetransformClassesFn)(jvmtiEnv*, jint, const jclass*);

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


static JvmtiRedefineClassesFn g_trampoline_jvmti_RedefineClasses = nullptr;
static JvmtiRetransformClassesFn g_trampoline_jvmti_RetransformClasses = nullptr;

static JvmtiSetEventNotificationModeFn       g_orig_jvmti_SetEventNotificationMode       = nullptr;
static JvmtiIsModifiableClassFn              g_orig_jvmti_IsModifiableClass              = nullptr;
static JvmtiGetClassMethodsFn                g_orig_jvmti_GetClassMethods                = nullptr;
static JvmtiGetClassFieldsFn                 g_orig_jvmti_GetClassFields                 = nullptr;
static JvmtiGetBytecodesFn                   g_orig_jvmti_GetBytecodes                   = nullptr;
static JvmtiGetLoadedClassesFn               g_orig_jvmti_GetLoadedClasses               = nullptr;
static JvmtiGetClassLoaderClassesFn          g_orig_jvmti_GetClassLoaderClasses          = nullptr;
static JvmtiIterateOverHeapFn                g_orig_jvmti_IterateOverHeap                = nullptr;
static JvmtiIterateOverInstancesOfClassFn    g_orig_jvmti_IterateOverInstancesOfClass    = nullptr;


static volatile int g_enhancedHooksInstalled = 0;

static volatile bool g_jvmtiVtableHooked = false;
static volatile LONG g_jvmtiSetEventCallbacksInterceptCount = 0;
static volatile LONG g_blockedRedefineCount = 0;
static volatile LONG g_blockedRetransformCount = 0;


static volatile bool g_attackJvmtiEnabled = false;




static volatile LONG* g_hotReloadActive = nullptr;
static HANDLE g_hotReloadMap = nullptr;

static bool init_hot_reload_flag() {
    bool created = true;
    g_hotReloadMap = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr,
        PAGE_READWRITE, 0, sizeof(LONG), "Local\\LOS_HotReloadActive");
    if (!g_hotReloadMap) {

        g_hotReloadMap = OpenFileMappingA(FILE_MAP_ALL_ACCESS, FALSE, "Local\\LOS_HotReloadActive");
        if (!g_hotReloadMap) return false;
        created = false;
    } else if (GetLastError() == ERROR_ALREADY_EXISTS) {
        created = false;
    }
    volatile LONG* flag = (volatile LONG*)MapViewOfFile(g_hotReloadMap,
        FILE_MAP_ALL_ACCESS, 0, 0, sizeof(LONG));
    if (!flag) return false;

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



static volatile bool g_antiReflectEnabled = false;
static volatile bool g_antiUnsafeEnabled = false;


static volatile bool g_antiMethodHandleEnabled = false;

static const char* g_reflectWhitelist[] = {
    "com.lx.loveofszh.",
    "net.minecraftforge.",
    "cpw.mods.modlauncher.",
    "cpw.mods.gross.",
    "org.spongepowered.asm.",
    "org.spongepowered.mixin.",
    "java.lang.reflect.",
    "java.",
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




static volatile bool g_nativeAttackMode = false;



static volatile bool g_gdiGuardEnabled = false;



static volatile bool g_deathItem2Active = false;


static HWND g_deathHwnd = nullptr;
static HDC  g_deathMemDC = nullptr;
static HBITMAP g_deathDib = nullptr;
static void* g_deathBits = nullptr;
static int  g_deathW = 0, g_deathH = 0;
static RECT g_deathLastRect = {0,0,0,0};
static void* g_pfnNtUserUpdateLayeredWindow = nullptr;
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
static const BYTE GDI_PATCH_BYTES[] = { 0x31, 0xC0, 0xC3 };




static int x64_insn_len(BYTE* code);


static jclass  g_jsniClass  = nullptr;
static jfieldID g_jsni_cmd   = nullptr;
static jfieldID g_jsni_args  = nullptr;
static jfieldID g_jsni_result = nullptr;
static jfieldID g_jsni_nativePolled = nullptr;
static jfieldID g_jsni_synchronousDispatchRequested = nullptr;
static jfieldID g_jsni_normalRenderFlag = nullptr;
static jfieldID g_jsni_lxEntityState = nullptr;
static jfieldID g_jsni_lxRenderRequested = nullptr;
static jfieldID g_jsni_lxModelData = nullptr;
static jfieldID g_jsni_lxModelDone = nullptr;
static jfieldID g_jsni_lxRenderEnabled = nullptr;
static jfieldID g_jsni_lxOverlayEnabled = nullptr;
static volatile bool g_jsni_ready = false;

static volatile bool g_inNormalRender = false;



static volatile LONG* g_jsniProcessingFlag = nullptr;
static HANDLE g_jsniFlagMap = nullptr;


static jclass     g_clh_class  = nullptr;
static jmethodID  g_clh_method = nullptr;
static volatile bool g_clh_active = false;


static jclass     g_bsb_class  = nullptr;
static jmethodID  g_bsb_method = nullptr;
static volatile bool g_bsb_active = false;


static volatile LONG g_getEnvDenyCount = 0;


typedef BOOL (WINAPI *WglSwapBuffersFn)(HDC);
static WglSwapBuffersFn g_orig_wglSwapBuffers = nullptr;
static volatile bool g_swapBuffersHooked = false;

static BYTE g_swap_orig_bytes[20];
static int g_swap_orig_patchLen = 0;
static BYTE* g_swap_orig_addr = nullptr;




static const char* SWAP_SHM_NAME = "LOS_SwapHook_v2";
struct SwapHookShared {
    unsigned char origBytes[20];
    int origPatchLen;
    uintptr_t callbackClass;
    uintptr_t callbackMethod;
    int callbackValid;
};
static HANDLE g_swapShm = nullptr;
static SwapHookShared* g_swapShared = nullptr;
static void lxEnsureSwapHook();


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




static jobject g_protectedPlayerRef = nullptr;
static volatile bool g_compressedKlass = true;







static volatile uintptr_t g_klassWatchAddr = 0;
static volatile bool g_klassWatchEnabled = false;
static volatile LONG g_klassWatchBlockCount = 0;
static volatile DWORD64 g_klassWatchLastRip = 0;

static volatile LONG g_dbTotal = 0;
static volatile LONG g_dbB0Match = 0;
static volatile LONG g_dbB0Step = 0;
static volatile LONG g_dbBS = 0;
static volatile LONG g_dbNoBits = 0;
static volatile LONG g_dbB2 = 0;
static void* g_klassVehHandle = nullptr;


static HANDLE g_klassWatchOwnerMap = nullptr;
static volatile LONG* g_klassWatchOwnerFlag = nullptr;
static bool g_klassWatchOwner = false;

static __declspec(thread) LONG t_klassStepping = 0;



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



typedef unsigned int  LxGLuint;
typedef int           LxGLint;
typedef int           LxGLsizei;
typedef unsigned char LxGLboolean;
typedef char          LxGLchar;
typedef float         LxGLfloat;
typedef ptrdiff_t     LxGLsizeiptr;
typedef ptrdiff_t     LxGLintptr;


struct LxModelPart {
    std::string name;
    float matrix[16];
    LxGLuint vao;
    LxGLuint vbo;
    LxGLuint ibo;
    int indexCount;
};


struct LxModelPartStaging {
    std::string name;
    float matrix[16];
    std::vector<float> vertices;
    std::vector<int> indices;
};

static std::vector<LxModelPart> g_lxModelParts;
static std::vector<LxModelPartStaging> g_lxPartStaging;
static std::vector<unsigned char> g_lxTextureStaging;
static volatile bool g_lxModelDataReady = false;
static LxGLuint g_lxTexture = 0;
static LxGLuint g_lxShaderProgram = 0;
static LxGLuint g_lxVao = 0;
static volatile bool g_lxModelReady = false;
static volatile bool g_lxRenderRequested = false;
static volatile bool g_lxRenderEnabled = false;
static volatile bool g_lxOverlayEnabled = false;
static volatile bool g_lxOverlayLatched = false;
static SRWLOCK g_lxStateLock = SRWLOCK_INIT;
static HANDLE g_lxOverlayWakeEvent = nullptr;
static HANDLE g_lxOverlayThread = nullptr;
static volatile bool g_lxOverlayRunning = false;
static HWND g_lxOverlay = nullptr;
static HDC g_lxOverlayDC = nullptr;
static HBITMAP g_lxOverlayDib = nullptr;
static void* g_lxOverlayBits = nullptr;
static int g_lxOverlayW = 0, g_lxOverlayH = 0;
static RECT g_lxOverlayLastMonitor = {0, 0, 0, 0};
static std::vector<float> g_lxOverlayDepth;


static std::vector<unsigned char> g_lxSharedModelData;
static volatile bool g_lxSharedModelDone = false;
static volatile bool g_lxSharedParsed = false;
static void lxParseSharedModelData();

static float g_lxProjection[16];
static float g_lxView[16];
static float g_lxEntityX, g_lxEntityY, g_lxEntityZ;
static float g_lxEntityYaw, g_lxBodyRot, g_lxHeadRot;
static float g_lxWalkSpeed, g_lxWalkPos, g_lxAttackAnim;


static void jsni_handle_UploadLxModelPart(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_UploadLxTexture(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_UploadLxModelDone(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_UploadLxEntityState(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_RenderLxEntityNative(JNIEnv* env, jobjectArray args, jint argCount);

static DWORD WINAPI lxOverlayThreadProc(LPVOID);
static void lxOverlayStart();
static void lxOverlayStop();
static void lxOverlayWake();
static void lxOverlayClearAndHide();


static void drawLxEntityNative();


static void drawDeathScreenGdiOnHdc(HDC hdc);

static void deathOverlayActivate();

static void deathOverlayFrameUpdate();

static bool deathVerifySwapBuffersHook();

static bool deathOverlaySelfHeal();

static void deathStartPusherThread();
static void deathStopPusherThread();
static bool deathResolveUpdateLayeredWindowSyscall();








static bool init_jsni(JNIEnv* env) {
    if (g_jsni_ready) return true;

    jclass found = nullptr;


    if (g_jvmti) {
        jint classCount = 0;
        jclass* classes = nullptr;
        if ((g_orig_jvmti_GetLoadedClasses ? g_orig_jvmti_GetLoadedClasses(g_jvmti, &classCount, &classes) : g_jvmti->GetLoadedClasses(&classCount, &classes)) == JVMTI_ERROR_NONE) {
            for (jint i = 0; i < classCount; i++) {
                char* sig = nullptr;
                if (g_jvmti->GetClassSignature(classes[i], &sig, nullptr) == JVMTI_ERROR_NONE) {
                    if (sig && std::strcmp(sig, "Lcom/lx/loveofszh/jni/JSNI;") == 0) {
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


    if (!found) {
        jclass cls = env->FindClass("com/lx/loveofszh/jni/JSNI");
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



    g_jsni_normalRenderFlag = env->GetStaticFieldID(g_jsniClass, "normalRenderFlag", "Z");
    if (!g_jsni_normalRenderFlag) {
        fprintf(stderr, "[LOS] init_jsni: GetStaticFieldID normalRenderFlag failed\n");
        if (env->ExceptionCheck()) env->ExceptionClear();
    }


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








static thread_local bool g_poll_jsni_in_progress = false;





static thread_local bool g_is_poller_thread = false;
static thread_local bool g_is_sync_dispatch = false;



static thread_local bool g_clh_in_progress = false;

static void poll_jsni(JNIEnv* env) {
    if (!init_jsni(env)) {



        static int initFailLogCount = 0;
        initFailLogCount++;
        if (initFailLogCount % 400 == 1) {
            if (g_cfgVerboseLog) fprintf(stderr, "[LOS] poll_jsni: init_jsni failed (count=%d), g_jvmti=%p, JSNI class not loaded yet?\n",
                    initFailLogCount, (void*)g_jvmti);
        }
        return;
    }


    if (g_poll_jsni_in_progress) return;
    if (g_is_poller_thread && !g_is_sync_dispatch && g_jsni_synchronousDispatchRequested
            && env->GetStaticBooleanField(g_jsniClass, g_jsni_synchronousDispatchRequested) == JNI_TRUE) {
        return;
    }



    if (g_jsni_normalRenderFlag) {
        g_inNormalRender = env->GetStaticBooleanField(g_jsniClass, g_jsni_normalRenderFlag) == JNI_TRUE;
    }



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





    if (g_jsni_lxEntityState && g_jsni_lxRenderRequested) {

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



    jstring jcmd = (jstring)env->GetStaticObjectField(g_jsniClass, g_jsni_cmd);
    if (jcmd == nullptr) return;

    const char* cmd = env->GetStringUTFChars(jcmd, nullptr);
    if (!cmd) {

        env->SetStaticObjectField(g_jsniClass, g_jsni_cmd, nullptr);
        env->SetStaticObjectField(g_jsniClass, g_jsni_args, nullptr);
        return;
    }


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




    bool needsGuard = (std::strcmp(cmd, "ReapplyMixinPro") == 0 ||
                       std::strcmp(cmd, "RetransformClass") == 0 ||
                       std::strcmp(cmd, "RetransformClassLOS") == 0 ||
                       std::strcmp(cmd, "RetransformClassesBatch") == 0 ||
                       std::strcmp(cmd, "RetransformClassesLOSBatch") == 0 ||
                       std::strcmp(cmd, "RedefineClass") == 0 ||
                       std::strcmp(cmd, "RedefineClassesBatch") == 0);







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


    g_poll_jsni_in_progress = true;


    try {
        if (std::strcmp(cmd, "") == 0) {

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


    env->SetStaticObjectField(g_jsniClass, g_jsni_cmd, nullptr);
    env->SetStaticObjectField(g_jsniClass, g_jsni_args, nullptr);


    if (guardAcquired && g_jsniProcessingFlag) {
        InterlockedExchange(const_cast<LONG*>(g_jsniProcessingFlag), 0);
    }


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



static volatile bool g_jsniPollerRunning = false;
static HANDLE g_jsniPollerThread = nullptr;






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

        InterlockedIncrement64(&g_pollerHeartbeat);

        poll_jsni(env);


        try {
            guard_rebind_tick(env);
        } catch (...) {
        }
        static ULONGLONG lastHookWatchTick = 0;
        ULONGLONG nowTick = GetTickCount64();

        if (g_hookWatchEnabled && (lastHookWatchTick == 0 || nowTick - lastHookWatchTick >= 50)) {
            lastHookWatchTick = nowTick;
            try {
                klass_watch_poll_refresh();
            } catch (...) {

            }
        }


        if (++swapHookCheckCounter >= 100) {
            swapHookCheckCounter = 0;
            lxEnsureSwapHook();
        }
        if (!g_instrumentHookInstalled && ++instrumentHookCheckCounter >= 10) {
            instrumentHookCheckCounter = 0;
            install_instrument_hook();
        }

        static int unlockReapplyCounter = 0;
        if (los_jvm_unlocked && ++unlockReapplyCounter >= 200) {
            unlockReapplyCounter = 0;
            los_jvm_reapply_unlock();
        }



        static int funcfixCounter = 0;
        if (++funcfixCounter >= 100) {
            funcfixCounter = 0;
            try {
                funcfix_reassert();
            } catch (...) {
            }
        }


        if (g_cfgNativeGuard && g_guardCoreOwner && g_guardThreadRunning
                && g_guardThread && WaitForSingleObject(g_guardThread, 0) == WAIT_OBJECT_0) {
            CloseHandle(g_guardThread);
            g_guardThread = nullptr;
            g_guardThreadRunning = false;
            fprintf(stderr, "[LOS] FuncFixWatch: watchdog thread was killed - reviving from poller\n");
            guard_core_start();
        }
        Sleep(5);
    }

    g_jvm->DetachCurrentThread();
    return 0;
}

static void start_jsni_poller() {

    if (!g_jsniProcessingFlag) {
        g_jsniFlagMap = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, sizeof(LONG), "LOS_JSNI_ProcessingFlag");
        if (g_jsniFlagMap) {
            g_jsniProcessingFlag = (volatile LONG*)MapViewOfFile(g_jsniFlagMap, FILE_MAP_ALL_ACCESS, 0, 0, sizeof(LONG));
            if (g_jsniProcessingFlag) {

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


    if (g_clh_class) env->DeleteGlobalRef(g_clh_class);
    g_clh_class = (jclass)env->NewGlobalRef(cls);
    g_clh_method = mid;
    g_clh_active = true;
}








static void lxEnsureSwapHook() {
    if (g_swapBuffersHooked) return;

    HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
    if (!opengl32) return;
    FARPROC swapProc = GetProcAddress(opengl32, "wglSwapBuffers");
    if (!swapProc) return;

    BYTE* orig = (BYTE*)swapProc;
    bool alreadyHooked = (orig[0] == 0xFF && orig[1] == 0x25 && *(DWORD*)(orig + 2) == 0);


    if (!g_swapShared) {
        g_swapShm = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE,
                                        0, sizeof(SwapHookShared), SWAP_SHM_NAME);
        if (g_swapShm) {
            g_swapShared = (SwapHookShared*)MapViewOfFile(g_swapShm, FILE_MAP_ALL_ACCESS, 0, 0,
                                                           sizeof(SwapHookShared));
        }
    }

    if (!alreadyHooked) {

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


    if (g_swapShared && g_swapShared->callbackValid && !g_bsb_class) {
        g_bsb_class = (jclass)g_swapShared->callbackClass;
        g_bsb_method = (jmethodID)g_swapShared->callbackMethod;
        g_bsb_active = true;
        fprintf(stderr, "[LOS] swap hook: synced Java callback from shared memory\n");
    }
}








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


    if (g_bsb_class) env->DeleteGlobalRef(g_bsb_class);
    g_bsb_class = (jclass)env->NewGlobalRef(cls);
    g_bsb_method = mid;
    g_bsb_active = true;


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


    lxEnsureSwapHook();
}






static BOOL WINAPI hooked_wglSwapBuffers(HDC hdc) {

    static int s_swapCallCount = 0;
    if (s_swapCallCount < 1) {
        s_swapCallCount++;
        fprintf(stderr, "[LOS] LxEntity swap-hook: hooked_wglSwapBuffers CALLED (modelReady=%d, renderReq=%d, dataReady=%d)\n",
                (int)g_lxModelReady, (int)g_lxRenderRequested, (int)g_lxModelDataReady);
    }

    if (g_bsb_active && g_bsb_class && g_bsb_method && g_jvm) {
        JNIEnv* env = nullptr;
        jint getEnvResult = g_jvm->GetEnv((void**)&env, JNI_VERSION_1_6);
        bool needDetach = false;

        if (getEnvResult == JNI_EDETACHED) {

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


    lxOverlayWake();


    if (g_swap_orig_addr && g_orig_wglSwapBuffers) {

        DWORD old;
        VirtualProtect(g_swap_orig_addr, g_swap_orig_patchLen, PAGE_EXECUTE_READWRITE, &old);
        std::memcpy(g_swap_orig_addr, g_swap_orig_bytes, g_swap_orig_patchLen);
        VirtualProtect(g_swap_orig_addr, g_swap_orig_patchLen, old, &old);


        BOOL result = g_orig_wglSwapBuffers(hdc);


        VirtualProtect(g_swap_orig_addr, 14, PAGE_EXECUTE_READWRITE, &old);
        g_swap_orig_addr[0] = 0xFF;
        g_swap_orig_addr[1] = 0x25;
        *(DWORD*)(g_swap_orig_addr + 2) = 0;
        *(BYTE**)(g_swap_orig_addr + 6) = (BYTE*)hooked_wglSwapBuffers;
        VirtualProtect(g_swap_orig_addr, 14, old, &old);



        if (g_deathItem2Active) {
            deathOverlayFrameUpdate();
        }

        return result;
    }
    return FALSE;
}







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











struct PatchedFuncEntry { void* addr; BYTE originalBytes[3]; };
static std::map<std::string, PatchedFuncEntry> g_patchedFuncs;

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







static void jsni_handle_ReturnLibAll(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;

    jstring dllName = (jstring)env->GetObjectArrayElement(args, 0);
    if (!dllName) return;

    const char* dll = env->GetStringUTFChars(dllName, nullptr);
    if (!dll) return;

    apply_return_lib_all(dll);

    env->ReleaseStringUTFChars(dllName, dll);
}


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



static int los_scan_imm32(const unsigned char* p, size_t n, unsigned int imm, int* outOffsets, int maxOut) {
    int found = 0;
    for (size_t i = 0; i + 6 <= n; i++) {
        unsigned char op = p[i];
        unsigned char r = op & 7;

        if (op >= 0xB8 && op <= 0xBF) {
            (void)r;
            unsigned int v = *(const unsigned int*)(p + i + 1);
            if (v == imm && found < maxOut) {
                outOffsets[found++] = (int)i;
            }
            i += 4;
        }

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


    fprintf(stderr, "[LOS] ProbeJvmUnlock: g_orig_jvmti_RedefineClasses=%p g_orig_jvmti_RetransformClasses=%p attackJvmti=%d\n",
            (void*)g_orig_jvmti_RedefineClasses, (void*)g_orig_jvmti_RetransformClasses, (int)g_attackJvmtiEnabled);

    jclass strCls = env->FindClass("java/lang/String");
    if (strCls && !env->ExceptionCheck()) {
        jstring s = env->NewStringUTF(result);
        env->SetStaticObjectField(g_jsniClass, g_jsni_result, s);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
}

























struct LosJvmFlagWrite {
    DWORD rva;
    unsigned char value;
};
static const LosJvmFlagWrite LOS_JVM_FLAG_WRITES[] = {
    { 0xB93DA4, 1 },
    { 0xB93D0D, 0 },
    { 0xB28AAD, 0 },
};



struct LosJvmFlagRefSite {
    DWORD rva;
    unsigned char bytes[7];
};
static const LosJvmFlagRefSite LOS_JVM_FLAG_REF_SITES[] = {
    { 0x53887E, { 0x80, 0x3D, 0x1F, 0xB5, 0x65, 0x00, 0x00 } },
    { 0x53899B, { 0x80, 0x3D, 0x02, 0xB4, 0x65, 0x00, 0x00 } },
};


struct LosJvmPatchSite {
    DWORD rva;
    unsigned char orig[6];
    unsigned char repl[6];
    int len;
};
static const LosJvmPatchSite LOS_JVM_UNLOCK_SITES[] = {

    { 0x538894, { 0x0F, 0x84, 0xE4, 0x02, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x53889D, { 0x0F, 0x84, 0xDB, 0x02, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x5389B2, { 0x0F, 0x84, 0x04, 0x02, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x5389BB, { 0x0F, 0x84, 0xFB, 0x01, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },

    { 0x538A39, { 0x0F, 0x85, 0xC5, 0x01, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },

    { 0x538363, { 0x74, 0x39, 0x00, 0x00, 0x00, 0x00 }, { 0xEB, 0x39, 0x00, 0x00, 0x00, 0x00 }, 2 },

    { 0x537EFF, { 0x74, 0x66, 0x00, 0x00, 0x00, 0x00 }, { 0xEB, 0x66, 0x00, 0x00, 0x00, 0x00 }, 2 },
    { 0x537F7A, { 0x74, 0x3F, 0x00, 0x00, 0x00, 0x00 }, { 0xEB, 0x3F, 0x00, 0x00, 0x00, 0x00 }, 2 },
    { 0x537FEF, { 0x75, 0x52, 0x00, 0x00, 0x00, 0x00 }, { 0x90, 0x90, 0x00, 0x00, 0x00, 0x00 }, 2 },

    { 0x538466, { 0x0F, 0x85, 0xA8, 0x01, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x53846F, { 0x0F, 0x85, 0x9F, 0x01, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x5384AF, { 0x0F, 0x85, 0xCC, 0x00, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x5384E1, { 0x75, 0x56, 0x00, 0x00, 0x00, 0x00 }, { 0x90, 0x90, 0x00, 0x00, 0x00, 0x00 }, 2 },
    { 0x53867F, { 0x0F, 0x8C, 0xC2, 0x05, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
    { 0x538690, { 0x0F, 0x8C, 0xB1, 0x05, 0x00, 0x00 }, { 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 }, 6 },
};

static unsigned char los_jvm_flag_orig[sizeof(LOS_JVM_FLAG_WRITES) / sizeof(LOS_JVM_FLAG_WRITES[0])];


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





static void jsni_handle_RetransformClass(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1 || !g_jvmti) return;

    jclass cls = (jclass)env->GetObjectArrayElement(args, 0);
    if (!cls) return;


    jvmtiError err = (g_orig_jvmti_RetransformClasses ? g_orig_jvmti_RetransformClasses(g_jvmti, 1, &cls) : g_jvmti->RetransformClasses(1, &cls));
    los_log_jvmti_class_result("RetransformClass", cls, err);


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







static void jsni_handle_RetransformClassLOS(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1 || !g_jvmti || !g_orig_jvmti_RetransformClasses) return;

    jclass cls = (jclass)env->GetObjectArrayElement(args, 0);
    if (!cls) return;


    jvmtiError err = g_orig_jvmti_RetransformClasses(g_jvmti, 1, &cls);
    los_log_jvmti_class_result("RetransformClassLOS", cls, err);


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







static void jsni_handle_RetransformClassesLOSBatch(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1 || !g_jvmti || !g_orig_jvmti_RetransformClasses) return;

    jobjectArray classArray = (jobjectArray)env->GetObjectArrayElement(args, 0);
    if (!classArray) return;

    jsize count = env->GetArrayLength(classArray);
    if (count <= 0) return;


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


    jvmtiError err = g_orig_jvmti_RetransformClasses(g_jvmti, valid, classes);
    for (jsize i = 0; i < valid; i++) {
        los_log_jvmti_class_result("RetransformClassesLOSBatch", classes[i], err);
    }


    for (jsize i = 0; i < valid; i++) {
        env->DeleteLocalRef(classes[i]);
    }
    free(classes);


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
        hotreload_inc();
        err = realRedefine(g_jvmti, 1, &def);
        hotreload_dec();
    } else {
        hotreload_inc();
        err = g_jvmti->RedefineClasses(1, &def);
        hotreload_dec();
    }
    los_log_jvmti_class_result("RedefineClass", cls, err);
    env->ReleaseByteArrayElements(bytecode, data, JNI_ABORT);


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


        for (jsize i = 0; i < valid; i++) {
            jbyteArray jb = (jbyteArray)env->GetObjectArrayElement(bytesArray, i);
            if (jb) env->ReleaseByteArrayElements(jb, byteBuffers[i], JNI_ABORT);
            env->DeleteLocalRef((jobject)defs[i].klass);
        }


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







static void jsni_handle_GetClassInstances(JNIEnv* env, jobjectArray args, jint argCount) {
    if (!g_jvmti) {
        fprintf(stderr, "[LOS] GetClassInstances: g_jvmti is null\n");
        return;
    }

    jint classCount = 0;
    jclass* classes = nullptr;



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





static void jsni_handle_DisableWindow(JNIEnv* env, jobjectArray args, jint argCount) {

    HWND hwnd = FindWindowA("GLFW30", nullptr);
    if (hwnd) {
        ShowWindow(hwnd, SW_HIDE);
    }
}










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

        apply_return_func("User32.dll", "EnableWindow");
        apply_return_func("User32.dll", "FillRect");
        apply_return_func("User32.dll", "SetWindowLongPtrW");
        apply_return_func("User32.dll", "SetWindowLongPtrA");
        g_disableWindowEnabled = true;
        fprintf(stderr, "[LOS] SetDisableWindow: enabled (User32 functions patched, external window ops blocked)\n");
    } else if (!enable && g_disableWindowEnabled) {

        restore_return_func("User32.dll", "EnableWindow");
        restore_return_func("User32.dll", "FillRect");
        restore_return_func("User32.dll", "SetWindowLongPtrW");
        restore_return_func("User32.dll", "SetWindowLongPtrA");
        g_disableWindowEnabled = false;
        fprintf(stderr, "[LOS] SetDisableWindow: disabled (User32 functions restored, external window ops allowed)\n");
    }
}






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







static bool check_reflect_caller_trusted(JNIEnv* env, int skipFrames);
static jboolean JNICALL reflect_impl_$$los_check_reflect(JNIEnv* env, jclass cls);














typedef jobject (*MHN_resolve_fn)(JNIEnv*, jclass, jobject, jclass, jint, jboolean);
typedef void (*MHN_expand_fn)(JNIEnv*, jclass, jobject);
static MHN_resolve_fn g_orig_MHN_resolve = nullptr;
static MHN_expand_fn g_orig_MHN_expand = nullptr;













static jmethodID g_factoryResolveMid = nullptr;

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












static bool register_unsafe_hooks(JNIEnv* env) {







    fprintf(stderr, "[LOS] AntiUnsafe: sun.misc.Unsafe 均为 Java 委托方法，"
                    "native hook 无效，由 Java 层 AntiUnsafe-Java 覆盖\n");
    return true;
#if 0
    jclass unsafeClass = env->FindClass("sun/misc/Unsafe");
    if (!unsafeClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        fprintf(stderr, "[LOS] AntiUnsafe: sun/misc/Unsafe not found\n");
        return false;
    }


    uintptr_t jvmBase, jvmEnd;
    if (!get_jvm_code_range(&jvmBase, &jvmEnd)) {
        fprintf(stderr, "[LOS] AntiUnsafe: cannot get jvm.dll range\n");
        env->DeleteLocalRef(unsafeClass);
        return false;
    }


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


    uintptr_t firstOrigFn = 0;
    int nfOffset = find_native_function_offset(env, unsafeClass,
        methods[0].name, methods[0].sig, methods[0].hookFn,
        jvmBase, jvmEnd, &firstOrigFn);

    if (nfOffset < 0) {
        fprintf(stderr, "[LOS] AntiUnsafe: cannot find _native_function offset, using RegisterNatives only\n");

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


    *methods[0].origPtr = (void*)firstOrigFn;
    fprintf(stderr, "[LOS] AntiUnsafe: _native_function offset = 0x%x, first orig fn = 0x%llx\n",
            nfOffset, (unsigned long long)firstOrigFn);


    for (int i = 1; i < count; i++) {
        jmethodID mid = env->GetMethodID(unsafeClass, methods[i].name, methods[i].sig);
        if (mid) {
            uintptr_t origFn = read_native_function(mid, nfOffset);
            *methods[i].origPtr = (void*)origFn;
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }


    for (int i = 1; i < count; i++) {
        JNINativeMethod m = {(char*)methods[i].name, (char*)methods[i].sig, methods[i].hookFn};
        env->RegisterNatives(unsafeClass, &m, 1);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    fprintf(stderr, "[LOS] AntiUnsafe: RegisterNatives replaced %d methods\n", count);



    if (MH_Initialize() != MH_OK && MH_Initialize() != MH_ERROR_ALREADY_INITIALIZED) {
        fprintf(stderr, "[LOS] AntiUnsafe: MH_Initialize failed\n");
    } else {
        int hooked = 0;
        for (int i = 0; i < count; i++) {
            if (*methods[i].origPtr) {

                void* trampoline = nullptr;
                if (MH_CreateHook((LPVOID)*methods[i].origPtr, methods[i].hookFn, &trampoline) == MH_OK) {
                    if (MH_EnableHook((LPVOID)*methods[i].origPtr) == MH_OK) {
                        hooked++;

                        *methods[i].origPtr = trampoline;
                    }
                }
            }
        }
        fprintf(stderr, "[LOS] AntiUnsafe: inline hooked %d/%d native functions\n", hooked, count);
    }

    env->DeleteLocalRef(unsafeClass);
    return true;
#endif
}








static bool register_jdk_internal_unsafe_hooks(JNIEnv* env) {
    fprintf(stderr, "[LOS] AntiUnsafe: jdk.internal.misc.Unsafe 为 intrinsic native，"
                    "RegisterNatives 受平台保护不可用，由 Java 层防线覆盖\n");
    return true;
#if 0
    jclass unsafeClass = env->FindClass("jdk/internal/misc/Unsafe");
    if (!unsafeClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        fprintf(stderr, "[LOS] AntiUnsafe: jdk/internal/misc/Unsafe not found\n");
        return false;
    }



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
#endif
}




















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


    if (capInfo.can_generate_breakpoint_events) {
        if (ensure_anti_methodhandle_callbacks(g_jvmti)) {

            jvmtiError notifErr = JVMTI_ERROR_NONE;
            if (g_orig_jvmti_SetEventNotificationMode) {
                notifErr = g_orig_jvmti_SetEventNotificationMode(g_jvmti, JVMTI_ENABLE, JVMTI_EVENT_BREAKPOINT, nullptr);
            } else {
                notifErr = g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_BREAKPOINT, nullptr);
            }
            if (notifErr != JVMTI_ERROR_NONE) {
                fprintf(stderr, "[LOS] AntiMethodHandle: enable breakpoint event failed (%d)\n", (int)notifErr);
            }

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




static bool register_reflect_check_natives(JNIEnv* env) {
    if (!g_antiReflectEnabled) return false;

    JNINativeMethod method = {
        (char*)"$$los_check_reflect",
        (char*)"()Z",
        (void*)reflect_impl_$$los_check_reflect
    };

    bool anyRegistered = false;


    jclass fieldClass = env->FindClass("java/lang/reflect/Field");
    if (fieldClass) {



        jint result = env->RegisterNatives(fieldClass, &method, 1);
        if (result == JNI_OK) {
            anyRegistered = true;
            fprintf(stderr, "[LOS] AntiReflect: $$los_check_reflect registered to Field\n");
        } else {
            if (env->ExceptionCheck()) env->ExceptionClear();


        }
        env->DeleteLocalRef(fieldClass);
    } else {
        if (env->ExceptionCheck()) env->ExceptionClear();
    }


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




static bool trigger_reflect_retransform(JNIEnv* env) {
    if (!g_jvmti) {
        fprintf(stderr, "[LOS] AntiReflect: g_jvmti not available, skip retransform\n");
        return false;
    }

    bool anyRetransformed = false;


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

        register_unsafe_hooks(env);

        register_jdk_internal_unsafe_hooks(env);
    }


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

        register_methodhandle_hooks(env);
    }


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






static UINT64 compute_expected_klass64() {
    return 0;
}








#define LOS_DR7_WRITE4_SINGLE ((DWORD64)0x1 | (DWORD64)0x400 \
        | ((DWORD64)0x1 << 16) | ((DWORD64)0x3 << 18))
#define LOS_DR7_WRITE8_DUAL ((DWORD64)0x1 | (DWORD64)0x4 | (DWORD64)0x400 \
        | ((DWORD64)0x1 << 16) | ((DWORD64)0x1 << 20) \
        | ((DWORD64)0x3 << 18) | ((DWORD64)0x3 << 22))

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



static bool klass_watch_addr_is_current(CONTEXT* ctx) {
    if (!g_protectedPlayerRef || !ctx) return false;
    void* oop = *(void**)g_protectedPlayerRef;
    return oop && ((uintptr_t)oop + 8 == ctx->Dr0)
            && (g_compressedKlass || (uintptr_t)oop + 12 == ctx->Dr1);
}













static LONG CALLBACK klass_watch_veh(PEXCEPTION_POINTERS ep) {
    if (!g_klassWatchEnabled && !g_hookWatchEnabled) return EXCEPTION_CONTINUE_SEARCH;
    if (ep->ExceptionRecord->ExceptionCode != EXCEPTION_SINGLE_STEP) return EXCEPTION_CONTINUE_SEARCH;
    CONTEXT* ctx = ep->ContextRecord;
    DWORD64 dr6 = ctx->Dr6;
    InterlockedIncrement(&g_dbTotal);




    if (dr6 & ((DWORD64)1 << 14)) {
        InterlockedIncrement(&g_dbBS);
        ctx->EFlags &= ~(DWORD64)0x100;
        ctx->Dr6 = 0;
        if (g_klassWatchEnabled) ctx->Dr7 |= (g_compressedKlass ? 0x1 : 0x5);
        if (g_hookWatchEnabled) ctx->Dr7 |= 0x10;
        if (t_klassStepping) {
            t_klassStepping = 0;
            if (klass_watch_addr_is_current(ctx)) {

                write_klass_value((void*)(uintptr_t)ctx->Dr0, compute_expected_klass64());
                InterlockedIncrement(&g_klassWatchBlockCount);
                g_klassWatchLastRip = ctx->Rip;


            }

        }
        if (t_hookStepping) {
            t_hookStepping = 0;
            restore_hook_bytes();
        }
        return EXCEPTION_CONTINUE_EXECUTION;
    }






    if (dr6 & 0x3) {
        if (klass_watch_addr_is_current(ctx)) {
            InterlockedIncrement(&g_dbB0Match);
        } else {
            InterlockedIncrement(&g_dbB0Step);
        }
        ctx->Dr7 &= ~(DWORD64)(g_compressedKlass ? 0x1 : 0x5);
        ctx->EFlags |= 0x100;
        ctx->Dr6 = 0;
        t_klassStepping = 1;
        return EXCEPTION_CONTINUE_EXECUTION;
    }

    if (dr6 & ((DWORD64)1 << 2)) {
        InterlockedIncrement(&g_dbB2);
        ctx->Dr7 &= ~(DWORD64)0x10;
        ctx->EFlags |= 0x100;
        ctx->Dr6 = 0;
        t_hookStepping = 1;
        return EXCEPTION_CONTINUE_EXECUTION;
    }





    InterlockedIncrement(&g_dbNoBits);
    ctx->EFlags &= ~(DWORD64)0x100;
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





static void klass_watch_apply_all_threads() {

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
            if (te.th32ThreadID == selfTid) continue;

            HANDLE h = OpenThread(THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_SET_CONTEXT,
                                  FALSE, te.th32ThreadID);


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








    fprintf(stderr, "[LOS] KlassWatch: DR0=%p applied=%d failed=%d open=%d suspend=%d get=%d set=%d verifyGet=%d mismatch=%d first=%s/%lu actual=%llx,%llx,%llx\n",
            (void*)g_klassWatchAddr, okCount, failCount, openFail, suspendFail, getFail, setFail,
            verifyGetFail, mismatchFail, firstFailStage ? firstFailStage : "none", firstFailErr,
            (unsigned long long)firstDr0, (unsigned long long)firstDr1, (unsigned long long)firstDr7);
}









static HANDLE (WINAPI* g_orig_CreateThread)(LPSECURITY_ATTRIBUTES, SIZE_T,
                                            LPTHREAD_START_ROUTINE, LPVOID, DWORD, LPDWORD) = nullptr;

static HANDLE WINAPI klass_watch_hook_CreateThread(LPSECURITY_ATTRIBUTES sa, SIZE_T stackSize,
        LPTHREAD_START_ROUTINE start, LPVOID param, DWORD createFlags, LPDWORD threadId) {
    const bool arm = (g_klassWatchEnabled && g_klassWatchAddr != 0) || g_hookWatchEnabled || g_funcfixDrActive;
    if (!arm) {
        return g_orig_CreateThread(sa, stackSize, start, param, createFlags, threadId);
    }
    if (!(createFlags & CREATE_SUSPENDED)) {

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
    if (g_orig_CreateThread) return;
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


static void klass_watch_install_veh() {
    if (g_klassVehHandle) return;
    g_klassVehHandle = AddVectoredExceptionHandler(1, klass_watch_veh);
    fprintf(stderr, "[LOS] KlassWatch: VEH %s\n", g_klassVehHandle ? "installed" : "FAILED");
}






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
            *const_cast<LONG*>(g_klassWatchOwnerFlag) = 0;
        }
    }
    LONG prev = InterlockedCompareExchange(const_cast<LONG*>(g_klassWatchOwnerFlag), 1, 0);
    g_klassWatchOwner = (prev == 0);
    return g_klassWatchOwner;
}






static void klass_watch_poll_refresh() {
    if (!g_klassWatchEnabled && !g_hookWatchEnabled) return;

    bool needSweep = false;

    if (g_klassWatchEnabled && g_protectedPlayerRef) {


        static LONG lastPrintedCount = 0;
        static ULONGLONG lastPrintedTick = 0;
        LONG curCount = g_klassWatchBlockCount;
        if (curCount != lastPrintedCount && GetTickCount64() - lastPrintedTick >= 1000) {
            fprintf(stderr, "[LOS] KlassWatch: BLOCKED hostile klass writes (total=%ld, +%ld/s, lastRIP=%p)\n",
                    curCount, curCount - lastPrintedCount, (void*)g_klassWatchLastRip);
            lastPrintedCount = curCount;
            lastPrintedTick = GetTickCount64();
        }


        static ULONGLONG lastDiagTick = 0;
        if (GetTickCount64() - lastDiagTick >= 5000) {
            void* curOop = *(void**)g_protectedPlayerRef;
            fprintf(stderr, "[LOS] KlassWatch diag: #DB=%ld B0match=%ld B0step=%ld BS=%ld noBits=%ld B2=%ld watch=%p hook=%p\n",
                    g_dbTotal, g_dbB0Match, g_dbB0Step, g_dbBS, g_dbNoBits, g_dbB2,
                    (void*)g_klassWatchAddr, (void*)g_hookWatchAddr);
            lastDiagTick = GetTickCount64();
        }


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

    if (g_hookWatchEnabled) {
        static ULONGLONG lastHookDiagTick = 0;
        if (GetTickCount64() - lastHookDiagTick >= 5000) {
            fprintf(stderr, "[LOS] HookWatch: DR2 restored jvmRedefineClasses hook %ld times\n",
                    g_hookWatchRestoreCount);
            lastHookDiagTick = GetTickCount64();
        }
    }


    static int sweepCounter = 1000;
    if (needSweep || ++sweepCounter >= 40) {
        sweepCounter = 0;
        klass_watch_apply_all_threads();
    }
}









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














static void jsni_handle_NativeForceKill(JNIEnv* env, jobjectArray args, jint argCount) {

    if (!g_nativeAttackMode) return;
    if (argCount < 1 || !g_jsniClass) return;

    jobject entityObj = env->GetObjectArrayElement(args, 0);
    if (!entityObj) return;


    jobject entityGlobal = env->NewGlobalRef(entityObj);
    env->DeleteLocalRef(entityObj);

    jclass entityClass = env->GetObjectClass(entityGlobal);


    jclass unsafeClass = env->FindClass("sun/misc/Unsafe");
    if (!unsafeClass || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        unsafeClass = (jclass)env->NewGlobalRef(env->FindClass("sun/misc/Unsafe"));
    }
    jfieldID unsafeField = unsafeClass ? env->GetStaticFieldID(unsafeClass, "theUnsafe", "Lsun/misc/Unsafe;") : nullptr;
    jobject unsafeObj = (unsafeField && unsafeClass) ? env->GetStaticObjectField(unsafeClass, unsafeField) : nullptr;


    jclass livingClass = env->FindClass("net/minecraft/world/entity/LivingEntity");
    jclass entityBaseClass = env->FindClass("net/minecraft/world/entity/Entity");
    jclass removalReasonClass = env->FindClass("net/minecraft/world/entity/Entity$RemovalReason");


    jfieldID healthField = livingClass ? env->GetFieldID(livingClass, "health", "F") : nullptr;
    if (!healthField && livingClass) {

        healthField = env->GetFieldID(livingClass, "f_19789_", "F");
    }

    jfieldID deadField = livingClass ? env->GetFieldID(livingClass, "dead", "Z") : nullptr;
    if (!deadField && livingClass) {
        deadField = env->GetFieldID(livingClass, "f_20889_", "Z");
    }
    if (!deadField && entityBaseClass) {
        deadField = env->GetFieldID(entityBaseClass, "dead", "Z");
    }

    jfieldID deathTimeField = livingClass ? env->GetFieldID(livingClass, "deathTime", "I") : nullptr;
    if (!deathTimeField && livingClass) {
        deathTimeField = env->GetFieldID(livingClass, "f_20890_", "I");
    }

    jfieldID removalReasonField = entityBaseClass ? env->GetFieldID(entityBaseClass, "removalReason", "Lnet/minecraft/world/entity/Entity$RemovalReason;") : nullptr;


    jfieldID hurtTimeField = livingClass ? env->GetFieldID(livingClass, "hurtTime", "I") : nullptr;
    if (!hurtTimeField && livingClass) { if (env->ExceptionCheck()) env->ExceptionClear(); hurtTimeField = env->GetFieldID(livingClass, "f_20891_", "I"); }
    jfieldID hurtDurationField = livingClass ? env->GetFieldID(livingClass, "hurtDuration", "I") : nullptr;
    if (!hurtDurationField && livingClass) { if (env->ExceptionCheck()) env->ExceptionClear(); hurtDurationField = env->GetFieldID(livingClass, "f_20892_", "I"); }
    jfieldID invulnerableTimeField = livingClass ? env->GetFieldID(livingClass, "invulnerableTime", "I") : nullptr;
    if (!invulnerableTimeField && livingClass) { if (env->ExceptionCheck()) env->ExceptionClear(); invulnerableTimeField = env->GetFieldID(livingClass, "f_20890_", "I"); }
    jfieldID invulnerableField = entityBaseClass ? env->GetFieldID(entityBaseClass, "invulnerable", "Z") : nullptr;
    if (!invulnerableField && entityBaseClass) { if (env->ExceptionCheck()) env->ExceptionClear(); invulnerableField = env->GetFieldID(entityBaseClass, "f_14676_", "Z"); }


    if (unsafeObj && unsafeClass) {
        jclass unsafeCls = env->GetObjectClass(unsafeObj);

        jmethodID putFloat = env->GetMethodID(unsafeCls, "putFloat", "(Ljava/lang/Object;JF)V");

        jmethodID putBoolean = env->GetMethodID(unsafeCls, "putBoolean", "(Ljava/lang/Object;JZ)V");

        jmethodID putInt = env->GetMethodID(unsafeCls, "putInt", "(Ljava/lang/Object;JI)V");

        jmethodID fieldOffset = env->GetMethodID(unsafeCls, "objectFieldOffset", "(Ljava/lang/reflect/Field;)J");

        jmethodID putObject = env->GetMethodID(unsafeCls, "putObject", "(Ljava/lang/Object;JLjava/lang/Object;)V");


        if (putFloat && fieldOffset && healthField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, healthField);
            env->CallVoidMethod(unsafeObj, putFloat, entityGlobal, off, (jfloat)(-3.4028235E38F));
        }

        if (putBoolean && fieldOffset && deadField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, deadField);
            env->CallVoidMethod(unsafeObj, putBoolean, entityGlobal, off, JNI_TRUE);
        }

        if (putInt && fieldOffset && deathTimeField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, deathTimeField);
            env->CallVoidMethod(unsafeObj, putInt, entityGlobal, off, (jint)100);
        }

        if (putInt && fieldOffset && hurtTimeField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, hurtTimeField);
            env->CallVoidMethod(unsafeObj, putInt, entityGlobal, off, (jint)0);
        }

        if (putInt && fieldOffset && hurtDurationField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, hurtDurationField);
            env->CallVoidMethod(unsafeObj, putInt, entityGlobal, off, (jint)0);
        }

        if (putInt && fieldOffset && invulnerableTimeField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, invulnerableTimeField);
            env->CallVoidMethod(unsafeObj, putInt, entityGlobal, off, (jint)0);
        }

        if (putBoolean && fieldOffset && invulnerableField) {
            jlong off = env->CallLongMethod(unsafeObj, fieldOffset, invulnerableField);
            env->CallVoidMethod(unsafeObj, putBoolean, entityGlobal, off, JNI_FALSE);
        }

        if (putObject && fieldOffset && removalReasonField && removalReasonClass) {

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


    if (livingClass && entityBaseClass) {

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

                    jfieldID healthIdField = env->GetStaticFieldID(livingClass, "DATA_HEALTH_ID", "Lnet/minecraft/network/syncher/EntityDataAccessor;");
                    if (!healthIdField && env->ExceptionCheck()) env->ExceptionClear();
                    if (healthIdField) {
                        jobject accessor = env->GetStaticObjectField(livingClass, healthIdField);
                        if (accessor) {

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


    if (entityBaseClass && removalReasonClass) {
        jfieldID killedField = env->GetStaticFieldID(removalReasonClass, "KILLED", "Lnet/minecraft/world/entity/Entity$RemovalReason;");
        jobject killedEnum = killedField ? env->GetStaticObjectField(removalReasonClass, killedField) : nullptr;

        jmethodID removeMethod = env->GetMethodID(entityBaseClass, "remove", "(Lnet/minecraft/world/entity/Entity$RemovalReason;)V");
        if (removeMethod && killedEnum) {
            env->CallVoidMethod(entityGlobal, removeMethod, killedEnum);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();

        jmethodID discardMethod = env->GetMethodID(entityBaseClass, "discard", "()V");
        if (discardMethod) {
            env->CallVoidMethod(entityGlobal, discardMethod);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();

        jmethodID killMethod = env->GetMethodID(entityBaseClass, "kill", "()V");
        if (killMethod) {
            env->CallVoidMethod(entityGlobal, killMethod);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (killedEnum) env->DeleteLocalRef(killedEnum);
    }


    if (livingClass) {
        jmethodID setHealthMethod = env->GetMethodID(livingClass, "setHealth", "(F)V");
        if (!setHealthMethod) { if (env->ExceptionCheck()) env->ExceptionClear(); setHealthMethod = env->GetMethodID(livingClass, "m_21153_", "(F)V"); }
        if (setHealthMethod) {
            env->CallVoidMethod(entityGlobal, setHealthMethod, (jfloat)0.0F);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }


    if (entityClass) env->DeleteLocalRef(entityClass);
    if (unsafeObj) env->DeleteLocalRef(unsafeObj);
    if (unsafeClass) {   }
    if (livingClass) env->DeleteLocalRef(livingClass);
    if (entityBaseClass) env->DeleteLocalRef(entityBaseClass);
    if (removalReasonClass) env->DeleteLocalRef(removalReasonClass);
    if (env->ExceptionCheck()) env->ExceptionClear();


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















static void jsni_handle_HeapScanKillEntities(JNIEnv* env, jobjectArray args, jint argCount) {

    if (!g_nativeAttackMode) return;
    if (!g_jvmti || !g_jsniClass) return;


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


    jint classCount = 0;
    jclass* classes = nullptr;
    if ((g_orig_jvmti_GetLoadedClasses ? g_orig_jvmti_GetLoadedClasses(g_jvmti, &classCount, &classes) : g_jvmti->GetLoadedClasses(&classCount, &classes)) != JVMTI_ERROR_NONE) {
        env->DeleteLocalRef(livingClass);
        return;
    }


    jint scanCount = 0;
    for (jint i = 0; i < classCount; i++) {
        if (!classes[i]) continue;
        if (env->IsAssignableFrom(classes[i], livingClass) == JNI_TRUE) {
            scanCount++;
        }
    }
    g_jvmti->Deallocate((unsigned char*)classes);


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


    static const char* gdiFuncNames[GDI_HOOK_COUNT] = {
        "BitBlt", "StretchBlt", "TextOutA", "TextOutW",
        "DrawTextA", "DrawTextW", "Polyline", "Rectangle",
        "FillRect", "SetPixelV"
    };

    if (enable && !g_gdiGuardEnabled) {

        int hookCount = 0;
        for (int i = 0; i < GDI_HOOK_COUNT; i++) {
            void* addr = (void*)GetProcAddress(gdi32, gdiFuncNames[i]);
            if (!addr) continue;

            g_gdiHooks[hookCount].funcName = gdiFuncNames[i];
            g_gdiHooks[hookCount].origAddr = addr;


            int patchLen = 0;
            while (patchLen < 3) {
                patchLen += x64_insn_len((BYTE*)addr + patchLen);
            }
            if (patchLen > 16) continue;


            std::memcpy(g_gdiHooks[hookCount].origBytes, addr, patchLen);
            g_gdiHooks[hookCount].patchLen = patchLen;


            DWORD old;
            VirtualProtect(addr, patchLen, PAGE_EXECUTE_READWRITE, &old);
            std::memcpy(addr, GDI_PATCH_BYTES, 3);

            for (int j = 3; j < patchLen; j++) {
                ((BYTE*)addr)[j] = 0x90;
            }
            VirtualProtect(addr, patchLen, old, &old);

            hookCount++;
        }
        g_gdiGuardEnabled = true;
        fprintf(stderr, "[LOS] SetGdiGuard: enabled, hooked %d GDI functions\n", hookCount);
    } else if (!enable && g_gdiGuardEnabled) {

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


void WINAPI hook_glFlush(void) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) {
        return;
    }
    if (g_orig_glFlush) {
        g_orig_glFlush();
    }
}


void WINAPI hook_glFinish(void) {
    if (g_renderGuardEnabled && !g_inNormalRender && !g_inLosRender) {
        return;
    }
    if (g_orig_glFinish) {
        g_orig_glFinish();
    }
}




typedef void (WINAPI *glDrawRangeElementsFn)(unsigned int, unsigned int, unsigned int, int, unsigned int, const void*);
typedef void (WINAPI *glDrawArraysInstancedFn)(unsigned int, int, int, int);
typedef void (WINAPI *glDrawElementsInstancedFn)(unsigned int, int, unsigned int, const void*, int);
typedef void (WINAPI *glMultiDrawArraysFn)(unsigned int, const int*, const int*, int);
typedef void (WINAPI *glMultiDrawElementsFn)(unsigned int, const int*, unsigned int, const void* const*, int);
typedef void (WINAPI *glBlitFramebufferFn)(int, int, int, int, int, int, int, int, unsigned int, unsigned int);

typedef void* (WINAPI *wglGetProcAddressFn)(const char*);

static glDrawRangeElementsFn g_orig_glDrawRangeElements = nullptr;
static glDrawArraysInstancedFn g_orig_glDrawArraysInstanced = nullptr;
static glDrawElementsInstancedFn g_orig_glDrawElementsInstanced = nullptr;
static glMultiDrawArraysFn g_orig_glMultiDrawArrays = nullptr;
static glMultiDrawElementsFn g_orig_glMultiDrawElements = nullptr;
static glBlitFramebufferFn g_orig_glBlitFramebuffer = nullptr;
static wglGetProcAddressFn g_orig_wglGetProcAddress = nullptr;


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


static void hookKnownExtFunc(HMODULE opengl32) {
    if (!opengl32) return;

    void* wglGetProcAddr = (void*)GetProcAddress(opengl32, "wglGetProcAddress");
    if (!wglGetProcAddr) return;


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

        typedef void* (WINAPI *WglGetProcFn)(const char*);
        WglGetProcFn wglGet = (WglGetProcFn)wglGetProcAddr;
        void* addr = wglGet(name);
        if (!addr) continue;
        if (g_hookedExtAddrs.find(addr) != g_hookedExtAddrs.end()) continue;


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



            continue;
        }

        if (MH_CreateHook(addr, hookFn, origPtr) == MH_OK) {
            MH_EnableHook(addr);
            g_hookedExtAddrs[addr] = true;
            fprintf(stderr, "[LOS] SetRenderGuard: hooked ext func %s at %p\n", name, addr);
        }
    }
}







static HMODULE findGlfwModule();
typedef void (WINAPI *glfwSwapBuffersFn)(void* window);
static glfwSwapBuffersFn g_orig_glfwSwapBuffers = nullptr;


static BYTE* g_glfwSwapBuffersAddr = nullptr;
static BYTE g_glfwSwapBuffersOriginalBytes[14];
static bool g_glfwSwapBuffersSaved = false;


static void callOriginalGlfwSwapBuffers(void* window) {
    if (!g_glfwSwapBuffersSaved || !g_glfwSwapBuffersAddr) return;


    BYTE currentBytes[14];
    memcpy(currentBytes, g_glfwSwapBuffersAddr, 14);


    DWORD oldProtect;
    VirtualProtect(g_glfwSwapBuffersAddr, 14, PAGE_EXECUTE_READWRITE, &oldProtect);
    memcpy(g_glfwSwapBuffersAddr, g_glfwSwapBuffersOriginalBytes, 14);
    VirtualProtect(g_glfwSwapBuffersAddr, 14, oldProtect, &oldProtect);


    typedef void (WINAPI *glfwSwapBuffersFn)(void*);
    ((glfwSwapBuffersFn)g_glfwSwapBuffersAddr)(window);


    VirtualProtect(g_glfwSwapBuffersAddr, 14, PAGE_EXECUTE_READWRITE, &oldProtect);
    memcpy(g_glfwSwapBuffersAddr, currentBytes, 14);
    VirtualProtect(g_glfwSwapBuffersAddr, 14, oldProtect, &oldProtect);
}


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

        JNIEnv* env = nullptr;
        bool attached = false;
        jint status = g_jvm->GetEnv((void**)&env, JNI_VERSION_1_8);
        if (status == JNI_EDETACHED) {
            if (g_jvm->AttachCurrentThread((void**)&env, nullptr) == JNI_OK) {
                attached = true;
            }
        }

        if (env) {

            jclass bridgeClass = env->FindClass("com/ryjs/reflection/client/render/TaiChiRenderBridge");
            if (bridgeClass) {
                jmethodID beforeSwap = env->GetStaticMethodID(bridgeClass, "beforeSwap", "()V");
                if (beforeSwap) {
                    env->CallStaticVoidMethod(bridgeClass, beforeSwap);
                    if (env->ExceptionCheck()) env->ExceptionClear();
                }
                env->DeleteLocalRef(bridgeClass);
            }


            jclass rendererClass = env->FindClass("com/lx/loveofszh/client/render/LxEntityRenderer");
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


        callOriginalGlfwSwapBuffers(window);
    } else {

        if (g_orig_glfwSwapBuffers) {
            g_orig_glfwSwapBuffers(window);
        }
    }


    g_inLosRender = false;
}


static HMODULE findGlfwModule() {
    HMODULE hGlfw = GetModuleHandleA("glfw.dll");
    if (!hGlfw) hGlfw = GetModuleHandleA("glfw3.dll");
    if (!hGlfw) hGlfw = GetModuleHandleA("lwjgl_glfw.dll");
    if (!hGlfw) {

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


void* WINAPI hook_wglGetProcAddress(const char* name) {
    if (!g_orig_wglGetProcAddress) return nullptr;
    void* addr = g_orig_wglGetProcAddress(name);
    if (!addr) return nullptr;


    if (g_hookedExtAddrs.find(addr) != g_hookedExtAddrs.end()) {
        return addr;
    }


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


        void* glDrawElementsAddr = (void*)GetProcAddress(opengl32, "glDrawElements");
        if (glDrawElementsAddr) {
            if (MH_CreateHook(glDrawElementsAddr, &hook_glDrawElements, (LPVOID*)&g_orig_glDrawElements) == MH_OK) {
                MH_EnableHook(glDrawElementsAddr);
            }
        }


        void* glDrawArraysAddr = (void*)GetProcAddress(opengl32, "glDrawArrays");
        if (glDrawArraysAddr) {
            if (MH_CreateHook(glDrawArraysAddr, &hook_glDrawArrays, (LPVOID*)&g_orig_glDrawArrays) == MH_OK) {
                MH_EnableHook(glDrawArraysAddr);
            }
        }


        void* glFlushAddr = (void*)GetProcAddress(opengl32, "glFlush");
        if (glFlushAddr) {
            if (MH_CreateHook(glFlushAddr, &hook_glFlush, (LPVOID*)&g_orig_glFlush) == MH_OK) {
                MH_EnableHook(glFlushAddr);
            }
        }


        void* glFinishAddr = (void*)GetProcAddress(opengl32, "glFinish");
        if (glFinishAddr) {
            if (MH_CreateHook(glFinishAddr, &hook_glFinish, (LPVOID*)&g_orig_glFinish) == MH_OK) {
                MH_EnableHook(glFinishAddr);
            }
        }


        void* wglGetProcAddr = (void*)GetProcAddress(opengl32, "wglGetProcAddress");
        if (wglGetProcAddr) {
            if (MH_CreateHook(wglGetProcAddr, &hook_wglGetProcAddress, (LPVOID*)&g_orig_wglGetProcAddress) == MH_OK) {
                MH_EnableHook(wglGetProcAddr);
            }
        }




        hookKnownExtFunc(opengl32);




        saveGlfwSwapBuffersBytes();
        HMODULE hGlfw = findGlfwModule();
        if (hGlfw) {
            void* glfwSwapBuffersAddr = (void*)GetProcAddress(hGlfw, "glfwSwapBuffers");
            if (glfwSwapBuffersAddr) {
                if (MH_CreateHook(glfwSwapBuffersAddr, &hook_glfwSwapBuffers, (LPVOID*)&g_orig_glfwSwapBuffers) == MH_OK) {
                    MH_EnableHook(glfwSwapBuffersAddr);
                    if (g_glfwSwapBuffersSaved && g_glfwSwapBuffersAddr == (BYTE*)glfwSwapBuffersAddr) {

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

        void* wglGetProcAddr = (void*)GetProcAddress(opengl32, "wglGetProcAddress");
        if (wglGetProcAddr) MH_DisableHook(wglGetProcAddr);

        HMODULE hGlfw = findGlfwModule();
        if (hGlfw) {
            void* glfwSwapBuffersAddr = (void*)GetProcAddress(hGlfw, "glfwSwapBuffers");
            if (glfwSwapBuffersAddr) MH_DisableHook(glfwSwapBuffersAddr);
        }
        g_orig_glfwSwapBuffers = nullptr;

        for (auto& pair : g_hookedExtAddrs) {
            MH_DisableHook(pair.first);
        }
        g_hookedExtAddrs.clear();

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


    if (g_orig_glClear) {
        g_orig_glClear(mask);
    } else {

        HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
        if (opengl32) {
            typedef void (WINAPI *glClearFn)(unsigned int);
            glClearFn fn = (glClearFn)GetProcAddress(opengl32, "glClear");
            if (fn) fn(mask);
        }
    }
}










static void jsni_handle_BeginLosRender(JNIEnv* env, jobjectArray args, jint argCount) {
    g_inLosRender = true;
}







static void jsni_handle_EndLosRender(JNIEnv* env, jobjectArray args, jint argCount) {
    g_inLosRender = false;
}







static void jsni_handle_NativeGlFlush(JNIEnv* env, jobjectArray args, jint argCount) {
    if (g_orig_glFlush) {
        g_orig_glFlush();
    }
}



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
#define LX_GL_DEPTH_WRITEMASK              0x0B72u
#define LX_GL_SRC_ALPHA                    0x0302u
#define LX_GL_ONE_MINUS_SRC_ALPHA          0x0303u
#define LX_GL_BLEND_SRC_RGB                0x80C1u
#define LX_GL_BLEND_DST_RGB                0x80C0u
#define LX_GL_DRAW_BUFFER                  0x0C01u
#define LX_GL_FRONT                        0x0404u
#define LX_GL_BACK                         0x0405u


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



static PFN_lxDrawElementsInstanced lxDrawElementsInstanced = nullptr;
static PFN_lxDrawRangeElements lxDrawRangeElements = nullptr;
static PFN_lxDrawArrays lxDrawArrays = nullptr;
static PFN_lxBlendFunc lxBlendFunc = nullptr;
static PFN_lxDepthMask lxDepthMask = nullptr;
static PFN_lxDrawBuffer lxDrawBuffer = nullptr;
static PFN_lxGetError lxGetError = nullptr;
static bool g_lxGlFuncsLoaded = false;




typedef void* (WINAPI *LxWglGetProcFn)(const char*);
static void* lxWglSafe(LxWglGetProcFn wglGet, const char* name) {
    void* p = wglGet(name);
    if (p == nullptr || (uintptr_t)p <= 0xFFF) return nullptr;
    return p;
}


static void lxEnsureGlFuncs() {
    if (g_lxGlFuncsLoaded) return;
    g_lxGlFuncsLoaded = true;

    HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
    if (!opengl32) {
        fprintf(stderr, "[LOS] lxEnsureGlFuncs: opengl32.dll 未加载\n");
        return;
    }


    LxWglGetProcFn wglGet = (LxWglGetProcFn)GetProcAddress(opengl32, "wglGetProcAddress");
    if (!wglGet) {
        fprintf(stderr, "[LOS] lxEnsureGlFuncs: wglGetProcAddress 未找到\n");
        return;
    }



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


    void* _wglExported = (void*)GetProcAddress(opengl32, "wglGetProcAddress");
    fprintf(stderr,
        "[LOS] GL func source: wglGetProcAddress=%p opengl32Export=%p (same=%d)\n"
        "[LOS] GL func source: glGetIntegerv=%p glIsEnabled=%p glEnable=%p glGetError=%p glDrawElements=%p\n",
        (void*)wglGet, _wglExported, (wglGet == _wglExported) ? 1 : 0,
        (void*)lxGetIntegerv, (void*)lxIsEnabled, (void*)lxEnable, (void*)lxGetError, (void*)lxDrawElements);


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


static int lxReadIntBE(const unsigned char* p) {
    return ((int)p[0] << 24) | ((int)p[1] << 16) | ((int)p[2] << 8) | (int)p[3];
}
static float lxReadFloatBE(const unsigned char* p) {
    int i = lxReadIntBE(p);
    float f;
    std::memcpy(&f, &i, sizeof(float));
    return f;
}



static std::vector<unsigned char> lxReadByteBuffer(JNIEnv* env, jobject bbObj) {
    std::vector<unsigned char> result;
    if (!bbObj) return result;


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


static void lxMatIdentity(float* m) {
    std::memset(m, 0, 16 * sizeof(float));
    m[0] = m[5] = m[10] = m[15] = 1.0f;
}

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


static ULONG_PTR g_lxGdiplusToken = 0;
static bool g_lxGdiplusInit = false;

static void lxEnsureGdiplus() {
    if (!g_lxGdiplusInit) {
        Gdiplus::GdiplusStartupInput input;
        Gdiplus::GdiplusStartup(&g_lxGdiplusToken, &input, nullptr);
        g_lxGdiplusInit = true;
    }
}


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


static bool lxUploadModelToGpu() {
    if (!lxGenBuffers || !lxBindBuffer || !lxBufferData) return false;

    g_lxModelParts.clear();
    g_lxModelParts.reserve(g_lxPartStaging.size());


    if (lxGenVertexArrays) lxGenVertexArrays(1, &g_lxVao);


    for (const auto& s : g_lxPartStaging) {
        LxModelPart part;
        part.name = s.name;
        std::memcpy(part.matrix, s.matrix, sizeof(part.matrix));
        part.indexCount = (int)s.indices.size();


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


        if (lxBindVertexArray) lxBindVertexArray(0);

        g_lxModelParts.push_back(part);
    }
    lxBindBuffer(LX_GL_ARRAY_BUFFER, 0);
    lxBindBuffer(LX_GL_ELEMENT_ARRAY_BUFFER, 0);


    if (!g_lxTextureStaging.empty() && lxGenTextures && lxBindTexture && lxTexImage2D) {
        int texW = 0, texH = 0;
        std::vector<unsigned char> rgba = lxDecodePngToRgba(
            g_lxTextureStaging.data(), (int)g_lxTextureStaging.size(), &texW, &texH);
        if (!rgba.empty() && texW > 0 && texH > 0) {
            lxGenTextures(1, &g_lxTexture);
            lxBindTexture(LX_GL_TEXTURE_2D, g_lxTexture);
            lxTexImage2D(LX_GL_TEXTURE_2D, 0, (LxGLint)0x8058  ,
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


    g_lxShaderProgram = lxCreateShaderProgram();
    if (!g_lxShaderProgram) {
        fprintf(stderr, "[LOS] LxEntity: 着色器程序创建失败\n");
        return false;
    }
    return true;
}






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





static void jsni_handle_UploadLxModelDone(JNIEnv* env, jobjectArray args, jint argCount) {
    AcquireSRWLockExclusive(&g_lxStateLock);
    g_lxModelDataReady = true;
    ReleaseSRWLockExclusive(&g_lxStateLock);
}





static void jsni_handle_UploadLxEntityState(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject bbObj = env->GetObjectArrayElement(args, 0);
    if (!bbObj) return;
    std::vector<unsigned char> data = lxReadByteBuffer(env, bbObj);
    env->DeleteLocalRef(bbObj);
    if (env->ExceptionCheck()) env->ExceptionClear();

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




static void jsni_handle_RenderLxEntityNative(JNIEnv* env, jobjectArray args, jint argCount) {
    AcquireSRWLockExclusive(&g_lxStateLock);
    g_lxRenderRequested = true;
    ReleaseSRWLockExclusive(&g_lxStateLock);
    lxOverlayWake();
}
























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

    code[off++] = 0x48; code[off++] = 0x83; code[off++] = 0xEC; code[off++] = 0x08;

    for (int i = 0; i < n; i++) {
        code[off++] = 0x48; code[off++] = 0x8B; code[off++] = 0x84; code[off++] = 0x24;
        int src = 0x30 + 8 * i;
        for (int b = 0; b < 4; b++) code[off++] = (unsigned char)((src >> (8 * b)) & 0xFF);
        code[off++] = 0x48; code[off++] = 0x89; code[off++] = 0x84; code[off++] = 0x24;
        int dst = 0x20 + 8 * i;
        for (int b = 0; b < 4; b++) code[off++] = (unsigned char)((dst >> (8 * b)) & 0xFF);
    }




    code[off++] = 0xFF; code[off++] = 0x15;
    int disp = 10;
    code[off++] = (unsigned char)(disp & 0xFF);
    code[off++] = (unsigned char)((disp >> 8) & 0xFF);
    code[off++] = (unsigned char)((disp >> 16) & 0xFF);
    code[off++] = (unsigned char)((disp >> 24) & 0xFF);

    code[off++] = 0x48; code[off++] = 0x83; code[off++] = 0xC4; code[off++] = 0x08;

    code[off++] = 0xC3;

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









static void lxDrawBoundIndexed(LxGLsizei count) {
    if (count <= 0) return;

    static bool s_drawOnceLogged = false;
    auto logOnce = [&]() {
        if (!s_drawOnceLogged) {
            s_drawOnceLogged = true;
            fprintf(stderr, "[LOS] LxEntity draw: draw call returned OK (count=%d)\n", (int)count);
        }
    };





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

    if (lxDrawElementsInstanced) {
        if (lxBuildDrawStub((void*)lxDrawElementsInstanced, 1)) {
            ((PFN_lxDrawElementsInstanced)(void*)g_drawStub.code)(LX_GL_TRIANGLES, count, LX_GL_UNSIGNED_INT, (const void*)0, 1);
        } else {
            lxDrawElementsInstanced(LX_GL_TRIANGLES, count, LX_GL_UNSIGNED_INT, (const void*)0, 1);
        }
        logOnce();
        return;
    }

    if (lxDrawRangeElements) {
        if (lxBuildDrawStub((void*)lxDrawRangeElements, 2)) {
            ((PFN_lxDrawRangeElements)(void*)g_drawStub.code)(LX_GL_TRIANGLES, 0, (LxGLuint)(count - 1), count, LX_GL_UNSIGNED_INT, (const void*)0);
        } else {
            lxDrawRangeElements(LX_GL_TRIANGLES, 0, (LxGLuint)(count - 1), count, LX_GL_UNSIGNED_INT, (const void*)0);
        }
        logOnce();
    }
}





static void lxLogGlError(const char* phase) {
    if (!lxGetError) return;
    LxGLuint err = lxGetError();
    if (err != 0) {
        fprintf(stderr, "[LOS] LxEntity GL error after %s: 0x%X\n", phase, (unsigned)err);
    }
}





static void drawLxEntityNative() {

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

    lxLogGlError("state-save");


    if (lxEnable) lxEnable(LX_GL_BLEND);
    if (lxBlendFunc) lxBlendFunc(LX_GL_SRC_ALPHA, LX_GL_ONE_MINUS_SRC_ALPHA);
    if (lxDisable) lxDisable(LX_GL_CULL_FACE);
    if (lxDisable) lxDisable(LX_GL_DEPTH_TEST);
    if (lxDepthMask) lxDepthMask((LxGLboolean)0);


    lxUseProgram(g_lxShaderProgram);
    LxGLint locProj = lxGetUniformLocation ? lxGetUniformLocation(g_lxShaderProgram, "uProjection") : -1;
    LxGLint locView = lxGetUniformLocation ? lxGetUniformLocation(g_lxShaderProgram, "uView") : -1;
    LxGLint locModel = lxGetUniformLocation ? lxGetUniformLocation(g_lxShaderProgram, "uModel") : -1;
    LxGLint locTex = lxGetUniformLocation ? lxGetUniformLocation(g_lxShaderProgram, "uTexture") : -1;

    if (locProj >= 0 && lxUniformMatrix4fv) lxUniformMatrix4fv(locProj, 1, (LxGLboolean)0, g_lxProjection);
    if (locView >= 0 && lxUniformMatrix4fv) lxUniformMatrix4fv(locView, 1, (LxGLboolean)0, g_lxView);
    if (locTex >= 0 && lxUniform1i) lxUniform1i(locTex, 0);


    if (lxActiveTexture) lxActiveTexture(LX_GL_TEXTURE0);
    if (lxBindTexture) lxBindTexture(LX_GL_TEXTURE_2D, g_lxTexture);


    if (lxBindVertexArray) lxBindVertexArray(g_lxVao);
    lxLogGlError("state-setup");


    bool prevInLos = g_inLosRender;
    g_inLosRender = true;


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


    float limbSwing = sinf(g_lxWalkPos * 2.0f) * g_lxWalkSpeed * 1.5f;
    int partIdx = 0;
    for (const auto& part : g_lxModelParts) {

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

        float tmpC[16], model[16];
        lxMatMultiply(tmpC, entityBase, anim);
        lxMatMultiply(model, tmpC, part.matrix);
        if (locModel >= 0 && lxUniformMatrix4fv) lxUniformMatrix4fv(locModel, 1, (LxGLboolean)0, model);


        if (lxBindVertexArray) lxBindVertexArray(part.vao);

        if (partIdx == 0) {
            fprintf(stderr, "[LOS] LxEntity draw: about to draw part 0 (%s, vao=%u, idx=%d)\n",
                    part.name.c_str(), (unsigned)part.vao, (int)part.indexCount);
        }
        lxDrawBoundIndexed(part.indexCount);
        partIdx++;
    }
    lxLogGlError("draw-parts");


    g_inLosRender = prevInLos;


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
















static void drawDeathScreenGdiOnHdc(HDC hdc) {
    if (!hdc) return;


    HWND hwnd = WindowFromDC(hdc);
    RECT rc;
    int width, height;
    if (hwnd && GetClientRect(hwnd, &rc)) {
        width = rc.right - rc.left;
        height = rc.bottom - rc.top;
    } else {

        width = GetDeviceCaps(hdc, HORZRES);
        height = GetDeviceCaps(hdc, VERTRES);
    }
    if (width <= 0 || height <= 0) return;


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


    HDC memDC = CreateCompatibleDC(hdc);
    HBITMAP memBM = CreateCompatibleBitmap(hdc, width, height);
    HBITMAP oldBM = (HBITMAP)SelectObject(memDC, memBM);


    HBRUSH blackBrush = CreateSolidBrush(RGB(0, 0, 0));
    RECT fullRc = {0, 0, width, height};
    FillRect(memDC, &fullRc, blackBrush);
    DeleteObject(blackBrush);

    SetBkMode(memDC, TRANSPARENT);


    HFONT bigFont = CreateFontA(56, 0, 0, 0, FW_BOLD, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
        DEFAULT_QUALITY, DEFAULT_PITCH | FF_SWISS, "Arial");
    HFONT oldFont = (HFONT)SelectObject(memDC, bigFont);
    SetTextColor(memDC, RGB(255, 255, 0));
    const char* tag = "[LoveOFSzh]";
    RECT tagRc = {0, height / 3, width, height / 3 + 70};
    DrawTextA(memDC, tag, -1, &tagRc, DT_CENTER | DT_SINGLELINE);


    SetTextColor(memDC, RGB(255, 0, 0));
    const char* died = "You Died";
    RECT diedRc = {0, height / 3 + 70, width, height / 3 + 150};
    DrawTextA(memDC, died, -1, &diedRc, DT_CENTER | DT_SINGLELINE);


    HFONT smallFont = CreateFontA(24, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
        DEFAULT_QUALITY, DEFAULT_PITCH | FF_SWISS, "Arial");
    SelectObject(memDC, smallFont);
    SetTextColor(memDC, RGB(180, 180, 180));
    const char* hint = "Permanent Death";
    RECT hintRc = {0, height * 2 / 3, width, height * 2 / 3 + 30};
    DrawTextA(memDC, hint, -1, &hintRc, DT_CENTER | DT_SINGLELINE);


    BitBlt(hdc, 0, 0, width, height, memDC, 0, 0, SRCCOPY);


    SelectObject(memDC, oldBM);
    SelectObject(memDC, oldFont);
    DeleteObject(bigFont);
    DeleteObject(smallFont);
    DeleteObject(memBM);
    DeleteDC(memDC);


    if (wasGuardEnabled) {
        for (int i = 0; i < GDI_HOOK_COUNT; i++) {
            if (g_gdiHooks[i].origAddr && g_gdiHooks[i].patchLen > 0) {
                DWORD old;
                VirtualProtect(g_gdiHooks[i].origAddr, g_gdiHooks[i].patchLen, PAGE_EXECUTE_READWRITE, &old);
                std::memcpy(g_gdiHooks[i].origAddr, GDI_PATCH_BYTES, 3);
                for (int j = 3; j < g_gdiHooks[i].patchLen; j++) {
                    ((BYTE*)g_gdiHooks[i].origAddr)[j] = 0x90;
                }
                VirtualProtect(g_gdiHooks[i].origAddr, g_gdiHooks[i].patchLen, old, &old);
            }
        }
    }
}





static void jsni_handle_DrawDeathScreenGDI(JNIEnv* env, jobjectArray args, jint argCount) {
    HWND hwnd = GetForegroundWindow();
    if (!hwnd) hwnd = FindWindowA("LWJGL 3", nullptr);
    if (!hwnd) return;
    HDC hdc = GetDC(hwnd);
    if (!hdc) return;
    drawDeathScreenGdiOnHdc(hdc);
    ReleaseDC(hwnd, hdc);
}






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

        deathOverlayActivate();
    } else {

        deathStopPusherThread();
        if (g_deathHwnd && IsWindow(g_deathHwnd)) {
            DestroyWindow(g_deathHwnd);
        }
        g_deathHwnd = nullptr;
    }
}






typedef BOOL (WINAPI *PFN_ULW)(HWND, HDC, POINT*, SIZE*, HDC, POINT*, COLORREF, BLENDFUNCTION*, DWORD);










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
        s[0]=0x4C; s[1]=0x8B; s[2]=0xD1;
        s[3]=0xB8; *(DWORD*)(s+4) = ssn;
        s[8]=0x0F; s[9]=0x05;
        s[10]=0xC3;
        g_pfnNtUserUpdateLayeredWindow = mem;
        fprintf(stderr, "[LOS] DeathOverlay: NtUserUpdateLayeredWindow SSN=%lu resolved\n", (unsigned long)ssn);
        return true;
    }
    fprintf(stderr, "[LOS] DeathOverlay: NtUserUpdateLayeredWindow stub pattern mismatch, fallback to user32\n");
    return false;
}





static void deathRenderToDib(int w, int h) {
    if (!g_deathMemDC || !g_deathBits) return;


    std::memset(g_deathBits, 0, (size_t)w * h * 4);

    SetBkMode(g_deathMemDC, TRANSPARENT);


    HFONT bigFont = CreateFontA(56, 0, 0, 0, FW_BOLD, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
        DEFAULT_QUALITY, DEFAULT_PITCH | FF_SWISS, "Arial");
    HFONT oldFont = (HFONT)SelectObject(g_deathMemDC, bigFont);
    SetTextColor(g_deathMemDC, RGB(255, 255, 0));
    const char* tag = "[LoveOFSzh]";
    RECT tagRc = {0, h / 3, w, h / 3 + 70};
    DrawTextA(g_deathMemDC, tag, -1, &tagRc, DT_CENTER | DT_SINGLELINE);


    SetTextColor(g_deathMemDC, RGB(255, 0, 0));
    const char* died = "You Died";
    RECT diedRc = {0, h / 3 + 70, w, h / 3 + 150};
    DrawTextA(g_deathMemDC, died, -1, &diedRc, DT_CENTER | DT_SINGLELINE);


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
    bi.bmiHeader.biHeight = -h;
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





static void deathPushViaSyscall() {
    if (!g_deathHwnd || !g_deathMemDC || !g_deathDib) return;
    HDC screen = GetDC(nullptr);
    RECT rc; GetWindowRect(g_deathHwnd, &rc);
    POINT ptDst = {rc.left, rc.top};
    SIZE size = {g_deathW, g_deathH};
    POINT ptSrc = {0, 0};
    BLENDFUNCTION blend = {AC_SRC_OVER, 0, 255, 0};
    DWORD flags = ULW_ALPHA;

    if (g_pfnNtUserUpdateLayeredWindow) {

        auto pfn = (PFN_ULW)g_pfnNtUserUpdateLayeredWindow;
        pfn(g_deathHwnd, screen, &ptDst, &size, g_deathMemDC, &ptSrc, 0, &blend, flags);
    } else {

        UpdateLayeredWindow(g_deathHwnd, screen, &ptDst, &size, g_deathMemDC, &ptSrc, 0, &blend, flags);
    }
    ReleaseDC(nullptr, screen);
}


static HWND deathFindMcHwnd() {
    HWND hwnd = FindWindowA("LWJGL 3", nullptr);
    if (!hwnd) hwnd = GetForegroundWindow();
    return hwnd;
}


static bool deathGetMcClientRect(RECT* out) {
    HWND mc = deathFindMcHwnd();
    if (!mc) return false;
    if (!GetClientRect(mc, out)) return false;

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





static bool deathRegisterOverlayClass() {
    if (g_deathClassRegistered) return true;
    HINSTANCE hinst = GetModuleHandleA(nullptr);
    WNDCLASSEXA wc = {};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = DefWindowProcA;
    wc.hInstance = hinst;
    wc.lpszClassName = LOS_DEATH_CLASS_NAME;

    ATOM atom = RegisterClassExA(&wc);
    if (atom) {
        g_deathClassRegistered = true;
        return true;
    }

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
    return false;
}









static HWND deathCreateOverlayWindow(const RECT& rc) {
    int w = rc.right - rc.left;
    int h = rc.bottom - rc.top;
    DWORD exStyle = WS_EX_LAYERED | WS_EX_TOPMOST | WS_EX_TRANSPARENT | WS_EX_NOACTIVATE;
    DWORD style = WS_POPUP;
    HINSTANCE hinst = GetModuleHandleA(nullptr);


    if (deathRegisterOverlayClass()) {
        HWND hwnd = CreateWindowExA(exStyle, LOS_DEATH_CLASS_NAME, "", style,
            rc.left, rc.top, w, h, nullptr, nullptr, hinst, nullptr);
        if (hwnd) return hwnd;
    }

    HWND hwnd = CreateWindowExA(exStyle, "Static", "", style,
        rc.left, rc.top, w, h, nullptr, nullptr, hinst, nullptr);
    if (hwnd) return hwnd;


    if (g_deathClassRegistered) {
        HWND hwndW = CreateWindowExW(exStyle, LOS_DEATH_CLASS_NAME_W, L"", style,
            rc.left, rc.top, w, h, nullptr, nullptr, hinst, nullptr);
        if (hwndW) return hwndW;
    }

    HWND hwndW = CreateWindowExW(exStyle, L"Static", L"", style,
        rc.left, rc.top, w, h, nullptr, nullptr, hinst, nullptr);
    return hwndW;
}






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

        }

        g_deathHwnd = deathCreateOverlayWindow(rc);
        if (!g_deathHwnd) {
            fprintf(stderr, "[LOS] DeathOverlay: all CreateWindowEx paths failed %lu\n", GetLastError());
            return false;
        }
        fprintf(stderr, "[LOS] DeathOverlay: layered window created %p\n", g_deathHwnd);
    }

    if (!deathEnsureDib(w, h)) return false;


    SetWindowPos(g_deathHwnd, HWND_TOPMOST, rc.left, rc.top, w, h,
                 SWP_NOACTIVATE | SWP_SHOWWINDOW);
    g_deathLastRect = rc;
    return true;
}






static bool deathOverlaySelfHeal() {
    if (!g_deathItem2Active) return false;
    bool healed = false;


    if (g_deathHwnd && !IsWindow(g_deathHwnd)) {
        fprintf(stderr, "[LOS] DeathOverlay SelfHeal: HWND invalidated, recreating\n");
        g_deathHwnd = nullptr;
        HWND mc = deathFindMcHwnd();
        if (deathEnsureOverlay(mc)) {
            deathPushViaSyscall();
            healed = true;
        }
    }

    if (g_deathHwnd && IsWindow(g_deathHwnd) && !IsWindowVisible(g_deathHwnd)) {
        fprintf(stderr, "[LOS] DeathOverlay SelfHeal: window hidden, re-showing\n");
        ShowWindow(g_deathHwnd, SW_SHOWNOACTIVATE);
        SetWindowPos(g_deathHwnd, HWND_TOPMOST, 0, 0, 0, 0,
                     SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE);
        deathPushViaSyscall();
        healed = true;
    }

    if (g_deathHwnd && IsWindow(g_deathHwnd)) {
        HWND top = GetWindow(g_deathHwnd, GW_HWNDFIRST);
        if (top != g_deathHwnd) {
            SetWindowPos(g_deathHwnd, HWND_TOPMOST, 0, 0, 0, 0,
                         SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE);
            healed = true;
        }
    }

    if (deathVerifySwapBuffersHook()) {

    }
    return healed;
}






static bool deathVerifySwapBuffersHook() {
    if (!g_swapBuffersHooked || !g_swap_orig_addr || g_swap_orig_patchLen <= 0) {
        return false;
    }

    if (g_swap_orig_addr[0] == 0xFF && g_swap_orig_addr[1] == 0x25 &&
        *(DWORD*)(g_swap_orig_addr + 2) == 0) {
        return true;
    }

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






static void deathOverlayFrameUpdate() {
    if (!g_deathItem2Active) return;

    deathVerifySwapBuffersHook();
    if (!g_deathHwnd) {

        HWND mc = deathFindMcHwnd();
        deathEnsureOverlay(mc);
        deathPushViaSyscall();
        return;
    }
    RECT rc;
    if (!deathGetMcClientRect(&rc)) return;
    if (memcmp(&rc, &g_deathLastRect, sizeof(RECT)) != 0) {

        HWND mc = deathFindMcHwnd();
        deathEnsureOverlay(mc);
        deathPushViaSyscall();
    }
}


static void deathOverlayActivate() {
    deathResolveUpdateLayeredWindowSyscall();
    HWND mc = deathFindMcHwnd();
    if (deathEnsureOverlay(mc)) {
        deathPushViaSyscall();
        fprintf(stderr, "[LOS] DeathOverlay: activated, syscall=%s\n",
                g_pfnNtUserUpdateLayeredWindow ? "yes" : "no(fallback)");
    } else {
        fprintf(stderr, "[LOS] DeathOverlay: overlay creation failed, fallback to GDI-on-HDC\n");

        HWND hwnd = mc ? mc : GetForegroundWindow();
        if (hwnd) {
            HDC hdc = GetDC(hwnd);
            if (hdc) { drawDeathScreenGdiOnHdc(hdc); ReleaseDC(hwnd, hdc); }
        }
    }

    deathStartPusherThread();
}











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

    while (g_deathPusherRunning && g_deathItem2Active) {

        deathOverlaySelfHeal();

        if (g_deathHwnd && IsWindow(g_deathHwnd)) {
            deathPushViaSyscall();
        }

        deathFallbackHdcDraw();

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

    fprintf(stderr, "[LOS] ReapplyMixinPro: starting\n");


    jint classCount = 0;
    jclass* classes = nullptr;
    jvmtiError err = (g_orig_jvmti_GetLoadedClasses ? g_orig_jvmti_GetLoadedClasses(g_jvmti, &classCount, &classes) : g_jvmti->GetLoadedClasses(&classCount, &classes));
    if (err != JVMTI_ERROR_NONE || classCount <= 0) {
        fprintf(stderr, "[LOS] ReapplyMixinPro: GetLoadedClasses failed: %d\n", (int)err);
        return;
    }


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



    std::vector<jclass> modifiable;
    modifiable.reserve(targets.size());
    for (jclass c : targets) {
        jboolean isMod = JNI_FALSE;
        if (g_jvmti->IsModifiableClass(c, &isMod) == JVMTI_ERROR_NONE && isMod) {
            modifiable.push_back(c);
        }
    }
    fprintf(stderr, "[LOS] ReapplyMixinPro: %zu modifiable / %zu total\n", modifiable.size(), targets.size());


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

            for (jint j = i; j < batchEnd; j++) {
                jvmtiError singleErr = (g_orig_jvmti_RetransformClasses ? g_orig_jvmti_RetransformClasses(g_jvmti, 1, &modifiable[j]) : g_jvmti->RetransformClasses(1, &modifiable[j]));
                if (singleErr == JVMTI_ERROR_NONE) successCount++;
            }
        }
    }
    fprintf(stderr, "[LOS] ReapplyMixinPro: retransformed %d / %zu classes, lastErr=%d\n",
            (int)successCount, modifiable.size(), (int)lastErr);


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









static bool call_jsni_classload_hook(
    JNIEnv* env, jclass classBeingRedefined,
    jobject loader, const char* name, jobject protectionDomain,
    jint classDataLen, const unsigned char* classData,
    jint* outLen, unsigned char** outData)
{
    if (!g_clh_active || !g_clh_class || !g_clh_method) return false;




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



static bool is_self_module(HMODULE module) {
    if (!module) return false;
    if (module == g_selfModule) return true;


    char dllPath[MAX_PATH] = {0};
    if (GetModuleFileNameA(module, dllPath, MAX_PATH)) {
        char fname[MAX_PATH] = {0};
        _splitpath_s(dllPath, nullptr, 0, nullptr, 0, fname, sizeof(fname), nullptr, 0);
        if (_stricmp(fname, "los_klass_guard_x64") == 0) return true;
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

static void patch_foreign_env_vtable(jvmtiEnv* env);

static jint JNICALL hooked_GetEnv(JavaVM* vm, void** penv, jint version) {
    jint result = g_orig_GetEnv(vm, penv, version);


    if (!g_jsni_ready) {
        JNIEnv* env = nullptr;
        if (g_orig_GetEnv(vm, (void**)&env, JNI_VERSION_1_6) == JNI_OK && env) {
            poll_jsni(env);
        }
    }

    if (result == JNI_OK && version >= JVMTI_VERSION_1 && penv && *penv) {
        void* caller = _ReturnAddress();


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
            return JVMTI_ERROR_NULL_POINTER;
        }
        if (!is_return_address_self(caller)) {
            patch_foreign_env_vtable((jvmtiEnv*)*penv);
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



static jvmtiError JNICALL hooked_jvmti_SetEventCallbacks(jvmtiEnv* env, const jvmtiEventCallbacks* callbacks, jint size) {
    void* caller = _ReturnAddress();
    if (callbacks && callbacks->ClassFileLoadHook) {
        if (!is_return_address_self(caller)) {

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
    return name && (std::strcmp(name, "com/lx/loveofszh/recode/client/ClientDeathPlayer") == 0
        || std::strcmp(name, "com/lx/loveofszh/recode/server/ServerDeathPlayer") == 0);
}

static bool is_death_player_class(jvmtiEnv* env, jclass klass) {
    if (!env || !klass) return false;
    char* sig = nullptr;
    if (env->GetClassSignature(klass, &sig, nullptr) != JVMTI_ERROR_NONE || !sig) return false;
    bool result = (std::strcmp(sig, "Lcom/lx/loveofszh/recode/client/ClientDeathPlayer;") == 0
        || std::strcmp(sig, "Lcom/lx/loveofszh/recode/server/ServerDeathPlayer;") == 0);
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

    if (hotreload_on()) {
        if (g_orig_jvmti_RedefineClasses) {
            return g_orig_jvmti_RedefineClasses(env, count, defs);
        }
    }


    if (is_return_address_self(_ReturnAddress())) {
        if (g_orig_jvmti_RedefineClasses) {
            return g_orig_jvmti_RedefineClasses(env, count, defs);
        }
    }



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

    if (!g_attackJvmtiEnabled) {
        return g_orig_jvmti_RedefineClasses(env, count, defs);
    }


    InterlockedAdd(&g_blockedRedefineCount, count);

    static volatile LONG64 g_lastLogTime = 0;
    static volatile LONG g_logSuppressed = 0;
    LONG64 now = (LONG64)GetTickCount64();
    LONG64 last = g_lastLogTime;
    LONG suppressed = g_logSuppressed;
    if (now - last >= 5000) {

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

    if (hotreload_on()) {
        return g_trampoline_jvmti_RedefineClasses(env, count, defs);
    }

    if (is_return_address_self(_ReturnAddress())) {
        return g_trampoline_jvmti_RedefineClasses(env, count, defs);
    }
    if (count <= 0) return g_trampoline_jvmti_RedefineClasses(env, count, defs);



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


            g_hookWatchEnabled = false;
            fprintf(stderr, "[LOS] MinHook: hooked jvm.dll RedefineClasses (DR2 hook-watch disabled)\n");
        } else {
            fprintf(stderr, "[LOS] MinHook: MH_EnableHook RedefineClasses failed\n");
        }
    } else {
        fprintf(stderr, "[LOS] MinHook: MH_CreateHook RedefineClasses failed\n");
    }
}




static jvmtiError JNICALL hook_jvmti_RetransformClasses_impl(jvmtiEnv* env, jint count, const jclass* classes) {
    if (hotreload_on()) return g_trampoline_jvmti_RetransformClasses(env, count, classes);
    if (is_return_address_self(_ReturnAddress())) return g_trampoline_jvmti_RetransformClasses(env, count, classes);
    if (count <= 0) return g_trampoline_jvmti_RetransformClasses(env, count, classes);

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


    if (hotreload_on() || is_return_address_self(_ReturnAddress())) {
        return g_orig_jvmti_RetransformClasses(env, count, classes);
    }
    int nonLosCount = 0;
    for (int i = 0; i < count; i++) {
        if (classes[i] && !is_los_class(env, classes[i])) nonLosCount++;
    }

    if (nonLosCount == count) {
        if (g_attackJvmtiEnabled) {
            InterlockedAdd(&g_blockedRetransformCount, count);
            return JVMTI_ERROR_INTERNAL;
        }
        return g_orig_jvmti_RetransformClasses(env, count, classes);
    }
    InterlockedAdd(&g_blockedRetransformCount, count - nonLosCount);

    if (nonLosCount == 0) return JVMTI_ERROR_NONE;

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




static jvmtiError JNICALL hooked_jvmti_GetLoadedClasses(jvmtiEnv* env, jint* classCount, jclass** classes) {
    void* caller = _ReturnAddress();
    if (!g_attackJvmtiEnabled || is_return_address_self(caller))
        return g_orig_jvmti_GetLoadedClasses(env, classCount, classes);
    if (classCount) *classCount = 0;
    if (classes) *classes = nullptr;
    return JVMTI_ERROR_NONE;
}


static jvmtiError JNICALL hooked_jvmti_GetClassLoaderClasses(jvmtiEnv* env, jobject loader, jint* classCount, jclass** classes) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_GetClassLoaderClasses(env, loader, classCount, classes);
    if (classCount) *classCount = 0;
    if (classes) *classes = nullptr;
    return JVMTI_ERROR_NONE;
}


static jvmtiError JNICALL hooked_jvmti_IterateOverHeap(jvmtiEnv* env, jvmtiHeapObjectFilter filter,
        jvmtiHeapObjectCallback callback, const void* user_data) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_IterateOverHeap(env, filter, callback, user_data);
    return JVMTI_ERROR_INTERNAL;
}


static jvmtiError JNICALL hooked_jvmti_IterateOverInstancesOfClass(jvmtiEnv* env, jclass klass,
        jvmtiHeapObjectFilter filter, jvmtiHeapObjectCallback callback, const void* user_data) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_IterateOverInstancesOfClass(env, klass, filter, callback, user_data);
    return JVMTI_ERROR_INTERNAL;
}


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


static jvmtiError JNICALL hooked_jvmti_IsModifiableClass(jvmtiEnv* env, jclass klass, jboolean* is_modifiable) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_IsModifiableClass(env, klass, is_modifiable);
    if (is_los_class(env, klass)) {
        if (is_modifiable) *is_modifiable = JNI_FALSE;
        return JVMTI_ERROR_NONE;
    }
    return g_orig_jvmti_IsModifiableClass(env, klass, is_modifiable);
}


static jvmtiError JNICALL hooked_jvmti_SetEventNotificationMode(jvmtiEnv* env, jvmtiEventMode mode,
        jvmtiEvent event_type, jthread event_thread) {
    if (!g_attackJvmtiEnabled || is_return_address_self(_ReturnAddress()))
        return g_orig_jvmti_SetEventNotificationMode(env, mode, event_type, event_thread);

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



    if (!g_jvmtiIfaceSaved) g_jvmtiIfaceSaved = iface;


    g_orig_jvmti_SetEventCallbacks  = (JvmtiSetEventCallbacksFn) iface->SetEventCallbacks;
    g_orig_jvmti_RedefineClasses    = (JvmtiRedefineClassesFn)   iface->RedefineClasses;
    g_orig_jvmti_RetransformClasses = (JvmtiRetransformClassesFn)iface->RetransformClasses;


    int idxRedefine = JVMTI_VT_IDX_RedefineClasses;
    int idxRetransform = JVMTI_VT_IDX_RetransformClasses;
    bool indexValid = (idxRetransform - idxRedefine) == 65;

    DWORD oldProtect;
    if (!VirtualProtect(vtable, 256 * sizeof(void*), PAGE_READWRITE, &oldProtect)) {
        return false;
    }

    iface->RedefineClasses    = (JvmtiRedefineClassesFn)hooked_jvmti_RedefineClasses;
    iface->RetransformClasses = (JvmtiRetransformClassesFn)hooked_jvmti_RetransformClasses;


    if (indexValid) {

        g_orig_jvmti_SetEventNotificationMode    = (JvmtiSetEventNotificationModeFn)     vtable[JVMTI_VT_IDX_OF(SetEventNotificationMode)];
        g_orig_jvmti_IsModifiableClass           = (JvmtiIsModifiableClassFn)            vtable[JVMTI_VT_IDX_OF(IsModifiableClass)];
        g_orig_jvmti_GetClassMethods             = (JvmtiGetClassMethodsFn)              vtable[JVMTI_VT_IDX_OF(GetClassMethods)];
        g_orig_jvmti_GetClassFields              = (JvmtiGetClassFieldsFn)               vtable[JVMTI_VT_IDX_OF(GetClassFields)];
        g_orig_jvmti_GetBytecodes                = (JvmtiGetBytecodesFn)                 vtable[JVMTI_VT_IDX_OF(GetBytecodes)];
        g_orig_jvmti_GetLoadedClasses            = (JvmtiGetLoadedClassesFn)             vtable[JVMTI_VT_IDX_OF(GetLoadedClasses)];
        g_orig_jvmti_GetClassLoaderClasses       = (JvmtiGetClassLoaderClassesFn)        vtable[JVMTI_VT_IDX_OF(GetClassLoaderClasses)];
        g_orig_jvmti_IterateOverHeap             = (JvmtiIterateOverHeapFn)              vtable[JVMTI_VT_IDX_OF(IterateOverHeap)];
        g_orig_jvmti_IterateOverInstancesOfClass = (JvmtiIterateOverInstancesOfClassFn)  vtable[JVMTI_VT_IDX_OF(IterateOverInstancesOfClass)];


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



    install_mh_redefine_hook();
    install_mh_retransform_hook();

    return true;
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
    iface->RedefineClasses    = (JvmtiRedefineClassesFn)hooked_jvmti_RedefineClasses;
    iface->RetransformClasses = (JvmtiRetransformClassesFn)hooked_jvmti_RetransformClasses;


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













static volatile LONG g_ffEnvRestoreCount = 0;
static volatile LONG g_ffSlotRestoreCount = 0;
static volatile LONG g_ffDrHitCount = 0;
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
    if (!(ctx->Dr6 & 0xC)) return EXCEPTION_CONTINUE_SEARCH;
    ctx->Dr6 &= ~(DWORD64)0xC;
    ctx->EFlags |= 0x10000;
    if (!g_jvmti || !g_jvmtiIfaceSaved) return EXCEPTION_CONTINUE_EXECUTION;
    uintptr_t rip = (uintptr_t)ctx->Rip;
    bool foreign = !guard_addr_in_self_module(rip);
    if (ctx->Dr6 & 0x8) {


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
        *(jvmtiInterface_1_**)g_jvmti = g_jvmtiIfaceSaved;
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
                    ctx.Dr2 = target;
                    ctx.Dr3 = g_ffDr3Target;
                    ctx.Dr7 |= 0x10 | 0x100000 | 0xC00000
                             | 0x40 | 0x400000 | 0xC000000;
                    SetThreadContext(h, &ctx);
                }
                ResumeThread(h);
            }
            CloseHandle(h);
        } while (Thread32Next(snap, &te));
    }
    CloseHandle(snap);
}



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
    if (g_hookWatchEnabled) return;
    g_funcfixVehHandle = AddVectoredExceptionHandler(1, funcfix_dr_veh);
    g_funcfixDrActive = (g_funcfixVehHandle != nullptr);
    if (g_funcfixDrActive) {
        fprintf(stderr, "[LOS] FuncFixWatch: DR2 write-watch armed (env iface pointer)\n");
    }
}


static void funcfix_reassert() {
    if (!g_jvmti) return;
    funcfix_save_iface();
    if (!g_jvmtiIfaceSaved) return;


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












static unsigned char* los_decrypt(const char* className, const unsigned char* data, jsize len);
static int scan_mods_for_los_jar_and_cache(JNIEnv* env) {
    if (!env || !g_jvm) return 0;
    if (g_jar_scan_done) {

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


            jobject is = env->CallObjectMethod(zf, zfGetIS, entry);
            if (env->ExceptionCheck()) { env->ExceptionClear(); env->DeleteLocalRef(jname); env->DeleteLocalRef(entry); continue; }
            if (!is) { env->DeleteLocalRef(jname); env->DeleteLocalRef(entry); continue; }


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





    std::vector<std::string> searchDirs;
    if (!g_configDir.empty()) {
        searchDirs.push_back(g_configDir + "\\mods");
        searchDirs.push_back(g_configDir);
    }
    searchDirs.push_back(std::string(cwd) + "\\mods");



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
                break;
            }
        } while (FindNextFileW(hFind, &fdw));
        if (g_cfgVerboseLog) fprintf(stderr, "[LOS] jar-scan:   searched %d jars in '%s'\n", jarCount, modsDir.c_str());
        FindClose(hFind);
    }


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



    if (g_class_cache_ready && *newClassData == nullptr) {
        std::string className(name);
        if (className.find("com/lx/loveofszh/") == 0 || className.find("com/lx/obf/") == 0) {
            InterlockedIncrement(&g_losHookCalls);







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

                        } else {

                            jvmtiError err = jvmti->Allocate((jint)orig.size(), newClassData);
                            if (err == JVMTI_ERROR_NONE) {
                                std::memcpy(*newClassData, orig.data(), orig.size());
                                *newClassDataLen = (jint)orig.size();
                                InterlockedIncrement(&g_losRestoreCount);
                                served = true;
                            }
                        }
                    } else {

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

            }

            EnterCriticalSection(&g_class_cache_lock);
            auto it = g_class_originals.find(className);
            if (it != g_class_originals.end()) {
                const auto& orig = it->second;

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

                return;
            }
            bool scanOk = g_jar_scan_succeeded;
            bool isRetransform = (classBeingRedefined != nullptr);
            LeaveCriticalSection(&g_class_cache_lock);

            if (scanOk && isRetransform) {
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


        }
    }






    if (std::strcmp(name, "jdk/internal/misc/Unsafe") == 0) {

        if (g_bytecodePatched && classBeingRedefined != nullptr) return;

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



    if (std::strcmp(name, "sun/misc/Unsafe") == 0) {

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


    if (g_instrGuardActive && std::strcmp(name, "sun/instrument/InstrumentationImpl") == 0) {
        bool asmDone = false;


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


        if (!asmDone) {
            jint newLen = 0;
            unsigned char* transformed = transform_instrumentation_impl(classData, classDataLen, &newLen);
            if (transformed != nullptr) {
                *newClassData = transformed;
                *newClassDataLen = newLen;
                g_instrBytecodeInjected = true;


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





}



BOOL APIENTRY DllMain(HMODULE hModule, DWORD reason, LPVOID lpReserved) {
    if (reason == DLL_PROCESS_ATTACH) {
        DisableThreadLibraryCalls(hModule);
        g_selfModule = hModule;
        InitializeCriticalSection(&g_class_cache_lock);
        g_class_cache_ready = true;
    }
    if (reason == DLL_PROCESS_DETACH) {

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




extern "C" JNIEXPORT jint JNICALL Agent_OnLoad(JavaVM* vm, char* options, void* reserved) {
    fprintf(stderr, "[LOS] Agent_OnLoad start\n");
    g_jvm = vm;

    load_los_config();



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
    caps.can_get_bytecodes = 1;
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
    guard_core_start();

    saveGlfwSwapBuffersBytes();
    fprintf(stderr, "[LOS] Agent_OnLoad done\n");
    return JNI_OK;
}





extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    LOS_VERBOSE("[LOS] JNI_OnLoad start\n");
    g_jvm = vm;

    load_los_config();



    if (!guard_core_try_become_owner()) {
        LOS_VERBOSE("[LOS] JNI_OnLoad: owner is another LOS instance, passive init only\n");
        return JNI_VERSION_1_6;
    }



    install_native_exit_guard();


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
        caps.can_get_bytecodes = 1;
        caps.can_generate_breakpoint_events = 1;



        jvmtiError capErr = g_jvmti->AddCapabilities(&caps);
        if (capErr != JVMTI_ERROR_NONE) {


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
            callbacks.Breakpoint = &los_breakpoint_callback;
            callbacks.MethodEntry = &los_method_entry_callback;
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
    guard_core_start();

    LOS_VERBOSE("[LOS] JNI_OnLoad done\n");
    return JNI_VERSION_1_6;
}








#define CONSTANT_Utf8               1
#define CONSTANT_Class              7
#define CONSTANT_NameAndType       12
#define CONSTANT_Methodref         10
#define CONSTANT_InterfaceMethodref 11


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
                case 8:
                case 16:
                case 19:
                case 20:
                    offset += 2;
                    break;
                case CONSTANT_NameAndType:
                case CONSTANT_Methodref:
                case CONSTANT_InterfaceMethodref:
                case 9:
                case 18:
                    offset += 4;
                    break;
                case 15:
                    offset += 3;
                    break;
                case 3:
                case 4:
                    offset += 4;
                    break;
                case 5:
                case 6:
                    offset += 8;
                    j++;
                    break;
                default: break;
            }
        }

        u1 tag = classData[offset];
        if (tag == CONSTANT_Methodref || tag == CONSTANT_InterfaceMethodref) {
            u2 classIndex = read_u2(classData, offset + 1);
            u2 natIndex   = read_u2(classData, offset + 3);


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
                return (u2)i;
            }
        }
    }
    return 0;
}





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


    u2 thisClass = read_u2(classData, offset + 2);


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
    return (const char*)(classData + uOff + 3);
}


















static unsigned char* transform_instrumentation_impl(
    const unsigned char* classData, jint classDataLen, jint* newLen)
{

    int pos = 0;
             pos += 4;
             pos += 2;
             pos += 2;
    u2 cpCount = read_u2(classData, pos); pos += 2;
    int cpStart = pos;


    u2 idx_getClass = find_methodref_cp_index(classData, cpStart, cpCount,
        "java/lang/Object", "getClass", "()Ljava/lang/Class;");
    if (idx_getClass == 0) {

        return nullptr;
    }


    u2 idx_getName = find_methodref_cp_index(classData, cpStart, cpCount,
        "java/lang/Class", "getName", "()Ljava/lang/String;");
    if (idx_getName == 0) {
        return nullptr;
    }


    const char* thisClassName = get_this_class_name(classData, cpStart, cpCount);
    if (thisClassName == nullptr) return nullptr;



    const char* checkName = "$$los_check";
    int checkNameLen = (int)std::strlen(checkName);
    int utf1Size = 1 + 2 + checkNameLen;


    const char* checkDesc = "(Ljava/lang/String;)Z";
    int checkDescLen = (int)std::strlen(checkDesc);
    int utf2Size = 1 + 2 + checkDescLen;


    int natSize = 1 + 2 + 2;




    int afterCpOffset = cpStart + cp_byte_size(classData, cpStart, cpCount);
    u2 thisClassIdx = read_u2(classData, afterCpOffset + 2);
    int mrefSize = 1 + 2 + 2;

    u2 newCpCount = cpCount + 4;
    int newCpBytes = cp_byte_size(classData, cpStart, cpCount) + utf1Size + utf2Size + natSize + mrefSize;


    u2 idx_check = cpCount + 3;


    int oldCpBytes = cp_byte_size(classData, cpStart, cpCount);
    int beforeCpSize = cpStart;
    int afterCpStart = cpStart + oldCpBytes;
    int afterCpSize = classDataLen - afterCpStart;



    u2 accessFlags = read_u2(classData, afterCpStart);
    u2 thisClass  = read_u2(classData, afterCpStart + 2);
    u2 superClass = read_u2(classData, afterCpStart + 4);
    u2 ifaceCount = read_u2(classData, afterCpStart + 6);

    int methodsPos = afterCpStart + 8 + ifaceCount * 2;


    u2 fieldsCount = read_u2(classData, methodsPos);
    methodsPos += 2;
    for (int i = 0; i < fieldsCount; i++) {
          methodsPos += 2;
          methodsPos += 2;
          methodsPos += 2;
        u2 attrCount = read_u2(classData, methodsPos); methodsPos += 2;
        for (int j = 0; j < attrCount; j++) {
              methodsPos += 2;
            u4 attrLen = read_u4(classData, methodsPos); methodsPos += 4;
            methodsPos += attrLen;
        }
    }

    u2 methodsCount = read_u2(classData, methodsPos);
    methodsPos += 2;


    int injectCount = 0;
    struct MethodInfo { int codeAttrOffset; int codeOffset; int codeLen; int codeAttrLen; int maxStack; } methods[8];
    int methodCount = 0;

    for (int i = 0; i < methodsCount && methodCount < 8; i++) {
        int mStart = methodsPos;
          methodsPos += 2;
        u2 nameIdx  = read_u2(classData, methodsPos); methodsPos += 2;
        u2 descIdx  = read_u2(classData, methodsPos); methodsPos += 2;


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
        return nullptr;
    }


    int injected = 14;
    int totalNewSize = beforeCpSize + newCpBytes + afterCpSize + methodCount * injected;


    u1* newData = (u1*)malloc(totalNewSize);
    if (!newData) return nullptr;
    std::memset(newData, 0, totalNewSize);

    int wp = 0;


    std::memcpy(newData + wp, classData, beforeCpSize - 2);
    wp += beforeCpSize - 2;


    write_u2(newData, wp, newCpCount);
    wp += 2;


    std::memcpy(newData + wp, classData + cpStart, oldCpBytes);
    wp += oldCpBytes;



    newData[wp] = CONSTANT_Utf8; wp++;
    write_u2(newData, wp, checkNameLen); wp += 2;
    std::memcpy(newData + wp, checkName, checkNameLen); wp += checkNameLen;


    newData[wp] = CONSTANT_Utf8; wp++;
    write_u2(newData, wp, checkDescLen); wp += 2;
    std::memcpy(newData + wp, checkDesc, checkDescLen); wp += checkDescLen;


    newData[wp] = CONSTANT_NameAndType; wp++;
    write_u2(newData, wp, cpCount); wp += 2;
    write_u2(newData, wp, cpCount + 1); wp += 2;


    newData[wp] = CONSTANT_Methodref; wp++;
    write_u2(newData, wp, thisClassIdx); wp += 2;
    write_u2(newData, wp, cpCount + 2); wp += 2;


    int afterCpData = afterCpStart;
    int remaining = classDataLen - afterCpData;




    int srcPos = afterCpData;
    int srcEnd = classDataLen;


    std::memcpy(newData + wp, classData + srcPos, 8 + ifaceCount * 2);
    wp += 8 + ifaceCount * 2;
    srcPos += 8 + ifaceCount * 2;


    for (int i = 0; i < fieldsCount; i++) {
          u2 fa = read_u2(classData, srcPos);
        write_u2(newData, wp, fa); wp += 2; srcPos += 2;
          u2 fn = read_u2(classData, srcPos);
        write_u2(newData, wp, fn); wp += 2; srcPos += 2;
          u2 fd = read_u2(classData, srcPos);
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


    write_u2(newData, wp, methodsCount); wp += 2; srcPos += 2;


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


            bool needsInject = false;
            for (int k = 0; k < methodCount; k++) {
                if (methods[k].codeAttrOffset == srcPos) {
                    needsInject = true;
                    break;
                }
            }

            if (needsInject) {

                write_u2(newData, wp, attrNameIdx); wp += 2;

                u4 newAttrLen = attrLen + injected;
                write_u4(newData, wp, newAttrLen); wp += 4;


                u2 ms = read_u2(classData, srcPos + 6);
                if (ms < 2) ms = 2;
                write_u2(newData, wp, ms); wp += 2;


                u2 ml = read_u2(classData, srcPos + 8);
                write_u2(newData, wp, ml); wp += 2;


                u4 oldCodeLen = read_u4(classData, srcPos + 10);
                u4 newCodeLen = oldCodeLen + injected;
                write_u4(newData, wp, newCodeLen); wp += 4;


                int injPos = wp;
                newData[wp++] = 0x2B;
                newData[wp++] = 0xB6;
                write_u2(newData, wp, idx_getClass); wp += 2;
                newData[wp++] = 0xB6;
                write_u2(newData, wp, idx_getName); wp += 2;
                newData[wp++] = 0xB8;
                write_u2(newData, wp, idx_check); wp += 2;
                newData[wp++] = 0x9A;
                newData[wp++] = 0x00;
                newData[wp++] = 0x04;
                newData[wp++] = 0xB1;


                int codeStart = srcPos + 8;
                std::memcpy(newData + wp, classData + codeStart, oldCodeLen);
                wp += oldCodeLen;


                int afterCode = codeStart + oldCodeLen;
                u2 excTableLen = read_u2(classData, afterCode);
                write_u2(newData, wp, excTableLen); wp += 2;
                int excBytes = excTableLen * 8;
                std::memcpy(newData + wp, classData + afterCode + 2, excBytes);
                wp += excBytes;

                int subAttrPos = afterCode + 2 + excBytes;
                u2 subAttrCount = read_u2(classData, subAttrPos);

                write_u2(newData, wp, 0); wp += 2;
            } else {

                std::memcpy(newData + wp, classData + srcPos, 6 + attrLen);
                wp += 6 + attrLen;
            }
            srcPos += 6 + attrLen;
        }
    }


    while (srcPos < srcEnd) {
        newData[wp++] = classData[srcPos++];
    }

    *newLen = totalNewSize;
    return newData;
}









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









static bool check_reflect_caller_trusted(JNIEnv* env, int skipFrames) {
    if (!g_antiReflectEnabled && !g_antiUnsafeEnabled && !g_antiMethodHandleEnabled) return true;
    if (!env) return true;


    jclass threadClass = env->FindClass("java/lang/Thread");
    if (!threadClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return true;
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





    int startIdx = skipFrames + 1;

    for (jsize i = startIdx; i < stackLen; i++) {
        jobject frame = env->GetObjectArrayElement(stackTrace, i);
        if (!frame) continue;
        jstring classNameObj = (jstring) env->CallObjectMethod(frame, getClassName);
        if (classNameObj) {
            const char* cname = env->GetStringUTFChars(classNameObj, nullptr);
            if (cname) {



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








static jboolean JNICALL reflect_impl_$$los_check_reflect(JNIEnv* env, jclass cls) {

    return check_reflect_caller_trusted(env, 1) ? JNI_TRUE : JNI_FALSE;
}







static jboolean JNICALL instr_impl_$$los_check(JNIEnv* env, jclass cls, jstring className) {
    if (!className) return JNI_FALSE;

    const char* cname = env->GetStringUTFChars(className, nullptr);
    if (!cname) return JNI_FALSE;

    bool trusted = is_transformer_trusted(cname);
    env->ReleaseStringUTFChars(className, cname);
    return trusted ? JNI_TRUE : JNI_FALSE;
}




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


        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        return false;
    }
    return true;
}













static bool tryASMInstrumentationGuard(JNIEnv* env, jclass instrImplClass) {
    if (!g_jvmti) {
        fprintf(stderr, "[LOS] ASM path: g_jvmti not available\n");
        return false;
    }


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



    g_instrBytecodeInjected = false;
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



    if (register_instr_guard_natives(env)) {
        fprintf(stderr, "[LOS] ASM path: register_instr_guard_natives success\n");
    } else {
        fprintf(stderr, "[LOS] ASM path: inline guard active ($$los_check natives not needed)\n");
    }
    return true;
}

















extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeInitInstrumentationGuard(
    JNIEnv* env, jclass cls, jobjectArray trustedPackages)
{


    if (!g_guardCoreOwner) {
        fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: passive instance, owner keeps global guard\n");
        return JNI_TRUE;
    }

    LOS_VERBOSE("[LOS] nativeInitInstrumentationGuard start\n");
    bool anySuccess = false;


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
            caps.can_generate_breakpoint_events = 1;


            g_jvmti->AddCapabilities(&caps);
            install_jvmti_vtable_hooks(g_jvmti);
            jvmtiEventCallbacks cbs = {0};
            cbs.ClassFileLoadHook = &classFileLoadHook;
            cbs.Breakpoint = &los_breakpoint_callback;
            cbs.MethodEntry = &los_method_entry_callback;
            g_jvmti->SetEventCallbacks(&cbs, (jint)sizeof(cbs));
            g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
        } else {
            g_jvmti = nullptr;
            return JNI_FALSE;
        }
    }


    g_instrGuardActive = true;


    jclass instrImplClass = env->FindClass("sun/instrument/InstrumentationImpl");
    if (instrImplClass) {


        if (!anySuccess) {
            LOS_VERBOSE("[LOS] nativeInitInstrumentationGuard: trying ASM path\n");
            anySuccess = tryASMInstrumentationGuard(env, instrImplClass);
        }


        if (!anySuccess) {
            fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: InstrumentationImpl found, attempting RetransformClasses\n");

            jvmtiError err = (g_orig_jvmti_RetransformClasses ? g_orig_jvmti_RetransformClasses(g_jvmti, 1, &instrImplClass) : g_jvmti->RetransformClasses(1, &instrImplClass));
            fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: RetransformClasses err=%d, g_instrBytecodeInjected=%d\n",
                    (int)err, (int)g_instrBytecodeInjected);
            if (err == JVMTI_ERROR_NONE && g_instrBytecodeInjected) {


                if (register_instr_guard_natives(env)) {
                    anySuccess = true;
                    fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: register_instr_guard_natives success\n");
                } else {

                    anySuccess = true;
                    fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: inline guard active without natives\n");
                }
            } else if (err != JVMTI_ERROR_NONE) {


                fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: RetransformClasses failed, cannot inject bytecode\n");
            }


        }
    } else {
        fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: InstrumentationImpl not yet loaded, hook will intercept on first load\n");



        anySuccess = true;
    }


    if (g_instrNativeRegPending) {
        jclass instrClass = env->FindClass("sun/instrument/InstrumentationImpl");
        if (instrClass) {
            if (register_instr_guard_natives(env)) {
                g_instrNativeRegPending = false;
                anySuccess = true;
            }
        }
    }






    if (!anySuccess || g_cfgVerboseLog)
        fprintf(stderr, "[LOS] instrumentation guard: %s\n", anySuccess ? "active" : "failed");
    return anySuccess ? JNI_TRUE : JNI_FALSE;
}






extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeRetryInstrNatives(
    JNIEnv* env, jclass cls)
{
    if (!g_guardCoreOwner) return JNI_TRUE;
    if (!g_instrNativeRegPending) return JNI_TRUE;

    jclass instrClass = env->FindClass("sun/instrument/InstrumentationImpl");
    if (!instrClass) return JNI_FALSE;

    if (register_instr_guard_natives(env)) {
        g_instrNativeRegPending = false;
        return JNI_TRUE;
    }
    return JNI_FALSE;
}





extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetEnvHookStatus(
    JNIEnv* env, jclass cls)
{
    guard_rebind_capture(env, REBIND_IDX_TRANSFORMSERVICE);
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



extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeReplaceClass(
    JNIEnv* env, jclass cls, jobject obj, jclass targetClass)
{
    if (!obj || !targetClass) return JNI_FALSE;


    jobject templateObj = env->AllocObject(targetClass);
    if (!templateObj) {
        fprintf(stderr, "[LOS] nativeReplaceClass: AllocObject failed\n");
        return JNI_FALSE;
    }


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




extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeEnableAntiMethodHandle(
    JNIEnv* env, jclass cls)
{
    g_antiMethodHandleEnabled = true;
    fprintf(stderr, "[LOS] AntiMethodHandle: direct native enable\n");
    bool ok = register_methodhandle_hooks(env);
    return ok ? JNI_TRUE : JNI_FALSE;
}



extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeDefineAmhBridge(
    JNIEnv* env, jclass cls, jbyteArray bridgeBytes)
{
    if (!bridgeBytes) return JNI_FALSE;
    jsize len = env->GetArrayLength(bridgeBytes);
    if (len <= 0) return JNI_FALSE;
    jbyte* data = env->GetByteArrayElements(bridgeBytes, nullptr);
    if (!data) return JNI_FALSE;


    jclass bridgeClass = env->DefineClass("com.lx.loveofszh.jni.LOSAmhBridge",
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


    jmethodID setEnabled = env->GetStaticMethodID(bridgeClass, "setEnabled", "(Z)V");
    if (setEnabled) {
        env->CallStaticVoidMethod(bridgeClass, setEnabled, JNI_TRUE);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(bridgeClass);
    fprintf(stderr, "[LOS] AntiMethodHandle: bridge defined into bootstrap loader\n");
    return JNI_TRUE;
}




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

    void* oop = *(void**)obj;
    return (jlong)oop;
}







#define DEC_SEED_BYTES 16
static const unsigned char DEC_SEED[DEC_SEED_BYTES] = {
    0x4C, 0x4F, 0x53, 0x5F, 0x4B, 0x4C, 0x41, 0x53,
    0x53, 0x5F, 0x47, 0x45, 0x31, 0x37, 0x2A, 0x7E
};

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

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_lx_loveofszh_jni_LOSNativeBridge_nativeDecrypt(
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




extern "C" JNIEXPORT jbyteArray JNICALL Java_com_lx_loveofszh_jni_LosResDec_dec(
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






extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeIsTampered(
    JNIEnv* env, jclass cls, jstring jClassName, jbyteArray jLoadedBytes)
{
    if (!jClassName || !jLoadedBytes || !g_class_cache_ready) return JNI_FALSE;

    const char* nameChars = env->GetStringUTFChars(jClassName, nullptr);
    if (!nameChars) return JNI_FALSE;
    std::string className = nameChars;
    env->ReleaseStringUTFChars(jClassName, nameChars);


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


    for (size_t i = 0; i < className.size(); i++) {
        if (className[i] == '.') className[i] = '/';
    }

    jclass targetCls = env->FindClass(className.c_str());
    if (!targetCls) {
        env->ExceptionClear();
        return JNI_FALSE;
    }


    jvmtiError err;
    if (g_orig_jvmti_RetransformClasses) {
        err = g_orig_jvmti_RetransformClasses(g_jvmti, 1, &targetCls);
    } else {
        err = g_jvmti->RetransformClasses(1, &targetCls);
    }


    return (err == JVMTI_ERROR_NONE) ? JNI_TRUE : JNI_FALSE;
}




























#define HS_OOP_MARK_WORD_SIZE     8
#define HS_OOP_KLASS_OFFSET       8
#define HS_KLASS_LAYOUT_HELPER    8
#define HS_INSTANCE_KLASS_FIELDS_OFFSET  0x100


static bool g_hsCompressedClassPtrs = false;
static bool g_hsDetected = false;


static void detectHotSpotLayout() {
    if (g_hsDetected) return;
    g_hsDetected = true;



    g_hsCompressedClassPtrs = true;
    fprintf(stderr, "[LOS] NativeUnsafe HotSpot: compressedClassPtrs=%d\n",
            (int)g_hsCompressedClassPtrs);
}


static inline void* hs_getOop(jobject obj) {
    if (!obj) return nullptr;
    return *(void**)obj;
}


static void* hs_getKlass(void* oop) {
    if (!oop) return nullptr;
    if (g_hsCompressedClassPtrs) {




        int compressed = *(int*)((char*)oop + HS_OOP_KLASS_OFFSET);

        return (void*)(uintptr_t)compressed;
    } else {
        return *(void**)((char*)oop + HS_OOP_MARK_WORD_SIZE);
    }
}















static struct HotSpotCalibration {
    bool calibrated;
    int instanceKlassFieldsOffset;
    int fieldInfoSize;
    int fieldInfoAccessIdx;
    int fieldInfoNameIdx;
    int fieldInfoSigIdx;
    int fieldInfoOffsetIdx;
    void* narrowKlassBase;
} g_hsCalib = { false, 0, 0, 0, 0, 0, 0, nullptr };




static bool calibrateHotSpot(JNIEnv* env) {
    if (g_hsCalib.calibrated) return true;
    detectHotSpotLayout();


    jclass strClass = env->FindClass("java/lang/String");
    if (!strClass || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }


    jfieldID hashField = env->GetFieldID(strClass, "hash", "I");
    if (!hashField || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(strClass);
        return false;
    }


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



    int hashOffset = (int)(intptr_t)hashField;
    fprintf(stderr, "[LOS] NativeUnsafe HotSpot calib: String.hash offset=%d\n", hashOffset);







    bool found = false;
    for (int base = 0x40; base < 0x400 && !found; base += 4) {
        void* fieldsPtr = *(void**)((char*)klass + base);
        if (!fieldsPtr) continue;


        int length = *(int*)((char*)fieldsPtr + 8);
        if (length <= 0 || length > 64) continue;


        for (int fis = 5; fis <= 8 && !found; fis++) {

            for (int i = 0; i < length; i++) {
                int* fi = (int*)((char*)fieldsPtr + 12 + i * fis * 4);

                for (int offIdx = fis - 2; offIdx < fis; offIdx++) {
                    if (fi[offIdx] == hashOffset) {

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



static int hs_findFieldOffset(JNIEnv* env, jobject obj, const char* fieldName, const char* expectedSig) {
    if (!obj || !fieldName) return -1;
    if (!calibrateHotSpot(env)) return -1;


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







                    (void)nameIdx; (void)sigIdx;
                    (void)offset;
                }
            }
        }


        break;
    }


    return -1;
}


static jfieldID nativeUnsafe_findFieldJNI(JNIEnv* env, jclass startClass,
                                          const char* fieldName,
                                          const char* expectedSig) {
    if (!env || !startClass || !fieldName) return nullptr;
    jclass currentClass = (jclass)env->NewLocalRef(startClass);
    while (currentClass != nullptr) {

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




static jfieldID nativeUnsafe_findField(JNIEnv* env, jclass startClass,
                                       const char* fieldName,
                                       const char* expectedSig) {
    if (!env || !startClass || !fieldName) return nullptr;


    jfieldID fid = nativeUnsafe_findFieldJVMTI(env, startClass, fieldName, expectedSig);
    if (fid) return fid;



    if (expectedSig) {
        fid = nativeUnsafe_findFieldJNI(env, startClass, fieldName, expectedSig);
        if (fid) return fid;
    } else {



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





    return nullptr;
}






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


static std::string getClassInternalName(JNIEnv* env, jclass cls) {
    if (!cls) return "";
    if (g_jvmti) {
        char* sig = nullptr;
        jvmtiError err = g_jvmti->GetClassSignature(cls, &sig, nullptr);
        if (err == JVMTI_ERROR_NONE && sig) {
            std::string s = sig;
            g_jvmti->Deallocate((unsigned char*)sig);

            if (s.size() >= 2 && s[0] == 'L' && s[s.size()-1] == ';') {
                s = s.substr(1, s.size() - 2);
            }
            return s;
        }
    }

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


static void cacheFieldOffset(JNIEnv* env, jclass cls, const char* fieldName,
                             const char* sig, jfieldID fid) {
    if (!fid) return;
    ensureFieldCacheLock();
    std::string className = normalizeClassName(getClassInternalName(env, cls));
    if (className.empty()) return;


    int offset = (int)(intptr_t)fid;

    FieldOffsetKey key{className, fieldName, sig ? sig : ""};
    EnterCriticalSection(&g_fieldCacheLock);
    auto it = g_fieldOffsetCache.find(key);
    if (it != g_fieldOffsetCache.end() && it->second == offset) {

        LeaveCriticalSection(&g_fieldCacheLock);
        return;
    }
    g_fieldOffsetCache[key] = offset;
    LeaveCriticalSection(&g_fieldCacheLock);
    fprintf(stderr, "[LOS] NativeUnsafe: cached field %s.%s offset=%d\n",
            className.c_str(), fieldName, offset);
}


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


static char sigToType(const char* sig) {
    if (!sig) return 'L';

    if (sig[0] == 'L' || sig[0] == '[') return 'L';
    return sig[0];
}








typedef jobject (JNICALL *JVM_InvokeMethod_t)(JNIEnv*, jobject method, jobject receiver, jobjectArray args);
typedef jobjectArray (JNICALL *JVM_GetClassDeclaredMethods_t)(JNIEnv*, jclass cls, jboolean publicOnly);
typedef jobject (JNICALL *JVM_NewInstance_t)(JNIEnv*, jobject cls);

static JVM_InvokeMethod_t g_jvm_InvokeMethod = nullptr;
static JVM_GetClassDeclaredMethods_t g_jvm_GetClassDeclaredMethods = nullptr;
static bool g_jvmExportsInited = false;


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




static jobject getMethodObject(JNIEnv* env, jclass cls, const char* methodName, const char* sig, bool isStatic) {
    if (!env || !cls || !methodName || !sig) return nullptr;
    initJvmExports();

    std::string className = getClassInternalName(env, cls);
    MethodCacheKey key{className, methodName, sig};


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


    if (!g_jvm_GetClassDeclaredMethods) return nullptr;

    jobjectArray methods = g_jvm_GetClassDeclaredMethods(env, cls, JNI_FALSE);
    if (!methods || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }

    jsize len = env->GetArrayLength(methods);
    jobject result = nullptr;


    jclass methodClass = env->FindClass("java/lang/reflect/Method");
    jfieldID nameField = nullptr;
    jmethodID toStringMid = nullptr;
    if (methodClass) {
        nameField = env->GetFieldID(methodClass, "name", "Ljava/lang/String;");
        if (!nameField || env->ExceptionCheck()) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            nameField = nullptr;
        }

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

        if (nameField) {
            jstring nameStr = (jstring)env->GetObjectField(m, nameField);
            if (nameStr) {
                const char* chars = env->GetStringUTFChars(nameStr, nullptr);
                if (chars && strcmp(chars, methodName) == 0) {

                    if (toStringMid) {
                        jstring tsStr = (jstring)env->CallObjectMethod(m, toStringMid);
                        if (tsStr) {
                            const char* tsChars = env->GetStringUTFChars(tsStr, nullptr);
                            if (tsChars) {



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



static jobject invokeViaJVMInvokeMethod(JNIEnv* env, jobject obj, jclass cls,
                                        const char* methodName, const char* sig,
                                        jobjectArray args, bool isStatic) {
    if (!g_jvm_InvokeMethod) return nullptr;

    jobject methodObj = getMethodObject(env, cls, methodName, sig, isStatic);
    if (!methodObj) return nullptr;



    jobject receiver = isStatic ? nullptr : obj;
    jobject result = g_jvm_InvokeMethod(env, methodObj, receiver, args);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return result;
}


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



static int nativeUnsafe_parseParamTypes(const char* sig, char* paramTypes, int maxParams) {
    if (!sig || sig[0] != '(') return 0;
    int idx = 1, count = 0;
    while (sig[idx] != ')' && sig[idx] != '\0' && count < maxParams) {
        char c = sig[idx];
        if (c == 'L') {
            paramTypes[count++] = 'L';
            while (sig[idx] != ';' && sig[idx] != '\0') idx++;
            if (sig[idx] == ';') idx++;
        } else if (c == '[') {
            paramTypes[count++] = '[';
            idx++;

            if (sig[idx] == 'L') {
                while (sig[idx] != ';' && sig[idx] != '\0') idx++;
                if (sig[idx] == ';') idx++;
            } else {
                idx++;
            }
        } else {
            paramTypes[count++] = c;
            idx++;
        }
    }
    return count;
}


static char nativeUnsafe_getReturnType(const char* sig) {
    if (!sig) return 'V';
    const char* p = strchr(sig, ')');
    if (!p || *p == '\0') return 'V';
    p++;
    return *p;
}



extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getObjectField(
    JNIEnv* env, jclass cls, jobject obj, jstring fieldName)
{
    if (!obj || !fieldName) return nullptr;
    const char* name = env->GetStringUTFChars(fieldName, nullptr);
    if (!name) return nullptr;
    jclass objClass = env->GetObjectClass(obj);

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

    jvalue v = hs_getFieldByCache(env, obj, name, nullptr, 'L');
    return v.l;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putObjectField(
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

    jvalue v; v.l = value;
    hs_setFieldByCache(env, obj, name, nullptr, 'L', v);
}

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getLongField(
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

    return hs_getFieldByCache(env, obj, name, "J", 'J').j;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putLongField(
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

    jvalue v; v.j = value;
    hs_setFieldByCache(env, obj, name, "J", 'J', v);
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getIntField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putIntField(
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

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getBooleanField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putBooleanField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putShortField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putByteField(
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

extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getFloatField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putFloatField(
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

extern "C" JNIEXPORT jdouble JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getDoubleField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putDoubleField(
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


static jfieldID nativeUnsafe_findStaticField(JNIEnv* env, jclass startClass,
                                              const char* fieldName,
                                              const char* expectedSig) {
    if (!env || !startClass || !fieldName) return nullptr;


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
                            if (err == JVMTI_ERROR_NONE && (mods & 0x0008)) {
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



extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getObjectStaticField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putObjectStaticField(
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

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getLongStaticField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putLongStaticField(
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

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getIntStaticField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putIntStaticField(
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

extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getBooleanStaticField(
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

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putBooleanStaticField(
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



extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_invokeMethod(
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


    char paramTypes[32];
    int paramCount = nativeUnsafe_parseParamTypes(sigStr, paramTypes, 32);
    char returnType = nativeUnsafe_getReturnType(sigStr);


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



    jobject result = invokeViaJVMInvokeMethod(env, obj, objClass, name, sigStr, args, false);

    env->ReleaseStringUTFChars(methodName, name);
    env->ReleaseStringUTFChars(sig, sigStr);
    env->DeleteLocalRef(objClass);

    if (result) return result;
    return nativeUnsafe_box(env, returnType, jvalue{});
}

extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_invokeStatic(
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


    jobject result = invokeViaJVMInvokeMethod(env, nullptr, targetClass, name, sigStr, args, true);

    env->ReleaseStringUTFChars(methodName, name);
    env->ReleaseStringUTFChars(sig, sigStr);

    if (result) return result;
    return nativeUnsafe_box(env, returnType, jvalue{});
}



extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_allocateInstance(
    JNIEnv* env, jclass cls, jclass targetClass)
{
    if (!targetClass) return nullptr;
    jobject result = env->AllocObject(targetClass);
    if (env->ExceptionCheck()) env->ExceptionClear();
    return result;
}



extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_objectAddress(
    JNIEnv* env, jclass cls, jobject obj)
{
    guard_rebind_capture(env, REBIND_IDX_NATIVEUNSAFE);
    if (!obj) return 0;
    void* oop = *(void**)obj;
    return (jlong)oop;
}

extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getLongAtAddress(
    JNIEnv* env, jclass cls, jlong address)
{
    if (address == 0) return 0;
    return *(jlong*)address;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putLongAtAddress(
    JNIEnv* env, jclass cls, jlong address, jlong value)
{
    if (address == 0) return;
    *(jlong*)address = value;
}

extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_getIntAtAddress(
    JNIEnv* env, jclass cls, jlong address)
{
    if (address == 0) return 0;
    return *(jint*)address;
}

extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_putIntAtAddress(
    JNIEnv* env, jclass cls, jlong address, jint value)
{
    if (address == 0) return;
    *(jint*)address = value;
}








extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_isWritableAddress(
    JNIEnv* env, jclass cls, jlong address)
{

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








extern "C" JNIEXPORT jobjectArray JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetDeclaredFieldNames(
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


extern "C" JNIEXPORT jstring JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetFieldSig(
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


extern "C" JNIEXPORT jobjectArray JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetDeclaredMethodNames(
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


extern "C" JNIEXPORT jlong JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativeFieldOffset(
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


extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetObjectAt(
        JNIEnv* env, jclass cls, jobject obj, jlong offset)
{
    if (!obj || offset < 0) return nullptr;
    void* oop = *(void**)obj;
    if (!oop) return nullptr;
    jobject* fieldPtr = (jobject*)((char*)oop + offset);
    jobject result = *fieldPtr;
    return result ? (jobject)env->NewLocalRef(result) : nullptr;
}


extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativePutObjectAt(
        JNIEnv* env, jclass cls, jobject obj, jlong offset, jobject value)
{
    if (!obj || offset < 0) return;
    void* oop = *(void**)obj;
    if (!oop) return;
    jobject* fieldPtr = (jobject*)((char*)oop + offset);
    *fieldPtr = value ? (jobject)env->NewGlobalRef(value) : nullptr;
}


extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativePutByteAtAddress(
        JNIEnv* env, jclass cls, jlong address, jbyte value)
{
    if (address == 0) return;
    *(jbyte*)address = value;
}


extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetArrayLength(
        JNIEnv* env, jclass cls, jarray array)
{
    if (!array) return -1;
    return env->GetArrayLength(array);
}


extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetObjectArrayElement(
        JNIEnv* env, jclass cls, jobjectArray array, jint index)
{
    if (!array || index < 0) return nullptr;
    return env->GetObjectArrayElement(array, index);
}


extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_jni_NativeUnsafe_nativePutObjectArrayElement(
        JNIEnv* env, jclass cls, jobjectArray array, jint index, jobject value)
{
    if (!array || index < 0) return;
    env->SetObjectArrayElement(array, index, value);
    if (env->ExceptionCheck()) env->ExceptionClear();
}



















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
    int nextSlot = 2;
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
        e.hookHwBpLen = 4;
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
    if (g_guardExitAllowing) return;
    int n = InterlockedCompareExchange(&g_guardHookCount, 0, 0);
    for (int i = 0; i < n; i++) {
        GuardHookEntry& e = g_guardHooks[i];
        if (!e.armed || !e.addr || !e.name) continue;
        if (std::memcmp(e.addr, e.installed, e.patchLen) != 0) {
            guard_heal_inline_hook(e);
        }
    }
}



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
}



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
                if (vs == 0 || vs > 0x4000000) continue;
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
    g_guardTextHashCur = 1469598103934665603ULL;
    g_guardTextHashCursor = 0;
    g_guardTextCaptured = true;
    fprintf(stderr, "[LOS] GuardCore: .text captured (%p, %zu bytes, hash=0x%llx)\n",
            (void*)g_guardTextBase, (size_t)g_guardTextSize, (unsigned long long)g_guardTextHashBase);
}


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
        g_guardTextHashCur = 1469598103934665603ULL;
    }
}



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
        if (pNtQIP(GetCurrentProcess(), 7  , &debugPort, sizeof(debugPort), &retLen) >= 0
            && debugPort != 0) detected = true;
        HANDLE dbgObj = nullptr;
        if (pNtQIP(GetCurrentProcess(), 30  , &dbgObj, sizeof(dbgObj), &retLen) >= 0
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
    if (!g_guardTextCaptured) return;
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


            if (pNtQIT) {
                void* start = nullptr; ULONG ret = 0;
                if (pNtQIT(h, 9  , &start, sizeof(start), &ret) >= 0 && start) {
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
            if (pNtSIT) pNtSIT(GetCurrentThread(), 17  , nullptr, 0);
        }
    }
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_ABOVE_NORMAL);
    guard_capture_self_text();
    fprintf(stderr, "[LOS] GuardCore: watchdog thread started (tid=%lu, interval=%dms)\n",
            GetCurrentThreadId(), (int)g_cfgGuardIntervalMs);
    UINT64 tick = 0;
    while (g_guardThreadRunning) {
            try {
                guard_check_vtable_hooks();
                guard_check_inline_hooks();
                if ((tick % 2) == 0) guard_hook_watch_refresh();
                guard_check_poller_liveness();
            guard_text_integrity_chunk();
            if ((tick % 3) == 0) guard_check_debugger();
            if ((tick % 5) == 0) guard_check_threads();
        } catch (...) {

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
    g_guardThreadRunning = false;
}

static void guard_core_allow_exit() {
    g_guardExitAllowing = true;
}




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
    {(char*)"getObjectField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getObjectField},
    {(char*)"putObjectField", (char*)"(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putObjectField},
    {(char*)"getLongField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)J", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getLongField},
    {(char*)"putLongField", (char*)"(Ljava/lang/Object;Ljava/lang/String;J)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putLongField},
    {(char*)"getIntField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)I", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getIntField},
    {(char*)"putIntField", (char*)"(Ljava/lang/Object;Ljava/lang/String;I)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putIntField},
    {(char*)"getBooleanField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)Z", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getBooleanField},
    {(char*)"putBooleanField", (char*)"(Ljava/lang/Object;Ljava/lang/String;Z)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putBooleanField},
    {(char*)"putShortField", (char*)"(Ljava/lang/Object;Ljava/lang/String;S)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putShortField},
    {(char*)"putByteField", (char*)"(Ljava/lang/Object;Ljava/lang/String;B)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putByteField},
    {(char*)"getFloatField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)F", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getFloatField},
    {(char*)"putFloatField", (char*)"(Ljava/lang/Object;Ljava/lang/String;F)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putFloatField},
    {(char*)"getDoubleField", (char*)"(Ljava/lang/Object;Ljava/lang/String;)D", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getDoubleField},
    {(char*)"putDoubleField", (char*)"(Ljava/lang/Object;Ljava/lang/String;D)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putDoubleField},
    {(char*)"getObjectStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getObjectStaticField},
    {(char*)"putObjectStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Object;)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putObjectStaticField},
    {(char*)"getLongStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;)J", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getLongStaticField},
    {(char*)"putLongStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;J)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putLongStaticField},
    {(char*)"getIntStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;)I", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getIntStaticField},
    {(char*)"putIntStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;I)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putIntStaticField},
    {(char*)"getBooleanStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;)Z", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getBooleanStaticField},
    {(char*)"putBooleanStaticField", (char*)"(Ljava/lang/Class;Ljava/lang/String;Z)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putBooleanStaticField},
    {(char*)"invokeMethod", (char*)"(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_invokeMethod},
    {(char*)"invokeStatic", (char*)"(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_invokeStatic},
    {(char*)"allocateInstance", (char*)"(Ljava/lang/Class;)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_allocateInstance},
    {(char*)"objectAddress", (char*)"(Ljava/lang/Object;)J", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_objectAddress},
    {(char*)"getLongAtAddress", (char*)"(J)J", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getLongAtAddress},
    {(char*)"putLongAtAddress", (char*)"(JJ)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putLongAtAddress},
    {(char*)"getIntAtAddress", (char*)"(J)I", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_getIntAtAddress},
    {(char*)"putIntAtAddress", (char*)"(JI)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_putIntAtAddress},
    {(char*)"isWritableAddress", (char*)"(J)Z", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_isWritableAddress},
    {(char*)"nativeGetDeclaredFieldNames", (char*)"(Ljava/lang/Class;)[Ljava/lang/String;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetDeclaredFieldNames},
    {(char*)"nativeGetFieldSig", (char*)"(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/String;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetFieldSig},
    {(char*)"nativeGetDeclaredMethodNames", (char*)"(Ljava/lang/Class;)[Ljava/lang/String;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetDeclaredMethodNames},
    {(char*)"nativeFieldOffset", (char*)"(Ljava/lang/Class;Ljava/lang/String;)J", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativeFieldOffset},
    {(char*)"nativeGetObjectAt", (char*)"(Ljava/lang/Object;J)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetObjectAt},
    {(char*)"nativePutObjectAt", (char*)"(Ljava/lang/Object;JLjava/lang/Object;)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativePutObjectAt},
    {(char*)"nativePutByteAtAddress", (char*)"(JB)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativePutByteAtAddress},
    {(char*)"nativeGetArrayLength", (char*)"(Ljava/lang/Object;)I", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetArrayLength},
    {(char*)"nativeGetObjectArrayElement", (char*)"(Ljava/lang/Object;I)Ljava/lang/Object;", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativeGetObjectArrayElement},
    {(char*)"nativePutObjectArrayElement", (char*)"(Ljava/lang/Object;ILjava/lang/Object;)V", (void*)&Java_com_lx_loveofszh_jni_NativeUnsafe_nativePutObjectArrayElement},
};

static JNINativeMethod g_rebind_bridge_methods[] = {
    {(char*)"nativeDecrypt", (char*)"(Ljava/lang/String;[B)[B", (void*)&Java_com_lx_loveofszh_jni_LOSNativeBridge_nativeDecrypt},
};

static JNINativeMethod g_rebind_earlywindow_methods[] = {
    {(char*)"nativeAllowExit", (char*)"(I)V", (void*)&Java_com_lx_loveofszh_service_LOSEarlyWindowProvider_nativeAllowExit},
};

static JNINativeMethod g_rebind_resdec_methods[] = {
    {(char*)"dec", (char*)"(Ljava/lang/String;[B)[B", (void*)&Java_com_lx_loveofszh_jni_LosResDec_dec},
};





extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_recode_client_ClientDeathPlayer_m_21223_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 0.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_recode_client_ClientDeathPlayer_m_21233_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 0.0f;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_recode_client_ClientDeathPlayer_m_6084_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return JNI_FALSE;
}

extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_recode_server_ServerDeathPlayer_m_21223_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 0.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_recode_server_ServerDeathPlayer_m_21233_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 0.0f;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_recode_server_ServerDeathPlayer_m_6084_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return JNI_FALSE;
}

static JNINativeMethod g_rebind_cdp_methods[] = {
    {(char*)"m_21223_", (char*)"()F", (void*)&Java_com_lx_loveofszh_recode_client_ClientDeathPlayer_m_21223_},
    {(char*)"m_21233_", (char*)"()F", (void*)&Java_com_lx_loveofszh_recode_client_ClientDeathPlayer_m_21233_},
    {(char*)"m_6084_", (char*)"()Z", (void*)&Java_com_lx_loveofszh_recode_client_ClientDeathPlayer_m_6084_},
};

static JNINativeMethod g_rebind_sdp_methods[] = {
    {(char*)"m_21223_", (char*)"()F", (void*)&Java_com_lx_loveofszh_recode_server_ServerDeathPlayer_m_21223_},
    {(char*)"m_21233_", (char*)"()F", (void*)&Java_com_lx_loveofszh_recode_server_ServerDeathPlayer_m_21233_},
    {(char*)"m_6084_", (char*)"()Z", (void*)&Java_com_lx_loveofszh_recode_server_ServerDeathPlayer_m_6084_},
};


extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_recode_client_ClientGodPlayer_m_21223_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 20.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_recode_client_ClientGodPlayer_m_21233_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 20.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_recode_server_ServerGodPlayer_m_21223_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 20.0f;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_lx_loveofszh_recode_server_ServerGodPlayer_m_21233_(JNIEnv* env, jobject self) {
    (void)env; (void)self;
    return 20.0f;
}

static JNINativeMethod g_rebind_cgp_methods[] = {
    {(char*)"m_21223_", (char*)"()F", (void*)&Java_com_lx_loveofszh_recode_client_ClientGodPlayer_m_21223_},
    {(char*)"m_21233_", (char*)"()F", (void*)&Java_com_lx_loveofszh_recode_client_ClientGodPlayer_m_21233_},
};

static JNINativeMethod g_rebind_sgp_methods[] = {
    {(char*)"m_21223_", (char*)"()F", (void*)&Java_com_lx_loveofszh_recode_server_ServerGodPlayer_m_21223_},
    {(char*)"m_21233_", (char*)"()F", (void*)&Java_com_lx_loveofszh_recode_server_ServerGodPlayer_m_21233_},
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
    e1.className = "com/lx/loveofszh/jni/NativeUnsafe";
    e1.cls = nullptr; e1.methods = g_rebind_nu_methods;
    e1.methodCount = (jint)(sizeof(g_rebind_nu_methods) / sizeof(JNINativeMethod));
    e1.failCount = 0; e1.retryBackoff = 0; e1.scanMissCount = 0;

    RebindEntry& e2 = g_rebindEntries[REBIND_IDX_LOSNATIVEBRIDGE];
    e2.className = "com/lx/loveofszh/jni/LOSNativeBridge";
    e2.cls = nullptr; e2.methods = g_rebind_bridge_methods;
    e2.methodCount = (jint)(sizeof(g_rebind_bridge_methods) / sizeof(JNINativeMethod));
    e2.failCount = 0; e2.retryBackoff = 0; e2.scanMissCount = 0;

    RebindEntry& e3 = g_rebindEntries[REBIND_IDX_EARLYWINDOW];
    e3.className = "com/lx/loveofszh/service/LOSEarlyWindowProvider";
    e3.cls = nullptr; e3.methods = g_rebind_earlywindow_methods;
    e3.methodCount = (jint)(sizeof(g_rebind_earlywindow_methods) / sizeof(JNINativeMethod));
    e3.failCount = 0; e3.retryBackoff = 0; e3.scanMissCount = 0;

    RebindEntry& e4 = g_rebindEntries[REBIND_IDX_LOSRESDEC];
    e4.className = "com/lx/loveofszh/jni/LosResDec";
    e4.cls = nullptr; e4.methods = g_rebind_resdec_methods;
    e4.methodCount = (jint)(sizeof(g_rebind_resdec_methods) / sizeof(JNINativeMethod));
    e4.failCount = 0; e4.retryBackoff = 0; e4.scanMissCount = 0;

    RebindEntry& e5 = g_rebindEntries[REBIND_IDX_CLIENTDEATHPLAYER];
    e5.className = "com/lx/loveofszh/recode/client/ClientDeathPlayer";
    e5.cls = nullptr; e5.methods = g_rebind_cdp_methods;
    e5.methodCount = (jint)(sizeof(g_rebind_cdp_methods) / sizeof(JNINativeMethod));
    e5.failCount = 0; e5.retryBackoff = 0; e5.scanMissCount = 0;

    RebindEntry& e6 = g_rebindEntries[REBIND_IDX_CLIENTGODPLAYER];
    e6.className = "com/lx/loveofszh/recode/client/ClientGodPlayer";
    e6.cls = nullptr; e6.methods = g_rebind_cgp_methods;
    e6.methodCount = (jint)(sizeof(g_rebind_cgp_methods) / sizeof(JNINativeMethod));
    e6.failCount = 0; e6.retryBackoff = 0; e6.scanMissCount = 0;

    RebindEntry& e7 = g_rebindEntries[REBIND_IDX_SERVERGODPLAYER];
    e7.className = "com/lx/loveofszh/recode/server/ServerGodPlayer";
    e7.cls = nullptr; e7.methods = g_rebind_sgp_methods;
    e7.methodCount = (jint)(sizeof(g_rebind_sgp_methods) / sizeof(JNINativeMethod));
    e7.failCount = 0; e7.retryBackoff = 0; e7.scanMissCount = 0;

    RebindEntry& e8 = g_rebindEntries[REBIND_IDX_SERVERDEATHPLAYER];
    e8.className = "com/lx/loveofszh/recode/server/ServerDeathPlayer";
    e8.cls = nullptr; e8.methods = g_rebind_sdp_methods;
    e8.methodCount = (jint)(sizeof(g_rebind_sdp_methods) / sizeof(JNINativeMethod));
    e8.failCount = 0; e8.retryBackoff = 0; e8.scanMissCount = 0;

    InterlockedExchange(&g_rebindEntriesInited, 1);
}

static volatile LONG g_rebindLockInitFlag = 0;

static void guard_rebind_ensure_lock() {

    if (InterlockedCompareExchange(&g_rebindLockInitFlag, 1, 0) == 0) {
        InitializeCriticalSection(&g_rebindLock);
    }
}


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



static void guard_rebind_tick(JNIEnv* env) {
    if (!g_cfgNativeGuard) return;
    if (!env || !g_jvm) return;
    static int s_tick = 0;
    if (++s_tick < 400) return;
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
            InterlockedExchange(&e.retryBackoff, 5);
            static volatile LONG s_logCount = 0;
            if (InterlockedIncrement(&s_logCount) <= 10) {
                fprintf(stderr, "[LOS] GuardCore: rebind FAILED for %s (rc=%d) — class possibly redefined by enemy\n",
                        e.className, (int)rc);
            }
        }
    }
}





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
