package com.lx.loveofszh.service;

import cpw.mods.modlauncher.api.NamedPath;
import com.lx.loveofszh.bytecode.Helper;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * jar 级黑名单：扫描 mods/ 与启动列表里的 jar，产出「敌方类名集合 + 敌方包前缀」，
 * 供三个 Anti / ASM 守卫 / 类加载守卫 / service 剥离统一消费。
 *
 * <p>自 {@link LOSEarlyWindowProvider} 整族搬入（未改逻辑）：豁免表、扫描、判定、
 * META-INF 内容嗅探与 services 读取。黑名单功能不得再在别处硬编码敌方条目——一律消费本类。
 */
public final class LosBlacklist {

    private LosBlacklist() {
    }

    /**
     * 全局唯一【豁免名单】——命中任一前缀的类不进黑名单；其余一切包名由
     * jar 扫描动态生成黑名单（scanBlacklist → BLACKLIST_* / HOSTILE_JAR_PATHS）。
     * 所有需要黑名单的功能（三个 Anti / ASM 守卫 / 类加载守卫 / service 剥离 / 剪枝）
     * 一律消费扫描结果，不得自行硬编码敌方条目。
     * SuperSteve（plz.lizi.supersteve.**）友方豁免；EOP 框架本体（plz.lizi.endofplz.**）不豁免。
     */
    public static final List<String> EXEMPT_PACKAGES = List.of(
            // LOS 自身（必须精确：宽前缀 com.lx. 会把敌方伪装包 com.lx.endoflx.** 一并豁免，
            // 导致其 klass 替换攻击既进不了黑名单、又过 Anti 白名单）
            "com.lx.loveofszh.", "com.lx.obf.",
            // 运行时核心
            "cpw.mods.", "net.minecraftforge.", "org.spongepowered.asm.",
            "org.objectweb.asm.", "net.minecraft.", "com.mojang.",
            // JDK
            "java.", "javax.", "jdk.", "sun.", "com.sun.",
            // 常见通用库
            "it.unimi.dsi.", "io.netty.", "com.google.", "org.luaj.",
            "org.joml.", "org.lwjgl.", "imgui.", "org.apache.",
            "org.slf4j.", "com.ibm.", "org.eclipse.", "org.jetbrains.",
            // SuperSteve (SS) —— 友方
            "plz.lizi.supersteve."
    );            // LOS 自身（必须精确：宽前缀 com.lx. 会把敌方伪装包 com.lx.endoflx.** 一并豁免，

    public static final Pattern COREMOD_KEY_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*:");


    public static volatile Set<String> HOSTILE_SERVICE_CLASSES = new HashSet<>();

    public static volatile Map<String, Path> HOSTILE_JAR_PATHS = new HashMap<>();

    /**
     * 统一黑名单：非豁免 jar 内的全部类名（点分精确名）。所有黑名单消费方共用。
     */
    public static volatile Set<String> BLACKLIST_CLASS_NAMES = new HashSet<>();

    /**
     * 统一黑名单：非豁免 jar 推导出的包前缀（点分、含尾点；与豁免名单碰撞时跳过该前缀）。
     * 三个 Anti（首业务帧检查）与 ASM 守卫（调用栈检查）共用。

    /**
     * 统一黑名单：非豁免 jar 推导出的包前缀（点分、含尾点；与豁免名单碰撞时跳过该前缀）。
     * 三个 Anti（首业务帧检查）与 ASM 守卫（调用栈检查）共用。
     */
    public static volatile String[] BLACKLIST_PREFIXES = new String[0];

