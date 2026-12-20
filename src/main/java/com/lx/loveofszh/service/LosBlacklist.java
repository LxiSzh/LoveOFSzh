package com.lx.loveofszh.service;

import com.lx.loveofszh.bytecode.Helper;
import cpw.mods.modlauncher.api.NamedPath;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;


public final class LosBlacklist {

    private LosBlacklist() {
    }


    public static final List<String> EXEMPT_PACKAGES = List.of(
            "com.lx.loveofszh.", "com.lx.obf.",

            "cpw.mods.", "net.minecraftforge.", "org.spongepowered.asm.",
            "org.objectweb.asm.", "net.minecraft.", "com.mojang.",

            "java.", "javax.", "jdk.", "sun.", "com.sun.",

            "it.unimi.dsi.", "io.netty.", "com.google.", "org.luaj.",
            "org.joml.", "org.lwjgl.", "imgui.", "org.apache.",
            "org.slf4j.", "com.ibm.", "org.eclipse.", "org.jetbrains."
    );

    public static final Pattern COREMOD_KEY_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*:");


    public static volatile Set<String> HOSTILE_SERVICE_CLASSES = new HashSet<>();

    public static volatile Map<String, Path> HOSTILE_JAR_PATHS = new HashMap<>();


    public static volatile Set<String> BLACKLIST_CLASS_NAMES = new HashSet<>();


    public static volatile String[] BLACKLIST_PREFIXES = new String[0];


    public static boolean isBlacklisted(String dottedClassName) {
        if (dottedClassName == null) return false;
        if (BLACKLIST_CLASS_NAMES.contains(dottedClassName)) return true;
        for (String prefix : BLACKLIST_PREFIXES) {
            if (dottedClassName.startsWith(prefix)) return true;
        }
        return false;
    }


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

        collectServiceClassNamesFromJar(jarPath, serviceClasses);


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


    public static boolean isHostileJar(Path jarPath) {
        Boolean result = checkJarByContent(jarPath);
        return Boolean.TRUE.equals(result);
    }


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
