package com.lx.loveofszh.bytecode;

import com.lx.loveofszh.service.LosBlacklist;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;

import java.util.Set;
import java.util.function.Predicate;
import com.lx.loveofszh.service.LOSTrace;

/**
 * 全项目唯一的高速调用栈获取入口（自实现）。
 * 基于 StackWalker 惰性遍历 + 提前终止，亚微秒级；
 * 热路径一律禁止 Thread.getStackTrace()/new Throwable()（全量数组物化，百微秒级，
 * 曾把 Unsafe.getInt 热路径的模型烘焙拖到 0 FPS）。
 * <p>
 * firstCaller 的 skip 相对【调用 firstCaller 的方法】：内部已跳过 firstCaller 自身帧，
 * skip=1 即"从调用方方法的上一帧开始"。lambda/indy 派发帧是隐藏类帧，
 * StackWalker 默认不计入流，因此注入场景 skip=1 恰好跳过注入方法本身。
 */
public final class FastStack {

    public static final StackWalker WALKER =
            StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE));

    private FastStack() {
    }

    /**
     * 直接调用方（等价旧 st[2] 语义）。
     * getCallerClass 会跳过 directCaller 自身，返回"调用 directCaller 的方法的调用者"。
     * 注意：在 @CallerSensitive 方法内调用会抛 UnsupportedOperationException——
     * 该场景走注入的 Function 通道（newGuard），不在 JDK 帧内直接取栈。
     */
    public static Class<?> directCaller() {
        try {
            return WALKER.getCallerClass();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 惰性遍历：从调用 firstCaller 的方法的第 skip 个上游帧起、最多 maxFrames 内，
     * 返回第一个满足条件的调用方 Class；找不到/异常返回 null。
     */
    public static Class<?> firstCaller(int skip, int maxFrames, Predicate<Class<?>> match) {
        try {
            return WALKER.walk(s -> s.skip(skip + 1L).limit(maxFrames)
                    .map(StackWalker.StackFrame::getDeclaringClass)
                    .filter(match)
                    .findFirst().orElse(null));
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * JDK 内部帧判定（首业务帧扫描时跳过）。
     */
    public static boolean isJdkInternal(Class<?> c) {
        String n = c.getName();
        return n.startsWith("java.") || n.startsWith("javax.") || n.startsWith("jdk.")
                || n.startsWith("sun.") || n.startsWith("com.sun.");
    }

    // ==================== 注入守卫（Function 通道） ====================
    //
    // 注入到 JDK 类（Field/Method/MemberName$Factory/Unsafe/ProcessBuilder）的字节码
    // 只有一小段，仅引用 java.base、schema 零变化：
    //   Function f = (Function) System.getProperties().get(KEY);
    //   if (f == null) goto allow;
    //   Object r = f.apply(null);
    //   if (r != null) throw new SecurityException((String) r);
    //
    // Function 实例由 newGuard 创建、注入成功后经 registerGuard 放入系统属性表。
    // 接口方法派发到我们类加载器的 lambda（与 Thread.run 派发应用代码同一机制），
    // 栈遍历/门控/缓存全部在 lambda 里以 StackWalker 惰性方式完成。

    /**
     * 注入守卫的系统属性键前缀（后接 logTag，如 "amh"/"anti-reflect"/"resdec"）。
     */
    public static final String GUARD_KEY_PREFIX = "los.anti.fn.";

    /**
     * 创建首业务帧守卫：跳过 JDK 内部帧后只看第一个业务帧——
     * 白名单放行 / 黑名单（ENEMY_PREFIXES）拦截，返回 null=放行 / String=拦截消息。
     * AMH 门控（游戏加载完成前零开销放行）与每线程 5ms 放行缓存都在这里，
     * 每个注入目标独立缓存，拦截路径清缓存（敌方 catch 重试仍逐次完整检查）。
     *
     * @param skipFrames 注入点固定传 1（跳过 firstCaller 自身帧 + 注入方法帧，
     *                   lambda/apply 派发帧为隐藏帧不计入流）
     */
    public static java.util.function.Function<Object, Object> newGuard(int skipFrames, String blockMessage) {
        return newGuard(skipFrames, blockMessage, false, true);
    }

    /**
     * 带开关版首业务帧守卫。
     *
     * @param activeBeforeAmhReady true = 启动期即生效（无 AMH 门控）。
     *        AMH 门控的本意是启动期零开销、避免启动期误杀，适用于"威胁在游戏加载完成后才出现"的防线
     *        （Anti-Reflect/Unsafe/Exec 拦的是运行期反射与内存写）。
     *        ASM 守卫这类【威胁窗口就在启动期】的防线必须传 true——敌方改类全发生在
     *        游戏加载完成之前，等 setAmhReady() 再拦就全晚了。
     * @param usePassCache true = 命中放行后 5ms 内本线程免检（热路径优化）；
     *        false = 每次都走栈。启动期 ASM 调用密集，5ms 免检窗口等于给敌方留口子。
     */
    public static java.util.function.Function<Object, Object> newGuard(int skipFrames, String blockMessage,
                                                                       boolean activeBeforeAmhReady,
                                                                       boolean usePassCache) {
        ThreadLocal<long[]> cache = usePassCache ? new ThreadLocal<>() : null;
        return ignored -> {
            if (!activeBeforeAmhReady && !"true".equals(System.getProperty(LOSCore.AMH_READY_PROP))) return null;
            long[] stamp = cache == null ? null : cache.get();
            long now = System.nanoTime();
            if (stamp != null && now - stamp[0] < 5_000_000L) return null;
            Class<?> business = firstCaller(skipFrames, 48, c -> !isJdkInternal(c));
            if (business == null) return markPass(cache, now, null);
            String cn = business.getName();
            for (String p : EnemyList.WHITELIST_PREFIXES) {
                if (cn.startsWith(p)) return markPass(cache, now, null);
            }
            for (String p : EnemyList.ENEMY_PREFIXES) {
                if (cn.startsWith(p)) {
                    if (stamp != null) stamp[0] = Long.MIN_VALUE;
                    // 拦截即打印（拦截是稀疏事件，正常游戏永不触发）；
                    // 异常照常抛给注入点，敌方自己 catch 后静默失败
                    System.out.println("[LOS] " + blockMessage + ": " + cn);
                    return blockMessage;
                }
            }
            return markPass(cache, now, null);
        };
    }

    /**
     * 资源解密守卫（TransformService 注入 ClassLoader.getResourceAsStream 用）：
     * 判断直接调用方是否在白名单内，返回 Boolean.TRUE=放行解密 / FALSE=落回原始逻辑。
     *
     * @param skipFrames 注入点固定传 1
     */
    public static java.util.function.Function<Object, Object> newAllowGuard(int skipFrames, String[] allowPrefixes) {
        return ignored -> {
            try {
                Class<?> caller = firstCaller(skipFrames, 1, c -> true);
                if (caller == null) return Boolean.FALSE;
                String n = caller.getName();
                for (String p : allowPrefixes) {
                    if (n.startsWith(p)) return Boolean.TRUE;
                }
                return Boolean.FALSE;
            } catch (Throwable t) {
                return Boolean.FALSE;
            }
        };
    }

    /**
     * 静默拒绝守卫（InstrumentationImpl.addTransformer 注入用）：
     * 首业务帧命中统一黑名单 → Boolean.TRUE（注入点静默 return 拒绝注册）；否则 FALSE。
     *
     * @param skipFrames 注入点固定传 1
     */
    public static java.util.function.Function<Object, Object> newDenyReturnGuard(int skipFrames) {
        return ignored -> {
            try {
                Class<?> business = firstCaller(skipFrames, 48, c -> !isJdkInternal(c));
                if (business == null) return Boolean.FALSE;
                if (LosBlacklist.isBlacklisted(business.getName())) {
                    System.out.println("[LOS] AntiInstrumentation: denied addTransformer by "
                            + business.getName());
                    return Boolean.TRUE;
                }
                return Boolean.FALSE;
            } catch (Throwable t) {
                return Boolean.FALSE;
            }
        };
    }

    /**
     * klass 写守卫（sun.misc.Unsafe 的 put/CAS 系注入用）：
     * 注入点已先用字节码把触发条件收窄到 offset==8/12（klass 字段位置），
     * 这里只做归属判断——首个业务帧不在白名单即拦截。不依赖 ENEMY_PREFIXES，
     * 敌方换包名/新 mod 也能拦；白名单外的合法 sun.misc.Unsafe offset-8 写
     * （业务代码几乎不存在，JDK 内部走 jdk.internal.misc 不经过包装）会被误拦，
     * 若出现再补白名单。无放行缓存：klass 写是稀疏事件，宁可每次走栈。
     *
     * @param skipFrames 注入点固定传 1
     */
    public static java.util.function.Function<Object, Object> newKlassWriteGuard(int skipFrames) {
        return ignored -> {
            try {
                Class<?> business = firstCaller(skipFrames, 48, c -> !isJdkInternal(c));
                if (business == null) return null;
                String cn = business.getName();
                for (String p : EnemyList.WHITELIST_PREFIXES) {
                    if (cn.startsWith(p)) {
                        // 诊断：klass 偏移写是稀疏事件（LOS 自身 replaceClass / 敌方攻击），
                        // 放行也打一条——用于区分"敌方写没走这层"和"走了但被放行"。
                        System.out.println("[LOS] klass-offset write allowed: " + cn);
                        return null;
                    }
                }
                String msg = "blocked by LOS AntiUnsafe (klass-offset write)";
                System.out.println("[LOS] " + msg + ": " + cn);
                return msg;
            } catch (Throwable t) {
                return null;
            }
        };
    }

    /**
     * 注入守卫注册：注入重定义成功后调用（幂等覆盖）。
     */
    public static void registerGuard(String logTag, int skipFrames, java.util.function.Function<Object, Object> fn) {
        try {
            System.getProperties().put(GUARD_KEY_PREFIX + logTag, fn);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("FastStack.registerGuard", ignored);
        }
    }

    private static <T> T markPass(ThreadLocal<long[]> cache, long now, T result) {
        if (cache == null) return result; // 无放行缓存模式：每次都真查，无需记录
        long[] stamp = cache.get();
        if (stamp == null) {
            stamp = new long[1];
            cache.set(stamp);
        }
        stamp[0] = now;
        return result;
    }
}