    /**
     * 统一黑名单判定入口：精确类名或包前缀命中即黑名单。
     */
    public static boolean isBlacklisted(String dottedClassName) {
        if (dottedClassName == null) return false;
        if (BLACKLIST_CLASS_NAMES.contains(dottedClassName)) return true;
        for (String prefix : BLACKLIST_PREFIXES) {
            if (dottedClassName.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * 统一 jar 扫描（无条件执行，clean-service 仅控制破坏性动作）：
     * 以 EXEMPT_PACKAGES 为唯一豁免——含非豁免类的 jar 整体进入黑名单，产出三份结果：
     * - HOSTILE_JAR_PATHS（jar 级，供剪枝/剥离等既有消费方）
     * - HOSTILE_SERVICE_CLASSES（jar 内 service/coremods/agent 声明的类，内部名 '/' 形式）
     * - BLACKLIST_CLASS_NAMES / BLACKLIST_PREFIXES（内容级，供三个 Anti / ASM 守卫等）
     */
    public static synchronized void scanBlacklist() {
        Set<String> classNames = new HashSet<>();
        List<String> prefixes = new ArrayList<>();
        Map<String, Path> hostileJars = new HashMap<>();
        Set<String> serviceClasses = new HashSet<>();

        for (Path jar : collectScanJars()) {
            scanJarBlacklist(jar, classNames, prefixes, hostileJars, serviceClasses);
        }

        BLACKLIST_CLASS_NAMES = classNames;
        BLACKLIST_PREFIXES = prefixes.toArray(new String[0]);
        HOSTILE_JAR_PATHS = hostileJars;
        HOSTILE_SERVICE_CLASSES = serviceClasses;
        LOSTrace.log("Blacklist scan: " + hostileJars.size() + " hostile jar(s), "
                + classNames.size() + " class(es), prefixes=" + prefixes);
    }

    /**
     * 扫描源：mods 目录全部 jar + ModLauncher 发现列表（覆盖 dev classpath 运行），按绝对路径去重。
     */
    private static List<Path> collectScanJars() {
        Map<String, Path> jars = new LinkedHashMap<>();
        try {
            java.nio.file.Path modsDir = net.minecraftforge.fml.loading.FMLPaths.MODSDIR.get();
            if (modsDir != null && java.nio.file.Files.isDirectory(modsDir)) {
                try (java.util.stream.Stream<java.nio.file.Path> ps = java.nio.file.Files.list(modsDir)) {
                    ps.forEach(p -> {
                        if (p.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                            jars.put(p.toAbsolutePath().normalize().toString(), p);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            LOSTrace.log("Blacklist scan: mods dir unavailable: " + t);
        }
        addFoundListJars(Helper.getModDirFoundList(), jars);
        addFoundListJars(Helper.getClasspathFoundList(), jars);
        return new ArrayList<>(jars.values());
    }

    private static void addFoundListJars(List<NamedPath> foundList, Map<String, Path> jars) {
        if (foundList == null) return;
        for (NamedPath np : foundList) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0 || paths[0] == null) continue;
            Path p = paths[0];
            if (!p.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
            jars.putIfAbsent(p.toAbsolutePath().normalize().toString(), p);
        }
    }

    /**
     * 单 jar 处理：无非豁免类 → 跳过（豁免 jar）；否则整体入黑名单。
     */
    private static void scanJarBlacklist(Path jarPath, Set<String> classNames, List<String> prefixes,
                                         Map<String, Path> hostileJars, Set<String> serviceClasses) {
        List<String> nonExempt = new ArrayList<>();
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String entryName = entry.getName();
                if (!entryName.endsWith(".class")) continue;
                String simple = entryName.substring(entryName.lastIndexOf('/') + 1);
                if (simple.equals("module-info.class") || simple.equals("package-info.class")) continue;
                String dotted = entryName.substring(0, entryName.length() - 6).replace('/', '.');
                if (!isExemptClass(dotted)) nonExempt.add(dotted);
            }
        } catch (Throwable t) {
            LOSTrace.log("Blacklist scan: failed to read jar " + jarPath.getFileName() + ": " + t);
            return;
        }
        if (nonExempt.isEmpty()) return;

        hostileJars.put(jarPath.getFileName().toString(), jarPath);
        classNames.addAll(nonExempt);
        // jar 内 service/coremods/agent 声明的类（既有语义，供 loadClassGuard / 剥离使用）
        collectServiceClassNamesFromJar(jarPath, serviceClasses);

        // 公共包前缀（按 '.' 分段取最长公共前缀，排除类名本身；与豁免名单碰撞则跳过）
        String[] first = nonExempt.get(0).split("\\.");
        int common = first.length - 1;
        for (int i = 1; i < nonExempt.size() && common > 0; i++) {
            String[] seg = nonExempt.get(i).split("\\.");
            int limit = Math.min(common, seg.length - 1);
            int j = 0;
            while (j < limit && first[j].equals(seg[j])) j++;
            common = j;
        }
        if (common > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < common; i++) sb.append(first[i]).append('.');
            String prefix = sb.toString();
            if (!collidesWithExempt(prefix) && !prefixes.contains(prefix)) {
                prefixes.add(prefix);
                LOSTrace.log("Blacklist scan: prefix \"" + prefix + "\" from " + jarPath.getFileName());
            }
        }
    }

    private static boolean collidesWithExempt(String prefix) {
        for (String exempt : EXEMPT_PACKAGES) {
            if (exempt.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * 豁免判定：类全限定名以任一豁免前缀开头即豁免。
     */
    public static boolean isExemptClass(String dottedClassName) {
        for (String prefix : EXEMPT_PACKAGES) {
            if (dottedClassName.startsWith(prefix)) return true;
        }
        return false;
    }

    private static void collectServiceClassNamesFromJar(Path jarPath, Set<String> hostileClasses) {
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String entryName = entry.getName();
                if (!entryName.startsWith("META-INF/services/") || entryName.equals("META-INF/services/")) {
                    continue;
                }
                if (entry.isDirectory()) continue;

                List<String> classNames = readLines(zf.getInputStream(entry));
                for (String className : classNames) {
                    String trimmed = className.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                    if (!isTrustedClass(trimmed)) {
                        hostileClasses.add(trimmed.replace('.', '/'));
                        LOSTrace.log("Hostile service class collected: " + trimmed
                                + " from " + jarPath.getFileName() + " -> " + entryName);
                    }
                }
            }

            ZipEntry coremodEntry = zf.getEntry("META-INF/coremods.json");
            if (coremodEntry != null) {
                List<String> lines = readLines(zf.getInputStream(coremodEntry));
                StringBuilder sb = new StringBuilder();
                for (String line : lines) {
                    sb.append(line);
                }
                String content = sb.toString();

                Matcher matcher = COREMOD_KEY_PATTERN.matcher(content);
                while (matcher.find()) {
                    String className = matcher.group(1);
                    if (!isTrustedClass(className)) {
                        hostileClasses.add(className.replace('.', '/'));
                        LOSTrace.log("Hostile coremod class collected: " + className
                                + " from " + jarPath.getFileName() + " -> coremods.json");
                    }
                }
            }

            ZipEntry manifestEntry = zf.getEntry("META-INF/MANIFEST.MF");
            if (manifestEntry != null) {
                List<String> mfLines = readLines(zf.getInputStream(manifestEntry));
                for (int i = 0; i < mfLines.size(); i++) {
                    String line = mfLines.get(i);
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) continue;

                    if (trimmed.startsWith("Premain-Class:") || trimmed.startsWith("Agent-Class:")) {
                        int colonIdx = trimmed.indexOf(':');
                        if (colonIdx > 0) {
                            String className = trimmed.substring(colonIdx + 1).trim();
                            if (i + 1 < mfLines.size() && mfLines.get(i + 1).startsWith(" ")) {
                                className += mfLines.get(i + 1).trim();
                            }
                            if (!className.isEmpty() && !isTrustedClass(className)) {
                                hostileClasses.add(className.replace('.', '/'));
                                String headerName = trimmed.startsWith("Premain-Class:") ? "Premain-Class" : "Agent-Class";
                                LOSTrace.log("Hostile agent class collected: " + className
                                        + " from " + jarPath.getFileName() + " -> MANIFEST.MF:" + headerName);
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            LOSTrace.log("Failed to collect service class names from JAR: " + jarPath, t);
        }
    }

    /**
     * jar 级敌对判定（既有调用方使用）：含非豁免类即敌对；IO 失败视为不敌对。
     */
    public static boolean isHostileJar(Path jarPath) {
        Boolean result = checkJarByContent(jarPath);
        return Boolean.TRUE.equals(result);
    }

    /**
     * jar 级敌对判定：jar 内含任一非豁免 .class 条目即敌对（豁免名单是唯一白名单）。
     *
     * @return true=敌对, false=不敌对, null=无法判定（IO 失败等）
     */
    public static Boolean checkJarByContent(Path jarPath) {
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String entryName = entry.getName();
                if (!entryName.endsWith(".class")) continue;
                String simple = entryName.substring(entryName.lastIndexOf('/') + 1);
                if (simple.equals("module-info.class") || simple.equals("package-info.class")) continue;
                String dotted = entryName.substring(0, entryName.length() - 6).replace('/', '.');
                if (!isExemptClass(dotted)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isTrustedClass(String className) {
        return isExemptClass(className);
    }

    public static boolean isFromTrustedPackage(String className) {
        if (className == null) return false;
        return isExemptClass(className);
    }

        private static List<String> readLines(InputStream is) {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSEarlyWindowProvider.readLines", ignored);
        }
        return lines;
    }
}
