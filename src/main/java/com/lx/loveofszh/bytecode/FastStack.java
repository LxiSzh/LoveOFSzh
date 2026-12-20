package com.lx.loveofszh.bytecode;

import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.LosBlacklist;

import java.util.Set;
import java.util.function.Predicate;


public final class FastStack {

    public static final StackWalker WALKER =
            StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE));

    private FastStack() {
    }


    public static Class<?> directCaller() {
        try {
            return WALKER.getCallerClass();
        } catch (Throwable t) {
            return null;
        }
    }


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


    public static boolean isJdkInternal(Class<?> c) {
        String n = c.getName();
        return n.startsWith("java.") || n.startsWith("javax.") || n.startsWith("jdk.")
                || n.startsWith("sun.") || n.startsWith("com.sun.");
    }


    public static final String GUARD_KEY_PREFIX = "los.anti.fn.";


    public static java.util.function.Function<Object, Object> newGuard(int skipFrames, String blockMessage) {
        return newGuard(skipFrames, blockMessage, false, true);
    }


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


                    System.out.println("[LOS] " + blockMessage + ": " + cn);
                    return blockMessage;
                }
            }
            return markPass(cache, now, null);
        };
    }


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


    public static java.util.function.Function<Object, Object> newKlassWriteGuard(int skipFrames) {
        return ignored -> {
            try {
                Class<?> business = firstCaller(skipFrames, 48, c -> !isJdkInternal(c));
                if (business == null) return null;
                String cn = business.getName();
                for (String p : EnemyList.WHITELIST_PREFIXES) {
                    if (cn.startsWith(p)) {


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


    public static void registerGuard(String logTag, int skipFrames, java.util.function.Function<Object, Object> fn) {
        try {
            System.getProperties().put(GUARD_KEY_PREFIX + logTag, fn);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("FastStack.registerGuard", ignored);
        }
    }

    private static <T> T markPass(ThreadLocal<long[]> cache, long now, T result) {
        if (cache == null) return result;
        long[] stamp = cache.get();
        if (stamp == null) {
            stamp = new long[1];
            cache.set(stamp);
        }
        stamp[0] = now;
        return result;
    }
}
