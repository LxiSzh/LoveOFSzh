#include <windows.h>
#include <intrin.h>
#include <Psapi.h>
#include <aclapi.h>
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
static bool g_cfgDisableGdi = true;
static bool g_cfgDisableWindow = true;
static bool g_cfgBindSwapBuffers = true;
static bool g_cfgLoaded = false;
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
        fprintf(stderr, "[LOS] config loaded from: %s\n", foundPath.c_str());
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
static JavaVM* g_jvm = nullptr;
static jvmtiEnv* g_jvmti = nullptr;
static volatile bool g_hooked = false;
static HMODULE g_selfModule = nullptr;
static volatile bool g_instrGuardActive = false;
static volatile bool g_instrNativeRegPending = false;
static volatile bool g_instrBytecodeInjected = false;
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
#define JVMTI_VT_IDX_SetEventCallbacks    121
#define JVMTI_VT_IDX_RedefineClasses       86
#define JVMTI_VT_IDX_RetransformClasses   151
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
typedef BOOL (WINAPI *CreateProcessW_t)(
    LPCWSTR, LPWSTR, LPSECURITY_ATTRIBUTES, LPSECURITY_ATTRIBUTES,
    BOOL, DWORD, LPVOID, LPCWSTR, LPSTARTUPINFOW, LPPROCESS_INFORMATION);
