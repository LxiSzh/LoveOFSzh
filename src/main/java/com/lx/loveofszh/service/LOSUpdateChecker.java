package com.lx.loveofszh.service;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


public final class LOSUpdateChecker {


    private static final String APP_ID = "85164";


    private static final String API_URL = "http://wy.llua.cn/api/?id=ini&app=" + APP_ID;


    private static final String LOCAL_VERSION = "20261004.1";


    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 5000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 30000;


    private static final Pattern STR_FIELD = Pattern.compile(
            "\"(version|app_update_show|app_update_url|app_update_must)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    private static final Pattern CODE_FIELD = Pattern.compile("\"code\"\\s*:\\s*(-?\\d+)");


    public static volatile boolean checked;

    public static volatile boolean updateAvailable;

    public static volatile boolean forcedUpdate;
    public static volatile String remoteVersion = "";
    public static volatile String updateShow = "";
    public static volatile String updateUrl = "";


    public static volatile boolean downloadFinished;

    public static volatile boolean downloadSuccess;

    public static volatile String downloadError = "";

    private LOSUpdateChecker() {
    }


    public static void checkOnStartup() {
        if (checked) return;
        applyLeftovers();


        try {
            doCheck();
            if (updateAvailable) downloadAsync();
        } catch (Throwable t) {
            System.out.println("[LOS] update: 检查失败（不影响启动）: " + t);
        } finally {
            checked = true;
        }
    }

    private static void doCheck() throws Exception {
        long start = System.currentTimeMillis();
        String body = httpGet(API_URL);
        long cost = System.currentTimeMillis() - start;

        int code = -1;
        Matcher cm = CODE_FIELD.matcher(body);
        if (cm.find()) code = Integer.parseInt(cm.group(1));
        if (code != 200) {
            System.out.println("[LOS] update: 接口返回 code=" + code
                    + "，跳过（body=" + abbreviate(body) + "）");
            return;
        }

        String version = null, show = null, url = null, must = null;
        Matcher fm = STR_FIELD.matcher(body);
        while (fm.find()) {


            switch (fm.group(1)) {
                case "version":
                    if (version == null) version = unescape(fm.group(2));
                    break;
                case "app_update_show":
                    if (show == null) show = unescape(fm.group(2));
                    break;
                case "app_update_url":
                    if (url == null) url = unescape(fm.group(2));
                    break;
                case "app_update_must":
                    if (must == null) must = unescape(fm.group(2));
                    break;
            }
        }

        if (version == null) {
            System.out.println("[LOS] update: 响应里没有 version 字段，跳过（body="
                    + abbreviate(body) + "）");
            return;
        }

        remoteVersion = version;
        updateShow = show == null ? "" : show;
        updateUrl = url == null ? "" : url;
        forcedUpdate = "y".equalsIgnoreCase(must);
        updateAvailable = isNewer(remoteVersion, LOCAL_VERSION);

        if (!updateAvailable) {
            System.out.println("[LOS] update: 已是最新（local=" + LOCAL_VERSION
                    + ", remote=" + remoteVersion + ", " + cost + "ms）");
            return;
        }

        System.out.println("[LOS] update: 发现新版本 " + remoteVersion
                + "（当前 " + LOCAL_VERSION + "）" + (forcedUpdate ? " 【强制更新】" : ""));
        if (!updateShow.isEmpty()) {
            System.out.println("[LOS] update: 更新内容: "
                    + updateShow.replace("\n", " / ").replace("\r", ""));
        }
        if (!updateUrl.isEmpty()) {
            System.out.println("[LOS] update: 下载地址: " + updateUrl);
        }
    }


    public static void applyLeftovers() {
        try {
            File jarFile = currentJarFile();
            if (jarFile == null) return;
            File modsDir = jarFile.getParentFile();
            File newFile = new File(modsDir, jarFile.getName() + ".new");
            File oldFile = new File(modsDir, jarFile.getName() + ".old");

            if (newFile.exists() && newFile.length() > 0) {
                swap(jarFile, newFile, oldFile);
                System.out.println("[LOS] update: 已就位上次下载的新版本");
            }
            if (oldFile.exists()) {
                oldFile.delete();
            }
        } catch (Throwable t) {
            System.out.println("[LOS] update: 残留处理失败（不影响启动）: " + t);
        }
    }


