package com.lx.loveofszh.service;

import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBusInvokeDispatcher;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 会拦截的 EventBus：{@link #post} 前先问 {@code shouldCancel}，命中就不往下发。
 * 全仓目前没有人 new 它 —— 留着是当能力，不是当死代码。
 */
public class LOSEventBus extends EventBus {

    public LOSEventBus(net.minecraftforge.eventbus.BusBuilderImpl busBuilder) {
        super(busBuilder);
    }

    @Override
    public boolean post(Event event) {
        if (shouldCancel(event)) return false;
        return super.post(event);
    }

    @Override
    public boolean post(Event event, IEventBusInvokeDispatcher wrapper) {
        if (shouldCancel(event)) return false;
        return super.post(event, wrapper);
    }

    @Override
    public void shutdown() {
    }

    @Override
    public void start() {
    }

    public static boolean shouldCancel(Event event) {
        if (event == null) return false;
        String className = event.getClass().getName();

        if (className.startsWith("net.minecraftforge.event.entity.player.PlayerInteractEvent$RightClick")) {
            return true;
        }

        if (className.equals("net.minecraftforge.client.event.RenderGuiOverlayEvent$Pre")
                || className.equals("net.minecraftforge.client.event.RenderGuiOverlayEvent$Post")) {
            cancelEvent(event);
            return true;
        }

        if (className.equals("net.minecraftforge.event.entity.EntityTravelToDimensionEvent")) {
            cancelEvent(event);
            return true;
        }

        if (className.startsWith("net.minecraftforge.client.event.RenderGuiOverlayEvent")) {
            cancelEvent(event);
            return false;
        }
        return false;
    }

    public static void cancelEvent(Event event) {
        try {
            Field f = Event.class.getDeclaredField("isCanceled");
            f.setAccessible(true);
            f.set(event, true);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSEventBus.cancelEvent", ignored);
        }
    }
}
