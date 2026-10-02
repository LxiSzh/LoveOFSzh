package com.lx.loveofszh.bytecode;

/**
 * 敌我包前缀名单（原 {@code LOSCore.ENEMY_PREFIXES} / {@code WHITELIST_PREFIXES}）。
 *
 * <p><b>为什么必须搬出 {@code LOSCore}</b>：
 * {@code FastStack.newGuard} 的守卫 lambda 运行在打了补丁的
 * {@code ClassReader.accept} 里——那意味着<b>ModLauncher/Forge 自己扫类时也会触发它</b>。
 * 而读 {@code LOSCore} 的静态字段会触发 {@code LOSCore} 的类初始化/链接，
 * {@code LOSCore} 签名里引用了 {@code com.mojang.blaze3d.pipeline.RenderTarget}
 * （swapBuffers），验证器必须先加载它 —— 启动早期 MC 类不可解析 →
 * {@code NoClassDefFoundError} → <b>整个类加载链被拖垮，游戏不加载</b>
 * （实测 2026-09-30 17:33，`FastStack.lambda$newGuard$2` 抛 RenderTarget NCDFE）。
 *
 * <p>约束：本类不得引用 {@code LOSCore}，不得 import {@code net.minecraft.*}。
 */
public final class EnemyList {

    /**
     * 【黑名单】包前缀。由统一 jar 扫描动态生成（{@code LOSEarlyWindowProvider.scanBlacklist}），
     * 不硬编码敌方包名。
     */
    public static volatile String[] ENEMY_PREFIXES = new String[0];

    /**
     * 【白名单】——首个业务帧命中任一前缀直接放行，优先级高于黑名单
     * （注入顺序：SKIP JDK 帧 → 白名单放行 → 黑名单拦截）。
     *
     * <p>必须精确到 LOS 自己的包：宽前缀 {@code com.lx.} 会把敌方伪装包
     * （{@code com.lx.endoflx.**}，其 LocalGodPlayer klass 替换攻击）一起放行
     * —— klass 写守卫静默通过、不留日志。
     */
    public static final String[] WHITELIST_PREFIXES = {
            "com.lx.loveofszh.",          // LOS 自身（主 mod）
            "com.lx.obf.",                // LOS 自身（混淆守卫类 LOSGuard/LOSIntegrity）
            "plz.lizi.supersteve."        // AntiMH 放行 supersteve，避免其自身 MethodHandle 解析被拦
    };

    private EnemyList() {
    }
}
