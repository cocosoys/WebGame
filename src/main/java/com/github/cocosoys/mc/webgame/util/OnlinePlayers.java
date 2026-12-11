package com.github.cocosoys.mc.webgame.util;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * {@code Bukkit.getOnlinePlayers()} 的跨版本适配。
 *
 * <p>这个方法在 1.6.4 上返回 {@code Player[]}，从 1.7.10 起改成
 * {@code Collection<? extends Player>}。插件按 1.12 的 API 编译，直接调用在 1.6.4
 * 上会抛 {@code NoSuchMethodError: org.bukkit.Bukkit.getOnlinePlayers()Ljava/util/Collection;}
 * —— 而它是被 CloudPlayService 的 1 秒定时任务调用的，于是整台 1.6.4 服务器的日志被
 * 这条异常刷满，进服扫描（云游戏会话阶段判定）也完全失效。</p>
 *
 * <p>改成反射取方法、按返回类型归一：Collection 直接用，Object[] 逐个装箱。
 * 反射只在类初始化时解析一次，热路径上没有额外开销。</p>
 */
public final class OnlinePlayers {

    private static final Method GETTER;

    static {
        Method m = null;
        try {
            m = Bukkit.class.getMethod("getOnlinePlayers");
        } catch (Throwable ignored) {
            // 极老的 API 或测试环境：下面统一返回空集合
        }
        GETTER = m;
    }

    private OnlinePlayers() {
    }

    /** 在线玩家；任何反射失败都返回空集合而不是抛异常（调用方都是定时任务）。 */
    @SuppressWarnings("unchecked")
    public static Collection<? extends Player> get() {
        if (GETTER == null) {
            return Collections.emptyList();
        }
        try {
            Object raw = GETTER.invoke(null);
            if (raw instanceof Collection) {
                return (Collection<? extends Player>) raw;
            }
            if (raw instanceof Object[]) {
                Object[] arr = (Object[]) raw;
                List<Player> out = new ArrayList<>(arr.length);
                for (Object o : arr) {
                    if (o instanceof Player) {
                        out.add((Player) o);
                    }
                }
                return out;
            }
        } catch (Throwable ignored) {
            // 落到空集合：宁可少扫一轮，也不要让定时任务把日志刷满
        }
        return Collections.emptyList();
    }
}
