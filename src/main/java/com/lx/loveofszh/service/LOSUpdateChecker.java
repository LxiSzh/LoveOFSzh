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

/**
 * 云端更新检查 + 下载替换（云更新平台 wy.llua.cn，应用 APPID 85164）。
 *
 * <p>调用时机是 IWP（{@code LOSEarlyWindowProvider}）的 {@code <clinit>}——比绝大多数
 * 代码都早，所以本类与 {@link LOSConfig} 同一纪律：<b>零跨包依赖，只引 java.*</b>
 * （gson 此时未必可加载，JSON 用手写提取器解析）。
 *
 * <p>接口：{@code GET http://wy.llua.cn/api/?id=ini&app=85164}（缓存实时），返回：
 * <pre>
 * {"code":200,
 *  "msg":{"version":"20260930",
 *         "app_update_show":"更新内容",
 *         "app_update_url":"下载地址",
 *         "app_update_must":"n"}, // "y" = 强制更新
 *  "time":1655376684,
 *  "check":"...md5"}
 * </pre>
 *
 * <p>流程：启动时检查版本 → 发现新版本则后台线程下载 → 下载完成后把当前 jar
 * 改名为 .old、新文件改名为原名（mods 里同名路径永远是"要加载的那个"）→
 * 用户重启游戏后加载新版本。JVM 锁定运行中的 jar，无法覆盖写但允许改名，
 * 因此更新固定"下载好、下次启动生效"。
 *
 * <p>结果存入公共 volatile 字段（{@link #updateAvailable} / {@link #forcedUpdate} /
 * {@link #remoteVersion} / {@link #downloadFinished} 等）供后续阶段消费。任何失败
 * （断网 / 超时 / 解析失败 / 下载失败 / code != 200）都只记日志、不向上抛——
 * 更新检查永远不能挡住游戏启动。
 */
public final class LOSUpdateChecker {

    /** 云更新平台分配的应用 ID（后台：LoveOFSzh / 85164）。 */
    private static final String APP_ID = "85164";

    /** 检查接口（缓存实时，GET 即可）。 */
    private static final String API_URL = "http://wy.llua.cn/api/?id=ini&app=" + APP_ID;

    /**
     * 本地版本号。必须与云更新平台后台"版本"列保持一致；
     * 发新版时先改这里，再把后台版本改成同一值。日期式纯数字，按数值比较。
     */
    private static final String LOCAL_VERSION = "20261004.1";

    /**
     * 超时：启动早期同步请求，必须短——断网时最多拖 3s 就放弃，宁可漏检不可挡启动。
     * 下载放宽到 30s（后台线程，不占启动路径）。
     */
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 5000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 30000;

    /** 字符串字段提取（值内容忍转义片段）；每个 key 只认第一次命中，防内容伪造片段干扰。 */
    private static final Pattern STR_FIELD = Pattern.compile(
            "\"(version|app_update_show|app_update_url|app_update_must)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    private static final Pattern CODE_FIELD = Pattern.compile("\"code\"\\s*:\\s*(-?\\d+)");

    // ==================== 检查结果（volatile，供任意线程/阶段读取） ====================

    /** 是否已完整跑过一次检查（无论成败）。 */
    public static volatile boolean checked;
    /** 远端版本比本地新。 */
    public static volatile boolean updateAvailable;
    /** 后台勾了强制更新（app_update_must = "y"）。 */
    public static volatile boolean forcedUpdate;
    public static volatile String remoteVersion = "";
    public static volatile String updateShow = "";
    public static volatile String updateUrl = "";

    // ==================== 下载结果（volatile，供任意线程/阶段读取） ====================

    /** 下载是否结束（无论成败）。 */
    public static volatile boolean downloadFinished;
    /** 下载并替换成功。 */
    public static volatile boolean downloadSuccess;
    /** 失败原因，供日志/UI 用。 */
    public static volatile String downloadError = "";

    private LOSUpdateChecker() { }