static CreateProcessW_t g_orig_CreateProcessW = nullptr;
static volatile bool g_createProcessHooked = false;
static volatile LONG g_createProcessBlockCount = 0;
static volatile LONG g_losRestoreCount = 0;
static volatile LONG g_losHookCalls = 0;
static DWORD g_mainThreadId = 0;
static DWORD g_selfPid = 0;
static volatile bool g_processProtected = false;
static volatile LONG g_exitProcessBlockCount = 0;
static volatile LONG g_terminateProcessBlockCount = 0;
typedef void (WINAPI *ExitProcess_t)(UINT);
static ExitProcess_t g_orig_ExitProcess = nullptr;
static volatile bool g_exitProcessHooked = false;
typedef BOOL (WINAPI *TerminateProcess_t)(HANDLE, UINT);
static TerminateProcess_t g_orig_TerminateProcess = nullptr;
static volatile bool g_terminateProcessHooked = false;
#pragma comment(lib, "psapi.lib")
#pragma comment(lib, "advapi32.lib")
static HMODULE find_jvm_module() {
    const char* names[] = { "jvm", "jvm.dll", "hotspot", "hotspot.dll", "java" };
    for (int i = 0; i < 5; i++) {
        HMODULE h = GetModuleHandleA(names[i]);
        if (h) return h;
    }
    HMODULE mods[1024];
    DWORD needed;
    HANDLE proc = GetCurrentProcess();
    if (EnumProcessModules(proc, mods, sizeof(mods), &needed)) {
        for (DWORD i = 0; i < (needed / sizeof(HMODULE)); i++) {
            if (GetProcAddress(mods[i], "Unsafe_PutInt")) {
                return mods[i];
            }
        }
    }
    return nullptr;
}
static int x64_insn_len(BYTE* code);
static jclass  g_jsniClass  = nullptr;
static jfieldID g_jsni_cmd   = nullptr;
static jfieldID g_jsni_args  = nullptr;
static jfieldID g_jsni_result = nullptr;
static volatile bool g_jsni_ready = false;
static volatile LONG* g_jsniProcessingFlag = nullptr;
static HANDLE g_jsniFlagMap = nullptr;
static jclass     g_clh_class  = nullptr;
static jmethodID  g_clh_method = nullptr;
static volatile bool g_clh_active = false;
static jclass     g_bsb_class  = nullptr;
static jmethodID  g_bsb_method = nullptr;
static volatile bool g_bsb_active = false;
static jvmtiEnv*  g_eop_jvmti_env = nullptr;
static bool g_eop_present = false;
typedef BOOL (WINAPI *WglSwapBuffersFn)(HDC);
static WglSwapBuffersFn g_orig_wglSwapBuffers = nullptr;
static volatile bool g_swapBuffersHooked = false;
static BYTE g_swap_orig_bytes[20];
static int g_swap_orig_patchLen = 0;
static BYTE* g_swap_orig_addr = nullptr;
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
static void jsni_handle_ReapplyMixinPro(JNIEnv* env, jobjectArray args, jint argCount);
static void jsni_handle_SetEOPPresent(JNIEnv* env, jobjectArray args, jint argCount);
static bool init_jsni(JNIEnv* env) {
    if (g_jsni_ready) return true;
    jclass found = nullptr;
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
static thread_local bool g_poll_jsni_in_progress = false;
static thread_local bool g_is_poller_thread = false;
static thread_local bool g_clh_in_progress = false;
static void poll_jsni(JNIEnv* env) {
    if (!init_jsni(env)) {
        static int initFailLogCount = 0;
        initFailLogCount++;
        if (initFailLogCount % 400 == 1) {  
            fprintf(stderr, "[LOS] poll_jsni: init_jsni failed (count=%d), g_jvmti=%p, JSNI class not loaded yet?\n",
                    initFailLogCount, (void*)g_jvmti);
        }
        return;
    }
    if (g_poll_jsni_in_progress) return;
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
        if (pollerSeenLogCount < 20) {
            pollerSeenLogCount++;
            fprintf(stderr, "[LOS] poll_jsni: seen cmd='%s' (poller=%d, jvmti=%p)\n",
                    cmd, (int)g_is_poller_thread, (void*)g_jvmti);
        }
    }
    jobjectArray jargs = (jobjectArray)env->GetStaticObjectField(g_jsniClass, g_jsni_args);
    jint argCount = jargs ? env->GetArrayLength(jargs) : 0;
    bool needsJvmti = (std::strcmp(cmd, "RetransformClass") == 0 ||
                       std::strcmp(cmd, "RetransformClassLOS") == 0 ||
                       std::strcmp(cmd, "RetransformClassesLOSBatch") == 0 ||
                       std::strcmp(cmd, "RedefineClass") == 0 ||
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
                       std::strcmp(cmd, "RetransformClassesLOSBatch") == 0);
    if (needsGuard && !g_is_poller_thread) {
        env->ReleaseStringUTFChars(jcmd, cmd);
        return;
    }
    bool guardAcquired = false;
    if (needsGuard && g_jsniProcessingFlag) {
        if (InterlockedCompareExchange(const_cast<LONG*>(g_jsniProcessingFlag), 1, 0) != 0) {
            fprintf(stderr, "[LOS] poll_jsni: g_jsniProcessingFlag stuck at 1, force-resetting for cmd='%s'\n", cmd);
            InterlockedExchange(const_cast<LONG*>(g_jsniProcessingFlag), 0);
            if (InterlockedCompareExchange(const_cast<LONG*>(g_jsniProcessingFlag), 1, 0) != 0) {
                env->ReleaseStringUTFChars(jcmd, cmd);
                return;
            }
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
        else if (std::strcmp(cmd, "ReapplyMixinPro") == 0) {
            jsni_handle_ReapplyMixinPro(env, jargs, argCount);
        }
        else if (std::strcmp(cmd, "SetEOPPresent") == 0) {
            jsni_handle_SetEOPPresent(env, jargs, argCount);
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
    while (g_jsniPollerRunning) {
        poll_jsni(env);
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
    if (!g_swapBuffersHooked) {
        HMODULE opengl32 = GetModuleHandleA("opengl32.dll");
        if (opengl32) {
            g_orig_wglSwapBuffers = (WglSwapBuffersFn)GetProcAddress(opengl32, "wglSwapBuffers");
            if (g_orig_wglSwapBuffers) {
                BYTE* orig = (BYTE*)g_orig_wglSwapBuffers;
                int patchLen = 0;
                while (patchLen < 14) { patchLen += x64_insn_len(orig + patchLen); }
                std::memcpy(g_swap_orig_bytes, orig, patchLen);
                g_swap_orig_patchLen = patchLen;
                g_swap_orig_addr = orig;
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
static BOOL WINAPI hooked_wglSwapBuffers(HDC hdc) {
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
static void apply_return_func(const char* dll, const char* func) {
    HMODULE hMod = GetModuleHandleA(dll);
    if (!hMod) hMod = LoadLibraryA(dll);
    if (!hMod) return;
    FARPROC addr = GetProcAddress(hMod, func);
    if (!addr) return;
    DWORD old;
    if (VirtualProtect(addr, 3, PAGE_EXECUTE_READWRITE, &old)) {
        BYTE* code = (BYTE*)addr;
        code[0] = 0x31;
        code[1] = 0xC0;
        code[2] = 0xC3;
        VirtualProtect(addr, 3, old, &old);
    }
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
static void jsni_handle_RetransformClass(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1 || !g_jvmti) return;
    jclass cls = (jclass)env->GetObjectArrayElement(args, 0);
    if (!cls) return;
    jvmtiError err = g_jvmti->RetransformClasses(1, &cls);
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
    jvmtiError err = g_jvmti->RedefineClasses(1, &def);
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
static void jsni_handle_DisableWindow(JNIEnv* env, jobjectArray args, jint argCount) {
    HWND hwnd = FindWindowA("GLFW30", nullptr);
    if (hwnd) {
        ShowWindow(hwnd, SW_HIDE);
    }
}
static void jsni_handle_SetEOPPresent(JNIEnv* env, jobjectArray args, jint argCount) {
    if (argCount < 1) return;
    jobject valObj = env->GetObjectArrayElement(args, 0);
    if (!valObj) return;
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
    jint classCount = 0;
    jclass* classes = nullptr;
    jvmtiError err = g_jvmti->GetLoadedClasses(&classCount, &classes);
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
        jvmtiError err = g_jvmti->RetransformClasses(batchLen, modifiable.data() + i);
        if (err == JVMTI_ERROR_NONE) {
            successCount += batchLen;
        } else {
            lastErr = err;
            for (jint j = i; j < batchEnd; j++) {
                jvmtiError singleErr = g_jvmti->RetransformClasses(1, &modifiable[j]);
                if (singleErr == JVMTI_ERROR_NONE) successCount++;
            }
        }
    }
    fprintf(stderr, "[LOS] ReapplyMixinPro: retransformed %d / %zu classes, lastErr=%d\n",
            (int)successCount, modifiable.size(), (int)lastErr);
    if (g_eop_present && g_eop_jvmti_env) {
        g_eop_jvmti_env->SetEventNotificationMode(
            JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
    }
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
    vtable[JVMTI_VT_IDX_RedefineClasses]    = (void*)hooked_jvmti_RedefineClasses;
    vtable[JVMTI_VT_IDX_RetransformClasses] = (void*)hooked_jvmti_RetransformClasses;
    VirtualProtect(vtable, 152 * sizeof(void*), oldProtect, &oldProtect);
}
static volatile bool g_jvmtiWatchdogRunning = false;
static HANDLE g_jvmtiWatchdogThread = nullptr;
static bool check_jvmti_env_valid() {
    if (!g_jvmti) return false;
    __try {
        jvmtiCapabilities caps = {0};
        caps.can_retransform_classes = 1;
        caps.can_retransform_any_class = 1;
        caps.can_redefine_classes = 1;
        caps.can_redefine_any_class = 1;
        if (g_jvmti->AddCapabilities(&caps) != JVMTI_ERROR_NONE) return false;
        jvmtiEventCallbacks callbacks = {0};
        callbacks.ClassFileLoadHook = &classFileLoadHook;
        if (g_jvmti->SetEventCallbacks(&callbacks, (jint)sizeof(callbacks)) != JVMTI_ERROR_NONE) return false;
        g_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
        return true;
    } __except(EXCEPTION_EXECUTE_HANDLER) {
        return false;
    }
}
static bool reregister_jvmti_agent() {
    if (!g_jvm) return false;
    jvmtiEnv* new_jvmti = nullptr;
    if (g_jvm->GetEnv((void**)&new_jvmti, JVMTI_VERSION_1_2) != JNI_OK || !new_jvmti) {
        fprintf(stderr, "[LOS] JVMTI watchdog: GetEnv failed, cannot re-register\n");
        return false;
    }
    patch_foreign_env_vtable(new_jvmti);
    jvmtiCapabilities caps = {0};
    caps.can_retransform_classes = 1;
    caps.can_retransform_any_class = 1;
    caps.can_redefine_classes = 1;
    caps.can_redefine_any_class = 1;
    new_jvmti->AddCapabilities(&caps);
    jvmtiEventCallbacks callbacks = {0};
    callbacks.ClassFileLoadHook = &classFileLoadHook;
    new_jvmti->SetEventCallbacks(&callbacks, (jint)sizeof(callbacks));
    new_jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr);
    g_jvmti = new_jvmti;
    fprintf(stderr, "[LOS] JVMTI watchdog: agent re-registered (env=%p)\n", (void*)new_jvmti);
    return true;
}
static DWORD WINAPI jvmti_watchdog_thread(LPVOID) {
    JNIEnv* env = nullptr;
    JavaVMAttachArgs args = {0};
    args.version = JNI_VERSION_1_6;
    args.name = (char*)"LOS-JVMTI-Watchdog";
    if (g_jvm->AttachCurrentThread((void**)&env, &args) != JNI_OK || !env) {
        g_jvmtiWatchdogRunning = false;
        return 1;
    }
    fprintf(stderr, "[LOS] jvmti_watchdog_thread: started (tid=%lu)\n", GetCurrentThreadId());
    while (g_jvmtiWatchdogRunning) {
        Sleep(500);
        if (!g_jvmtiWatchdogRunning) break;
        if (!check_jvmti_env_valid()) {
            fprintf(stderr, "[LOS] JVMTI watchdog: env invalid, re-registering...\n");
            reregister_jvmti_agent();
        }
    }
    g_jvm->DetachCurrentThread();
    return 0;
}
static void start_jvmti_watchdog() {
    if (g_jvmtiWatchdogRunning) return;
    if (!g_jvm || !g_jvmti) return;
    g_jvmtiWatchdogRunning = true;
    g_jvmtiWatchdogThread = CreateThread(nullptr, 0, jvmti_watchdog_thread, nullptr, 0, nullptr);
}
static bool env_contains_tool_guard(LPVOID lpEnv) {
    if (!lpEnv) return false;
    WCHAR* env = (WCHAR*)lpEnv;
    while (*env) {
        if (wcsstr(env, L"TOOL_GUARD_") != nullptr) return true;
        env += wcslen(env) + 1;
    }
    return false;
}
static void strip_tool_guard_env_vars() {
    LPWCH rawEnv = GetEnvironmentStringsW();
    if (!rawEnv) return;
    WCHAR* env = rawEnv;
    while (*env) {
        if (wcsncmp(env, L"TOOL_GUARD_", 11) == 0) {
            WCHAR name[256];
            WCHAR* eq = wcschr(env, L'=');
            int nameLen = eq ? (int)(eq - env) : (int)wcslen(env);
            if (nameLen > 255) nameLen = 255;
            wcsncpy_s(name, 256, env, nameLen);
            name[nameLen] = 0;
            SetEnvironmentVariableW(name, nullptr);
        }
        env += wcslen(env) + 1;
    }
    FreeEnvironmentStringsW(rawEnv);
}
static bool is_dangerous_process_command(LPCWSTR lpAppName, LPWSTR lpCmdLine) {
    if (g_selfPid == 0) return false;
    WCHAR pidStr[32];
    swprintf_s(pidStr, 32, L"%lu", g_selfPid);
    if (lpCmdLine) {
        if (wcslen(lpCmdLine) < 8192) {
            WCHAR lowerCmd[8192];
            wcsncpy_s(lowerCmd, 8192, lpCmdLine, _TRUNCATE);
            CharLowerW(lowerCmd);
            if (wcsstr(lowerCmd, L"taskkill")) return true;
            if (wcsstr(lowerCmd, L"wmic") && wcsstr(lowerCmd, L"process")) return true;
            if (wcsstr(lowerCmd, L"ntsd")) return true;
            if (wcsstr(lowerCmd, pidStr)) return true;
            if (wcsstr(lowerCmd, L"stop-process")) return true;
            if (wcsstr(lowerCmd, L"powershell") && wcsstr(lowerCmd, L"kill")) return true;
            if (wcsstr(lowerCmd, L"cmd") && wcsstr(lowerCmd, L"/c") && wcsstr(lowerCmd, L"kill")) return true;
        }
    }
    if (lpAppName) {
        if (wcslen(lpAppName) < 1024) {
            WCHAR lowerApp[1024];
            wcsncpy_s(lowerApp, 1024, lpAppName, _TRUNCATE);
            CharLowerW(lowerApp);
            if (wcsstr(lowerApp, L"taskkill")) return true;
            if (wcsstr(lowerApp, L"wmic")) return true;
            if (wcsstr(lowerApp, L"ntsd")) return true;
        }
    }
    return false;
}
static BOOL WINAPI hooked_CreateProcessW(
    LPCWSTR lpAppName, LPWSTR lpCmdLine,
    LPSECURITY_ATTRIBUTES lpProcAttr, LPSECURITY_ATTRIBUTES lpThreadAttr,
    BOOL bInherit, DWORD dwFlags, LPVOID lpEnv,
    LPCWSTR lpCurDir, LPSTARTUPINFOW lpStartup, LPPROCESS_INFORMATION lpProcInfo)
{
    if (is_dangerous_process_command(lpAppName, lpCmdLine)) {
        InterlockedIncrement(&g_createProcessBlockCount);
        fprintf(stderr, "[LOS] BLOCKED CreateProcessW (dangerous cmd): %ls %ls\n",
                lpAppName ? lpAppName : L"(null)", lpCmdLine ? lpCmdLine : L"(null)");
        if (lpProcInfo) { lpProcInfo->hProcess = NULL; lpProcInfo->hThread = NULL; }
        return FALSE;
    }
    if (!env_contains_tool_guard(lpEnv)) {
        return g_orig_CreateProcessW(lpAppName, lpCmdLine, lpProcAttr, lpThreadAttr,
            bInherit, dwFlags, lpEnv, lpCurDir, lpStartup, lpProcInfo);
    }
    InterlockedIncrement(&g_createProcessBlockCount);
    int strippedLen = 0;
    WCHAR* src = (WCHAR*)lpEnv;
    while (*src) {
        int len = (int)wcslen(src) + 1;
        if (wcsncmp(src, L"TOOL_GUARD_", 11) != 0) strippedLen += len;
        src += len;
    }
    strippedLen++;
    WCHAR* strippedEnv = (WCHAR*)malloc(strippedLen * sizeof(WCHAR));
    if (!strippedEnv) {
        return g_orig_CreateProcessW(lpAppName, lpCmdLine, lpProcAttr, lpThreadAttr,
            bInherit, dwFlags, nullptr, lpCurDir, lpStartup, lpProcInfo);
    }
    int wp = 0;
    src = (WCHAR*)lpEnv;
    while (*src) {
        int len = (int)wcslen(src) + 1;
        if (wcsncmp(src, L"TOOL_GUARD_", 11) != 0) {
            memcpy(strippedEnv + wp, src, len * sizeof(WCHAR));
            wp += len;
        }
        src += len;
    }
    strippedEnv[wp] = 0;
    BOOL result = g_orig_CreateProcessW(lpAppName, lpCmdLine, lpProcAttr, lpThreadAttr,
        bInherit, dwFlags, strippedEnv, lpCurDir, lpStartup, lpProcInfo);
    free(strippedEnv);
    return result;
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
static bool hook_createprocess() {
    if (g_createProcessHooked) return true;
    HMODULE kernel32 = GetModuleHandleA("kernel32.dll");
    if (!kernel32) return false;
    g_orig_CreateProcessW = (CreateProcessW_t)GetProcAddress(kernel32, "CreateProcessW");
    if (!g_orig_CreateProcessW) return false;
    BYTE* orig = (BYTE*)g_orig_CreateProcessW;
    int patchLen = 0;
    while (patchLen < 14) { patchLen += x64_insn_len(orig + patchLen); }
    int trampSize = patchLen + 14;
    BYTE* tramp = (BYTE*)VirtualAlloc(nullptr, trampSize, MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
    if (!tramp) return false;
    memcpy(tramp, orig, patchLen);
    tramp[patchLen] = 0xFF; tramp[patchLen + 1] = 0x25;
    *(DWORD*)(tramp + patchLen + 2) = 0;
    *(BYTE**)(tramp + patchLen + 6) = orig + patchLen;
    g_orig_CreateProcessW = (CreateProcessW_t)tramp;
    DWORD old;
    VirtualProtect(orig, 14, PAGE_EXECUTE_READWRITE, &old);
    orig[0] = 0xFF; orig[1] = 0x25;
    *(DWORD*)(orig + 2) = 0;
    *(BYTE**)(orig + 6) = (BYTE*)hooked_CreateProcessW;
    VirtualProtect(orig, 14, old, &old);
    g_createProcessHooked = true;
    return true;
}
static bool protect_process_from_termination() {
    if (g_processProtected) return true;
    HANDLE hProcess = GetCurrentProcess();
    PACL oldDacl = nullptr;
    PSECURITY_DESCRIPTOR psd = nullptr;
    DWORD ret = GetSecurityInfo(hProcess, SE_KERNEL_OBJECT,
        DACL_SECURITY_INFORMATION, nullptr, nullptr, &oldDacl, nullptr, &psd);
    if (ret != ERROR_SUCCESS) {
        return false;
    }
    SID_IDENTIFIER_AUTHORITY auth = SECURITY_WORLD_SID_AUTHORITY;
    PSID everyoneSid = nullptr;
    if (!AllocateAndInitializeSid(&auth, 1, SECURITY_WORLD_RID, 0, 0, 0, 0, 0, 0, 0, &everyoneSid)) {
        LocalFree(psd);
        return false;
    }
    EXPLICIT_ACCESSW ea = {0};
    ea.grfAccessPermissions = PROCESS_TERMINATE | PROCESS_CREATE_THREAD | PROCESS_VM_WRITE | PROCESS_VM_OPERATION;
    ea.grfAccessMode = DENY_ACCESS;
    ea.grfInheritance = NO_INHERITANCE;
    BuildTrusteeWithSidW(&ea.Trustee, everyoneSid);
    PACL newDacl = nullptr;
    DWORD eaRet = SetEntriesInAclW(1, &ea, oldDacl, &newDacl);
    FreeSid(everyoneSid);
    if (eaRet != ERROR_SUCCESS) {
        LocalFree(psd);
        return false;
    }
    DWORD siRet = SetSecurityInfo(hProcess, SE_KERNEL_OBJECT,
        DACL_SECURITY_INFORMATION, nullptr, nullptr, newDacl, nullptr);
    LocalFree(newDacl);
    LocalFree(psd);
    if (siRet != ERROR_SUCCESS) {
        return false;
    }
    g_processProtected = true;
    fprintf(stderr, "[LOS] Process DACL protected (denied PROCESS_TERMINATE/CREATE_THREAD/VM_WRITE to Everyone)\n");
    return true;
}
static void WINAPI hooked_ExitProcess(UINT exitCode) {
    DWORD callerTid = GetCurrentThreadId();
    if (g_mainThreadId != 0 && callerTid != g_mainThreadId) {
        InterlockedIncrement(&g_exitProcessBlockCount);
        fprintf(stderr, "[LOS] BLOCKED ExitProcess(%u) from non-main thread %lu (main=%lu)\n",
                exitCode, callerTid, g_mainThreadId);
        ExitThread(0);
    }
    if (g_orig_ExitProcess) {
        g_orig_ExitProcess(exitCode);
    }
}
static BOOL WINAPI hooked_TerminateProcess(HANDLE hProcess, UINT uExitCode) {
    if (hProcess == NULL || hProcess == GetCurrentProcess()) {
        DWORD callerTid = GetCurrentThreadId();
        if (g_mainThreadId != 0 && callerTid != g_mainThreadId) {
            InterlockedIncrement(&g_terminateProcessBlockCount);
            fprintf(stderr, "[LOS] BLOCKED TerminateProcess(self, %u) from non-main thread %lu (main=%lu)\n",
                    uExitCode, callerTid, g_mainThreadId);
            return FALSE;
        }
    }
    return g_orig_TerminateProcess(hProcess, uExitCode);
}
static bool hook_exit_process() {
    if (g_exitProcessHooked) return true;
    HMODULE kernel32 = GetModuleHandleA("kernel32.dll");
    if (!kernel32) return false;
    g_orig_ExitProcess = (ExitProcess_t)GetProcAddress(kernel32, "ExitProcess");
    if (!g_orig_ExitProcess) return false;
    BYTE* orig = (BYTE*)g_orig_ExitProcess;
    int patchLen = 0;
    while (patchLen < 14) { patchLen += x64_insn_len(orig + patchLen); }
    int trampSize = patchLen + 14;
    BYTE* tramp = (BYTE*)VirtualAlloc(nullptr, trampSize, MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
    if (!tramp) return false;
    memcpy(tramp, orig, patchLen);
    tramp[patchLen] = 0xFF; tramp[patchLen + 1] = 0x25;
    *(DWORD*)(tramp + patchLen + 2) = 0;
    *(BYTE**)(tramp + patchLen + 6) = orig + patchLen;
    g_orig_ExitProcess = (ExitProcess_t)tramp;
    DWORD old;
    VirtualProtect(orig, 14, PAGE_EXECUTE_READWRITE, &old);
    orig[0] = 0xFF; orig[1] = 0x25;
    *(DWORD*)(orig + 2) = 0;
    *(BYTE**)(orig + 6) = (BYTE*)hooked_ExitProcess;
    VirtualProtect(orig, 14, old, &old);
    g_exitProcessHooked = true;
    fprintf(stderr, "[LOS] ExitProcess hooked\n");
    return true;
}
static bool hook_terminate_process() {
    if (g_terminateProcessHooked) return true;
    HMODULE kernel32 = GetModuleHandleA("kernel32.dll");
    if (!kernel32) return false;
    g_orig_TerminateProcess = (TerminateProcess_t)GetProcAddress(kernel32, "TerminateProcess");
    if (!g_orig_TerminateProcess) return false;
    BYTE* orig = (BYTE*)g_orig_TerminateProcess;
    int patchLen = 0;
    while (patchLen < 14) { patchLen += x64_insn_len(orig + patchLen); }
    int trampSize = patchLen + 14;
    BYTE* tramp = (BYTE*)VirtualAlloc(nullptr, trampSize, MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
    if (!tramp) return false;
    memcpy(tramp, orig, patchLen);
    tramp[patchLen] = 0xFF; tramp[patchLen + 1] = 0x25;
    *(DWORD*)(tramp + patchLen + 2) = 0;
    *(BYTE**)(tramp + patchLen + 6) = orig + patchLen;
    g_orig_TerminateProcess = (TerminateProcess_t)tramp;
    DWORD old;
    VirtualProtect(orig, 14, PAGE_EXECUTE_READWRITE, &old);
    orig[0] = 0xFF; orig[1] = 0x25;
    *(DWORD*)(orig + 2) = 0;
    *(BYTE**)(orig + 6) = (BYTE*)hooked_TerminateProcess;
    VirtualProtect(orig, 14, old, &old);
    g_terminateProcessHooked = true;
    fprintf(stderr, "[LOS] TerminateProcess hooked\n");
    return true;
}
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
    fprintf(stderr, "[LOS] jar-scan: cwd='%s', g_configDir='%s'\n", cwd, g_configDir.c_str());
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
            std::string className(nameChars, nameLen);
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
                break; 
            }
        } while (FindNextFileW(hFind, &fdw));
        fprintf(stderr, "[LOS] jar-scan:   searched %d jars in '%s'\n", jarCount, modsDir.c_str());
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
    fprintf(stderr, "[LOS] jar-scan done: totalCached=%d, succeeded=%d\n",
            totalCached, (int)g_jar_scan_succeeded);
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
    if (g_class_cache_ready && *newClassData == nullptr) {
        std::string className(name);
        if (className.find("com/lx/loveofszh/") == 0) {
            InterlockedIncrement(&g_losHookCalls);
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
    if (g_clh_active && g_clh_class && g_clh_method) {
        jint jsniLen = 0;
        unsigned char* jsniData = nullptr;
        if (call_jsni_classload_hook(jni, classBeingRedefined, loader, name,
                protectionDomain, classDataLen, classData, &jsniLen, &jsniData)) {
            *newClassData = jsniData;
            *newClassDataLen = jsniLen;
        }
    }
    if (g_instrGuardActive && std::strcmp(name, "sun/instrument/InstrumentationImpl") == 0) {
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
        if (g_class_cache_ready) {
            DeleteCriticalSection(&g_class_cache_lock);
        }
    }
    return TRUE;
}
extern "C" JNIEXPORT jint JNICALL Agent_OnLoad(JavaVM* vm, char* options, void* reserved) {
    fprintf(stderr, "[LOS] Agent_OnLoad start\n");
    g_jvm = vm;
    g_mainThreadId = GetCurrentThreadId();
    g_selfPid = GetCurrentProcessId();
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
    strip_tool_guard_env_vars();
    hook_createprocess();
    hook_exit_process();
    hook_terminate_process();
    protect_process_from_termination();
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
    }
    start_jvmti_watchdog();
    start_jsni_poller();
    fprintf(stderr, "[LOS] Agent_OnLoad done\n");
    return JNI_OK;
}
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    fprintf(stderr, "[LOS] JNI_OnLoad start\n");
    g_jvm = vm;
    if (g_mainThreadId == 0) g_mainThreadId = GetCurrentThreadId();
    if (g_selfPid == 0) g_selfPid = GetCurrentProcessId();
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
    strip_tool_guard_env_vars();
    hook_createprocess();
    hook_exit_process();
    hook_terminate_process();
    protect_process_from_termination();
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
    }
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
    start_jvmti_watchdog();
    start_jsni_poller();
    fprintf(stderr, "[LOS] JNI_OnLoad done\n");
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
    return result == JNI_OK;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeInitInstrumentationGuard(
    JNIEnv* env, jclass cls, jobjectArray trustedPackages)
{
    fprintf(stderr, "[LOS] nativeInitInstrumentationGuard start\n");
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
    g_instrGuardActive = true;
    jclass instrImplClass = env->FindClass("sun/instrument/InstrumentationImpl");
    if (instrImplClass) {
        fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: InstrumentationImpl found, attempting RetransformClasses\n");
        jvmtiError err = g_jvmti->RetransformClasses(1, &instrImplClass);
        fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: RetransformClasses err=%d, g_instrBytecodeInjected=%d\n",
                (int)err, (int)g_instrBytecodeInjected);
        if (err == JVMTI_ERROR_NONE && g_instrBytecodeInjected) {
            if (register_instr_guard_natives(env)) {
                anySuccess = true;
                fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: register_instr_guard_natives success\n");
            } else {
                fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: register_instr_guard_natives failed\n");
            }
        } else if (err != JVMTI_ERROR_NONE) {
            fprintf(stderr, "[LOS] nativeInitInstrumentationGuard: RetransformClasses failed, cannot inject bytecode\n");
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
    fprintf(stderr, "[LOS] nativeInitInstrumentationGuard done: %s\n", anySuccess ? "true" : "false");
    return anySuccess ? JNI_TRUE : JNI_FALSE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeRetryInstrNatives(
    JNIEnv* env, jclass cls)
{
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
    if (!g_getEnvHooked) return -1;
    if (!g_jvmtiVtableHooked) return -2;
    LONG jvmtiIntercepts = InterlockedCompareExchange(&g_jvmtiSetEventCallbacksInterceptCount, 0, 0);
    LONG getEnvPasses   = InterlockedCompareExchange(&g_getEnvPassCount, 0, 0);
    return (jint)((jvmtiIntercepts << 16) | (getEnvPasses & 0xFFFF));
}
extern "C" JNIEXPORT jint JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetCreateProcessBlockCount(
    JNIEnv* env, jclass cls)
{
    return (jint)InterlockedCompareExchange(&g_createProcessBlockCount, 0, 0);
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
static bool los_replace_class_by_jvmti_redefine(JNIEnv* env, jclass sourceClass, jbyteArray targetBytesArr) {
    if (!g_jvmti || !sourceClass || !targetBytesArr) return false;
    jsize targetCount = env->GetArrayLength(targetBytesArr);
    if (targetCount <= 0) return false;
    jbyte* targetBytes = env->GetByteArrayElements(targetBytesArr, nullptr);
    if (!targetBytes) return false;
    std::vector<unsigned char> newData((unsigned char*)targetBytes, (unsigned char*)targetBytes + targetCount);
    env->ReleaseByteArrayElements(targetBytesArr, targetBytes, JNI_ABORT);
    if (newData.size() < 10) return false;
    char* sourceSig = nullptr;
    g_jvmti->GetClassSignature(sourceClass, &sourceSig, nullptr);
    if (!sourceSig) return false;
    std::string sourceInternal = sourceSig;
    g_jvmti->Deallocate((unsigned char*)sourceSig);
    if (sourceInternal.size() >= 2 && sourceInternal.front() == 'L' && sourceInternal.back() == ';') {
        sourceInternal = sourceInternal.substr(1, sourceInternal.size() - 2);
    }
    if (newData.size() < 10) return false;
    u2 cpCount = (u2)((newData[8] << 8) | newData[9]);
    size_t cpOff = 10;
    for (int i = 1; i < cpCount; i++) {
        if (cpOff >= newData.size()) return false;
        u1 tag = newData[cpOff]; cpOff++;
        switch (tag) {
            case 1: { u2 l = (u2)((newData[cpOff] << 8) | newData[cpOff+1]); cpOff += 2 + l; break; }
            case 7: case 8: case 16: case 19: case 20: cpOff += 2; break;
            case 9: case 10: case 11: case 12: case 17: case 18: cpOff += 4; break;
            case 15: cpOff += 3; break;
            case 3: case 4: cpOff += 4; break;
            case 5: case 6: cpOff += 8; i++; break;
            default: break;
        }
    }
    if (cpOff + 4 >= newData.size()) return false;
    size_t thisClassOff = cpOff + 2;
    u2 thisClassIdx = (u2)((newData[thisClassOff] << 8) | newData[thisClassOff+1]);
    size_t cpStart = 10;
    size_t cpWalk = cpStart;
    for (int i = 1; i < thisClassIdx; i++) {
        if (cpWalk >= newData.size()) return false;
        u1 tag = newData[cpWalk]; cpWalk++;
        switch (tag) {
            case 1: { u2 l = (u2)((newData[cpWalk] << 8) | newData[cpWalk+1]); cpWalk += 2 + l; break; }
            case 7: case 8: case 16: case 19: case 20: cpWalk += 2; break;
            case 9: case 10: case 11: case 12: case 17: case 18: cpWalk += 4; break;
            case 15: cpWalk += 3; break;
            case 3: case 4: cpWalk += 4; break;
            case 5: case 6: cpWalk += 8; i++; break;
            default: break;
        }
    }
    if (cpWalk + 3 >= newData.size()) return false;
    if (newData[cpWalk] != 7) return false;
    u2 nameIdx = (u2)((newData[cpWalk+1] << 8) | newData[cpWalk+2]);
    cpWalk = cpStart;
    for (int i = 1; i < nameIdx; i++) {
        if (cpWalk >= newData.size()) return false;
        u1 tag = newData[cpWalk]; cpWalk++;
        switch (tag) {
            case 1: { u2 l = (u2)((newData[cpWalk] << 8) | newData[cpWalk+1]); cpWalk += 2 + l; break; }
            case 7: case 8: case 16: case 19: case 20: cpWalk += 2; break;
            case 9: case 10: case 11: case 12: case 17: case 18: cpWalk += 4; break;
            case 15: cpWalk += 3; break;
            case 3: case 4: cpWalk += 4; break;
            case 5: case 6: cpWalk += 8; i++; break;
            default: break;
        }
    }
    if (cpWalk + 2 >= newData.size()) return false;
    if (newData[cpWalk] != 1) return false;
    u2 nameLen = (u2)((newData[cpWalk+1] << 8) | newData[cpWalk+2]);
    if (nameLen != sourceInternal.size()) return false;
    if (cpWalk + 3 + nameLen > newData.size()) return false;
    std::memcpy(&newData[cpWalk + 3], sourceInternal.data(), nameLen);
    jvmtiClassDefinition def;
    def.klass = sourceClass;
    def.class_byte_count = newData.size();
    def.class_bytes = (const unsigned char*)newData.data();
    jvmtiError err = g_jvmti->RedefineClasses(1, &def);
    return err == JVMTI_ERROR_NONE;
}
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_TransformService_nativeReplaceClassByMethods(
    JNIEnv* env, jclass cls, jobject obj, jclass target, jbyteArray targetBytes)
{
    if (!env || !obj || !target || !targetBytes) return;
    jclass sourceClass = env->GetObjectClass(obj);
    if (!sourceClass) return;
    bool ok = los_replace_class_by_jvmti_redefine(env, sourceClass, targetBytes);
    if (!ok) {
        fprintf(stderr, "[LOS] nativeReplaceClassByMethods: redefine failed\n");
    }
    env->DeleteLocalRef(sourceClass);
}
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_TransformService_nativeReplaceClassByMethodEntry(
    JNIEnv* env, jclass cls, jobject obj, jclass target, jbyteArray targetBytes)
{
    if (!env || !obj || !target || !targetBytes) return;
    jclass sourceClass = env->GetObjectClass(obj);
    if (!sourceClass) return;
    bool ok = los_replace_class_by_jvmti_redefine(env, sourceClass, targetBytes);
    if (!ok) {
        fprintf(stderr, "[LOS] nativeReplaceClassByMethodEntry: redefine failed\n");
    }
    env->DeleteLocalRef(sourceClass);
}
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_TransformService_nativeReplaceClassByJniHook(
    JNIEnv* env, jclass cls, jobject obj, jclass target, jbyteArray targetBytes)
{
    if (!env || !obj || !target || !targetBytes) return;
    jclass sourceClass = env->GetObjectClass(obj);
    if (!sourceClass) return;
    env->UnregisterNatives(sourceClass);
    bool ok = los_replace_class_by_jvmti_redefine(env, sourceClass, targetBytes);
    if (!ok) {
        fprintf(stderr, "[LOS] nativeReplaceClassByJniHook: fallback redefine failed\n");
    }
    env->DeleteLocalRef(sourceClass);
}
extern "C" JNIEXPORT void JNICALL Java_com_lx_loveofszh_service_TransformService_nativeReplaceClassByITable(
    JNIEnv* env, jclass cls, jobject obj, jclass target, jbyteArray targetBytes)
{
    if (!env || !obj || !target || !targetBytes) return;
    jclass sourceClass = env->GetObjectClass(obj);
    if (!sourceClass) return;
    bool ok = los_replace_class_by_jvmti_redefine(env, sourceClass, targetBytes);
    if (!ok) {
        fprintf(stderr, "[LOS] nativeReplaceClassByITable: redefine failed\n");
    }
    env->DeleteLocalRef(sourceClass);
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_lx_loveofszh_service_TransformService_nativeInvokeLauncherTransform(
    JNIEnv* env, jclass cls, jobject classNode, jstring internalName)
{
    if (!env || !classNode || !internalName) return JNI_FALSE;
    jclass classClass = env->FindClass("java/lang/Class");
    if (!classClass || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jmethodID forName = env->GetStaticMethodID(classClass, "forName", "(Ljava/lang/String;)Ljava/lang/Class;");
    if (!forName || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jstring launcherClassName = env->NewStringUTF("cpw.mods.modlauncher.Launcher");
    jclass launcherClass = (jclass)env->CallStaticObjectMethod(classClass, forName, launcherClassName);
    env->DeleteLocalRef(launcherClassName);
    if (!launcherClass || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jmethodID getDeclaredField = env->GetMethodID(classClass, "getDeclaredField", "(Ljava/lang/String;)Ljava/lang/reflect/Field;");
    if (!getDeclaredField || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jstring instFieldName = env->NewStringUTF("INSTANCE");
    jobject instField = env->CallObjectMethod(launcherClass, getDeclaredField, instFieldName);
    env->DeleteLocalRef(instFieldName);
    if (!instField || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jclass fieldClass = env->FindClass("java/lang/reflect/Field");
    jmethodID setAccessible = env->GetMethodID(fieldClass, "setAccessible", "(Z)V");
    env->CallVoidMethod(instField, setAccessible, JNI_TRUE);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return JNI_FALSE; }
    jmethodID fieldGet = env->GetMethodID(fieldClass, "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
    jobject launcher = env->CallObjectMethod(instField, fieldGet, nullptr);
    if (!launcher || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jmethodID getMethod = env->GetMethodID(classClass, "getMethod", "(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;");
    if (!getMethod || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jstring getTransformStoreName = env->NewStringUTF("getTransformStore");
    jobject getTransformStoreMethod = env->CallObjectMethod(launcher, getMethod, getTransformStoreName, nullptr);
    env->DeleteLocalRef(getTransformStoreName);
    if (!getTransformStoreMethod || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jclass methodClass = env->FindClass("java/lang/reflect/Method");
    jmethodID methodInvoke = env->GetMethodID(methodClass, "invoke", "(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;");
    jclass objectClass = env->FindClass("java/lang/Object");
    jobjectArray emptyInvokeArgs = env->NewObjectArray(0, objectClass, nullptr);
    jobject transformStore = env->CallObjectMethod(getTransformStoreMethod, methodInvoke, launcher, emptyInvokeArgs);
    env->DeleteLocalRef(emptyInvokeArgs);
    if (!transformStore || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jclass typeClass = env->FindClass("org/objectweb/asm/Type");
    if (!typeClass || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jmethodID getObjectType = env->GetStaticMethodID(typeClass, "getObjectType", "(Ljava/lang/String;)Lorg/objectweb/asm/Type;");
    if (!getObjectType || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jobject classType = env->CallStaticObjectMethod(typeClass, getObjectType, internalName);
    if (!classType || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jclass classNodeClass = env->FindClass("org/objectweb/asm/tree/ClassNode");
    if (!classNodeClass || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jobjectArray transformParamTypes = env->NewObjectArray(2, classClass, nullptr);
    env->SetObjectArrayElement(transformParamTypes, 0, classNodeClass);
    env->SetObjectArrayElement(transformParamTypes, 1, typeClass);
    jstring transformName = env->NewStringUTF("transform");
    jobject transformMethod = env->CallObjectMethod(transformStore, getMethod, transformName, transformParamTypes);
    env->DeleteLocalRef(transformName);
    env->DeleteLocalRef(transformParamTypes);
    if (!transformMethod || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return JNI_FALSE; }
    jobjectArray transformInvokeArgs = env->NewObjectArray(2, objectClass, nullptr);
    env->SetObjectArrayElement(transformInvokeArgs, 0, classNode);
    env->SetObjectArrayElement(transformInvokeArgs, 1, classType);
    env->CallObjectMethod(transformMethod, methodInvoke, transformStore, transformInvokeArgs);
    env->DeleteLocalRef(transformInvokeArgs);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return JNI_FALSE; }
    return JNI_TRUE;
}
extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetDeclaredMethod(
    JNIEnv* env, jclass cls, jclass targetClass, jstring methodName, jobjectArray paramTypes)
{
    if (!env || !targetClass || !methodName) return nullptr;
    jclass classClass = env->FindClass("java/lang/Class");
    if (!classClass || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jmethodID getDeclaredMethod = env->GetMethodID(classClass, "getDeclaredMethod", "(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;");
    if (!getDeclaredMethod || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jobject method = env->CallObjectMethod(targetClass, getDeclaredMethod, methodName, paramTypes);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    jclass methodClass = env->FindClass("java/lang/reflect/Method");
    jmethodID setAccessible = env->GetMethodID(methodClass, "setAccessible", "(Z)V");
    env->CallVoidMethod(method, setAccessible, JNI_TRUE);
    if (env->ExceptionCheck()) { env->ExceptionClear(); }
    return method;
}
extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_TransformService_nativeInvokeMethod(
    JNIEnv* env, jclass cls, jobject method, jobject receiver, jobjectArray args)
{
    if (!env || !method) return nullptr;
    jclass methodClass = env->FindClass("java/lang/reflect/Method");
    if (!methodClass || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jmethodID invoke = env->GetMethodID(methodClass, "invoke", "(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;");
    if (!invoke || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jobject result = env->CallObjectMethod(method, invoke, receiver, args);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    return result;
}
extern "C" JNIEXPORT jobject JNICALL Java_com_lx_loveofszh_service_TransformService_nativeGetTrustedLookup(
    JNIEnv* env, jclass cls)
{
    if (!env) return nullptr;
    jclass lookupClass = env->FindClass("java/lang/invoke/MethodHandles$Lookup");
    if (!lookupClass || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jclass classClass = env->FindClass("java/lang/Class");
    if (!classClass || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jmethodID getDeclaredField = env->GetMethodID(classClass, "getDeclaredField", "(Ljava/lang/String;)Ljava/lang/reflect/Field;");
    if (!getDeclaredField || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jstring fieldName = env->NewStringUTF("IMPL_LOOKUP");
    jobject implLookupField = env->CallObjectMethod(lookupClass, getDeclaredField, fieldName);
    env->DeleteLocalRef(fieldName);
    if (!implLookupField || env->ExceptionCheck()) { if (env->ExceptionCheck()) env->ExceptionClear(); return nullptr; }
    jclass fieldClass = env->FindClass("java/lang/reflect/Field");
    jmethodID setAccessible = env->GetMethodID(fieldClass, "setAccessible", "(Z)V");
    env->CallVoidMethod(implLookupField, setAccessible, JNI_TRUE);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    jmethodID fieldGet = env->GetMethodID(fieldClass, "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
    jobject implLookup = env->CallObjectMethod(implLookupField, fieldGet, nullptr);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    return implLookup;
}
