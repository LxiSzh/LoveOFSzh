package com.lx.loveofszh.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;


public final class LOSTrace {

    private static final boolean VERBOSE = LOSConfig.bootAndGet("verbose-log");


    private static final long REPORT_CAP = 20L;

    private static final ConcurrentHashMap<String, AtomicLong> HITS = new ConcurrentHashMap<>();

    private LOSTrace() {
    }


    public static void log(String msg) {
        System.out.println("[LOS] " + msg);
    }

    public static void log(String msg, Throwable t) {
        System.out.println("[LOS] " + msg);
        t.printStackTrace(System.out);
    }


    public static void swallowed(String where, Throwable t) {
        if (!VERBOSE) return;
        AtomicLong counter = HITS.computeIfAbsent(where, k -> new AtomicLong());
        long n = counter.incrementAndGet();
        if (n <= REPORT_CAP) {
            System.out.println("[LOS] swallowed @ " + where + " (#" + n + "): " + t);
        }
    }
}
