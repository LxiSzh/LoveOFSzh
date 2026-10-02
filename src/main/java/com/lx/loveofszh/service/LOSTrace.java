package com.lx.loveofszh.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 空吞 catch 的可见性出口。
 *
 * <p>全仓有 549 处 {@code catch (Throwable ignored)}，其中 535 处 body 为空：失败照样发生，
 * 但线上一点痕迹都没有。这些 catch 本身不能删——启动与防御的规矩就是"哪步炸了放弃哪步、
 * 绝不把游戏一起带崩"。本类给它们一个出口：
 *
 * <ul>
 *   <li>{@code verbose-log=false}（默认）：只做一次 static boolean 判断，零输出、零行为变化；</li>
 *   <li>{@code verbose-log=true}：每个位置最多播报 20 次（超出只累计次数不再打印）——热路径
 *       每秒抛异常的地方很多，不限量会把控制台刷死、反而看不见真正的报错；</li>
 *   <li>只打 {@code toString}（异常类名 + message）不打栈：栈由 {@code Loveofszh.step}
 *       那类一次性失败负责播报，这里要的是"这里在吞东西"的密度信号。</li>
 * </ul>
 *
 * <p>刻意放在 service 包且只引 {@code java.*}：调用方横跨 SERVICE 层（IWP/TransformService/
 * ServiceGuard）与 MOD 层（EntityUtil/LOSCore…），MOD 层能看见这里，反过来不行。
 */
public final class LOSTrace {

    private static final boolean VERBOSE = LOSConfig.bootAndGet("verbose-log");

    /** 播报上限：每个位置前 20 次，之后只累计。 */
    private static final long REPORT_CAP = 20L;

    private static final ConcurrentHashMap<String, AtomicLong> HITS = new ConcurrentHashMap<>();

    private LOSTrace() {
    }

    /** 全仓统一的 stdout 诊断出口（IWP/ServiceGuard/Helper 里各自还有一份，待并）。 */
    public static void log(String msg) {
        System.out.println("[LOS] " + msg);
    }

    public static void log(String msg, Throwable t) {
        System.out.println("[LOS] " + msg);
        t.printStackTrace(System.out);
    }

    /**
     * 记录一次被空掉的失败。
     *
     * @param where 位置标识，约定写 {@code 类名.方法名}
     * @param t     被吞掉的异常
     */
    public static void swallowed(String where, Throwable t) {
        if (!VERBOSE) return;
        AtomicLong counter = HITS.computeIfAbsent(where, k -> new AtomicLong());
        long n = counter.incrementAndGet();
        if (n <= REPORT_CAP) {
            System.out.println("[LOS] swallowed @ " + where + " (#" + n + "): " + t);
        }
    }
}