    /**
     * IWP {@code <clinit>} 调用入口——放在 IWP 类体最顶端的独立 static 块里，
     * 是 {@code <clinit>} 的第一件事（先于一切字段初始化器与 DLL 加载）。同步、一次性
     * （checked 幂等）；失败吞掉。
     *
     * <p>本方法不依赖 IWP 任何字段；update-check 开关通过 {@link LOSConfig#isEnabled}
     * 读取，而 {@link LOSConfig#init} 幂等自举，无论调用点在 {@code <clinit>} 的哪个位置都能
     * 拿到 los.ini 的值。
     */
    public static void checkOnStartup() {
        if (checked) return;
        applyLeftovers();
//        if (!LOSConfig.isEnabled("update-check")) {
//            System.out.println("[LOS] update: 已通过 los.ini 的 update-check 关闭");
//            return;
//        }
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
            // 先到先得：只认每个字段的第一次命中（字段名在响应里全局唯一，
            // 且 version/app_update_* 排在 app_update_show 内容之前）
            switch (fm.group(1)) {
                case "version":         if (version == null) version = unescape(fm.group(2)); break;
                case "app_update_show": if (show == null)    show    = unescape(fm.group(2)); break;
                case "app_update_url":  if (url == null)     url     = unescape(fm.group(2)); break;
                case "app_update_must": if (must == null)    must    = unescape(fm.group(2)); break;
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

    // ==================== 下载与替换 ====================

    /**
     * 启动早期调用：处理上次残留。两种情况：
     * ① 上次下载完成但替换失败（.new 还在）→ 本次启动旧 jar 未被占用，重试替换；
     * ② 上次替换成功但 .old 没删掉 → 本次清理。
     * 任何失败吞掉，不影响启动。
     */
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
                oldFile.delete(); // 尽力删；删不掉下次启动再试
            }
        } catch (Throwable t) {
            System.out.println("[LOS] update: 残留处理失败（不影响启动）: " + t);
        }
    }

    /** 发现新版本后调用：起后台线程下载并替换。幂等（downloadFinished 兜底）。 */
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
                // 太小大概率是错误页/跳转页而不是 jar（app_update_url 不是直链时的典型症状）
                throw new IllegalStateException("下载内容过小（" + newFile.length()
                        + "B），疑似非直链，请检查后台下载地址");
            }

            swap(jarFile, newFile, oldFile);
            oldFile.delete(); // 尽力删；删不掉说明仍被占用，下次启动清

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

    /** 旧 jar 改名 .old → 新文件改名回原名；第二步失败则回滚，保证 mods 里始终有可用 jar。 */
    private static void swap(File jarFile, File newFile, File oldFile) throws Exception {
        if (!jarFile.renameTo(oldFile)) {
            throw new IllegalStateException("无法重命名旧 jar（可能被杀软/其他进程锁定）");
        }
        if (!newFile.renameTo(jarFile)) {
            oldFile.renameTo(jarFile); // 回滚
            throw new IllegalStateException("新文件无法就位，已回滚");
        }
    }

    /** 用类加载源定位当前正在运行的 jar 文件（即 mods 里要被替换的那个）。 */
    private static File currentJarFile() {
        try {
            File f = new File(LOSUpdateChecker.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            return f.getName().endsWith(".jar") ? f : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 流式下载到文件（复用 httpGet 的超时/UA 纪律，读超时放宽到 30s）。 */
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

    // ==================== 版本比较 ====================

    /**
     * 双方都是纯数字（日期式 20260930）时按数值比，否则退化为"不相等即视为有更新"。
     */
    private static boolean isNewer(String remote, String local) {
        if (remote == null || remote.isEmpty()) return false;
        if (local == null || local.isEmpty()) return true;
        if (isAllDigits(remote) && isAllDigits(local)) {
            try {
                return Long.parseLong(remote) > Long.parseLong(local);
            } catch (NumberFormatException ignored) {
                // 位数溢出之类不可能（long 到 9.2e18），防御留空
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

    // ==================== HTTP ====================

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

    // ==================== 极简 JSON 值处理 ====================

    /**
     * 反转义 JSON 字符串值。支持 javac 眼里合法、JSON 里常见的那几类转义：
     * 引号、反斜杠、斜杠、退格、换页、换行、回车、制表符，以及 uXXXX 十六进制
     * （注释里不直接写"反斜杠+u"，因为 javac 在注释内也做 Unicode 预处理，会直接
     * 编译报错"非法的 Unicode 转义"）。坏转义一律按字面保留。
     */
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
                case 'n': sb.append('\n'); break;
                case 't': sb.append('\t'); break;
                case 'r': sb.append('\r'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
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
                    sb.append(e); // \" \\ \/ 等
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