    public static void downloadAsync() {
        if (downloadFinished || updateUrl.isEmpty()) return;
        Thread t = new Thread(LOSUpdateChecker::doDownload, "LOS-Update-Download");
        t.setDaemon(true);
        t.start();
    }

    private static void doDownload() {
        try {
            File jarFile = currentJarFile();
            if (jarFile == null) throw new IllegalStateException("定位不到当前 jar 文件");
            File modsDir = jarFile.getParentFile();
            File newFile = new File(modsDir, jarFile.getName() + ".new");
            File oldFile = new File(modsDir, jarFile.getName() + ".old");

            long start = System.currentTimeMillis();
            httpDownload(updateUrl, newFile);
            long cost = System.currentTimeMillis() - start;

            if (newFile.length() == 0) throw new IllegalStateException("下载内容为空");
            if (newFile.length() < 1024) {

                throw new IllegalStateException("下载内容过小（" + newFile.length()
                        + "B），疑似非直链，请检查后台下载地址");
            }

            swap(jarFile, newFile, oldFile);
            oldFile.delete();

            downloadSuccess = true;
            System.out.println("[LOS] update: 新版本已下载并就位（" + cost + "ms，"
                    + newFile.length() / 1024 + "KB），重启游戏生效");
        } catch (Throwable t) {
            downloadError = String.valueOf(t);
            System.out.println("[LOS] update: 下载失败（不影响当前运行）: " + t);
        } finally {
            downloadFinished = true;
        }
    }


    private static void swap(File jarFile, File newFile, File oldFile) throws Exception {
        if (!jarFile.renameTo(oldFile)) {
            throw new IllegalStateException("无法重命名旧 jar（可能被杀软/其他进程锁定）");
        }
        if (!newFile.renameTo(jarFile)) {
            oldFile.renameTo(jarFile);
            throw new IllegalStateException("新文件无法就位，已回滚");
        }
    }


    private static File currentJarFile() {
        try {
            File f = new File(LOSUpdateChecker.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            return f.getName().endsWith(".jar") ? f : null;
        } catch (Throwable t) {
            return null;
        }
    }


    private static void httpDownload(String urlStr, File out) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(DOWNLOAD_READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "LoveOFSzh-UpdateCheck/" + LOCAL_VERSION);
            int status = conn.getResponseCode();
            if (status != 200) {
                throw new IllegalStateException("HTTP " + status);
            }
            InputStream in = conn.getInputStream();
            FileOutputStream fos = new FileOutputStream(out);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                }
            } finally {
                fos.close();
                in.close();
            }
        } finally {
            conn.disconnect();
        }
    }


    private static boolean isNewer(String remote, String local) {
        if (remote == null || remote.isEmpty()) return false;
        if (local == null || local.isEmpty()) return true;
        if (isAllDigits(remote) && isAllDigits(local)) {
            try {
                return Long.parseLong(remote) > Long.parseLong(local);
            } catch (NumberFormatException ignored) {

            }
        }
        return !remote.equals(local);
    }

    private static boolean isAllDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }


    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "LoveOFSzh-UpdateCheck/" + LOCAL_VERSION);
            int status = conn.getResponseCode();
            if (status != 200) {
                throw new IllegalStateException("HTTP " + status);
            }
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(1024);
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            in.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }


    private static String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (++i >= s.length()) break;
            char e = s.charAt(i);
            switch (e) {
                case 'n':
                    sb.append('\n');
                    break;
                case 't':
                    sb.append('\t');
                    break;
                case 'r':
                    sb.append('\r');
                    break;
                case 'b':
                    sb.append('\b');
                    break;
                case 'f':
                    sb.append('\f');
                    break;
                case 'u':
                    if (i + 4 < s.length()) {
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                            i += 4;
                        } catch (NumberFormatException nfe) {
                            sb.append('u');
                        }
                    } else {
                        sb.append('u');
                    }
                    break;
                default:
                    sb.append(e);
                    break;
            }
        }
        return sb.toString();
    }

    private static String abbreviate(String s) {
        if (s == null) return "null";
        return s.length() <= 200 ? s : s.substring(0, 200) + "...(" + s.length() + " chars)";
    }
}
