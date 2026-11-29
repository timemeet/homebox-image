package com.harmony.kodilauncher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context context, Intent intent) {
        final Intent kodi = context.getPackageManager()
                .getLaunchIntentForPackage("org.xbmc.kodi");
        if (kodi == null) return;
        kodi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        kodi.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        kodi.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);

        String action = intent.getAction();
        long delay = 8000;
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) delay = 12000;

        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try { context.startActivity(kodi); } catch (Throwable t) {}
            }
        }, delay);
    }
}
