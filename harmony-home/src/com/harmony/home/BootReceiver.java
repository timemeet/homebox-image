package com.harmony.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

/**
 * 开机兜底: HOME Activity 由系统自动拉起,此处仅做 8s 延迟补拉
 * (对抗 ROM 侧 UsbReceiver 抢前台等竞态)。directBootAware, FBE 前也能收。
 */
public class BootReceiver extends BroadcastReceiver {
    private static final long DELAY_MS = 8000;

    @Override
    public void onReceive(final Context context, Intent intent) {
        final String action = intent != null ? intent.getAction() : "";
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            return;
        }
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    Intent home = new Intent(Intent.ACTION_MAIN);
                    home.addCategory(Intent.CATEGORY_HOME);
                    home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(home);
                } catch (Throwable ignored) { }
            }
        }, DELAY_MS);
    }
}
