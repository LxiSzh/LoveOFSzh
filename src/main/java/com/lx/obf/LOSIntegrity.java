package com.lx.obf;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/**
 * LOS 反篡改 / 完整性校验运行时支持类。
 *
 * 由构建 task（build.gradle 的 signJarInPlace，挂在 reobfJar 之后）写入
 * META-INF/los_obf/signature.sig，每行格式：<class资源路径>|<SHA-256 hex>
 * （基于 jar 里那份最终字节，即本类 getResourceAsStream 读到的同一份）。
 * 本类在 mod 入口挂载，读取签名并对同名 .class 资源做 SHA-256 比对，
 * 检测到被篡改/二次打包时通过 CP 日志暴露（不改写 class 自身，避免自指）。
 *
 * 加强：多点校验 —— verify() 可被多次调用（不同生命周期点），维护累计篡改计数，
 * 篡改越多惩罚逐级加重（日志 → 延迟阻塞 → 随机延迟），干扰自动化分析/一键破解脚本。
 *
 * 注意：类名与 xorWithKeystream 的算法同时被 native（DEC_SEED）与构建侧引用，
 * 三处必须逐字节一致，改任何一处都要同时改另外两处。
 */
public final class LOSIntegrity {

    private static final String SIG_PATH = "META-INF/los_obf/signature.sig";

    private LOSIntegrity() {}

    /** 累计篡改计数（跨多次校验持续累积，驱动渐进惩罚） */
    private static volatile int tamperCount = 0;

    /**
     * 执行完整性校验并打印结果。返回被篡改的类数量（0 = 通过）。
     * 签名文件缺失时不视为失败（可能未启用该特性），仅提示。
     * 篡改时触发渐进惩罚：见 escalateOnTamper()。
     */
    public static int verify() {
        Map<String, String> expected = loadSignature();
        if (expected == null) {
            System.out.println("[LOSIntegrity] signature.sig not found, integrity check skipped");
            return 0;
        }
        int total = expected.size();
        int ok = 0;
        int fail = 0;
        ClassLoader cl = LOSIntegrity.class.getClassLoader();
        for (Map.Entry<String, String> e : expected.entrySet()) {
            String path = e.getKey();
            String want = e.getValue();
            try (InputStream in = cl.getResourceAsStream(path)) {
                if (in == null) {
                    System.out.println("[LOSIntegrity] MISSING " + path);
                    fail++;
                    continue;
                }
                String got = sha256Hex(readAll(in));
                if (got.equals(want)) {
                    ok++;
                } else {
                    System.out.println("[LOSIntegrity] TAMPERED " + path);
                    fail++;
                }
            } catch (Throwable t) {
                System.out.println("[LOSIntegrity] ERROR " + path + ": " + t);
                fail++;
            }
        }
        System.out.println("[LOSIntegrity] verified " + ok + "/" + total + " classes"
                + (fail == 0 ? " OK" : ", TAMPERED=" + fail));
        if (fail > 0) escalation(fail);
        return fail;
    }

    /**
     * 渐进惩罚：篡改越多次，干扰越强。
     *   第1次：仅日志；
     *   第2次起：按 (tamperCount * 300ms) 随机延迟阻塞，打断自动化一键流程；
     *   多次：延迟进一步放大并随机化，破坏时间制分析。
     */
    private static void escalation(int newly) {
        tamperCount += newly;
        if (tamperCount < 3) {
            // 首次篡改：仅记录，静默观察
            return;
        }
        long base = 300L * tamperCount;
        long jitter = (long) (Math.random() * base);
        long sleep = base + jitter;
        System.out.println("[LOSIntegrity] tamper escalation -> sleep " + sleep + "ms");
        try {
            Thread.sleep(sleep);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** 与 native DEC_SEED / build.gradle losSigSeed 一致（16 字节） */
    private static final byte[] SEED = {
            0x4C, 0x4F, 0x53, 0x5F, 0x4B, 0x4C, 0x41, 0x53,
            0x53, 0x5F, 0x47, 0x45, 0x31, 0x37, 0x2A, 0x7E
    };

    /** SHA-256(SEED || name || be32(blockIdx)) 密钥流 XOR（与 native / build.gradle 一致） */
    static byte[] xorWithKeystream(byte[] data, String name) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[data.length];
            int blocks = (data.length + 31) / 32;
            for (int b = 0; b < blocks; b++) {
                md.reset();
                md.update(SEED);
                md.update(nameBytes);
                md.update((byte) (b >>> 24));
                md.update((byte) (b >>> 16));
                md.update((byte) (b >>> 8));
                md.update((byte) b);
                byte[] ks = md.digest();
                int base = b * 32;
                for (int i = 0; i < 32 && base + i < data.length; i++) {
                    out[base + i] = (byte) (data[base + i] ^ ks[i]);
                }
            }
            return out;
        } catch (Throwable t) {
            return data; // 解密失败按密文处理 → 校验不通过，走篡改告警
        }
    }

    private static Map<String, String> loadSignature() {
        ClassLoader cl = LOSIntegrity.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream(SIG_PATH)) {
            if (in == null) return null;
            byte[] data = readAll(in);
            // signature.sig 由 LOSPostObf 用同一密钥流加密存储（防类名清单泄露）
            data = xorWithKeystream(data, SIG_PATH);
            String text = new String(data, StandardCharsets.UTF_8);
            Map<String, String> map = new HashMap<>();
            for (String line : text.split("\n")) {
                if (line.isEmpty()) continue;
                int idx = line.indexOf('|');
                if (idx < 0) continue;
                map.put(line.substring(0, idx), line.substring(idx + 1).trim());
            }
            return map;
        } catch (Throwable t) {
            System.out.println("[LOSIntegrity] failed to load signature: " + t);
            return null;
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        return sb.toString();
    }
}