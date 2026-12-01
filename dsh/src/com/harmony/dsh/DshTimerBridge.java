package com.harmony.dsh;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ConcurrentHashMap;

/**
 * DshTimerBridge — setTimeout 桥: JS 注册的 timer 由宿主按 id+ms 定时回投 fire。
 */
public final class DshTimerBridge {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ConcurrentHashMap<Long, Runnable> pending = new ConcurrentHashMap<>();

    public void schedule(long id, long ms, Runnable fire) {
        Runnable wrapped = () -> {
            pending.remove(id);
            fire.run();
        };
        pending.put(id, wrapped);
        handler.postDelayed(wrapped, Math.max(0, ms));
    }

    public void cancel(long id) {
        Runnable r = pending.remove(id);
        if (r != null) handler.removeCallbacks(r);
    }

    public void cancelAll() {
        for (Runnable r : pending.values()) handler.removeCallbacks(r);
        pending.clear();
    }
}
