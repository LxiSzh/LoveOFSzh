package com.lx.obf;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;


public final class LOSIntegrity {

    private static final String SIG_PATH = "META-INF/los_obf/signature.sig";

    private LOSIntegrity() {
    }


    private static volatile int tamperCount = 0;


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


    private static void escalation(int newly) {
        tamperCount += newly;
        if (tamperCount < 3) {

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


    private static final byte[] SEED = {
            0x4C, 0x4F, 0x53, 0x5F, 0x4B, 0x4C, 0x41, 0x53,
            0x53, 0x5F, 0x47, 0x45, 0x31, 0x37, 0x2A, 0x7E
    };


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
            return data;
        }
    }

    private static Map<String, String> loadSignature() {
        ClassLoader cl = LOSIntegrity.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream(SIG_PATH)) {
            if (in == null) return null;
            byte[] data = readAll(in);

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