package com.lx.loveofszh.core;

/**
 * LOS 的网络同步通道占位。历史上有过一套 SimpleChannel（"loveofszh:los_sync"）：注册了
 * 占位包、SynchedBool（按 "类名::字段名" 字符串同步任意静态字段）和 LambdaPacket
 * （按 "类名::方法名" 字符串反射执行静态方法）。通道曾注册双向处理器，但全仓从未有过
 * 发送方，且"字符串→反射"是无白名单的攻击面——2026-10-02 整体拆除（手术 S0.5）。
 *
 * <p>现在只剩 {@link #initNetworkSync()} 空壳占位，Loveofszh 的调用点未动。
 * 若将来要重建通道，从 git 历史找回本文件 2026-10-02 之前的版本（历史提交里有完整实现）。
 */
public final class LOSNetwork {

    private LOSNetwork() {
    }

    public static void initNetworkSync() {
    }
}
