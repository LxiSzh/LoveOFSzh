package com.lx.loveofszh.core;

/**
 * LOS 自己的同步通道：注册报文、双向收发，以及两个用来"把一段代码扔到对面去跑"的报文类。
 *
 * <p>{@link #runOnServer} / {@link #runOnClient} 走的是 {@link LambdaPacket} ——
 * 它只把 Runnable 的调用路径（类名::lambdaExec）编成字符串发过去，对面再反射调用同名静态方法，
 * 所以只有方法引用能过通道，闭包捕获不了任何东西；这是刻意的，别拿它传带状态的 lambda。
 */
public final class LOSNetwork {

    private LOSNetwork() {
    }

    public static void initNetworkSync() {
    }
}
