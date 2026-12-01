package com.harmony.dsh;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 开机自启 dsh 服务 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "HarmonyDsh";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            Log.i(TAG, "boot completed, starting DshService");
            try {
                Intent svc = new Intent(context, DshService.class);
                svc.setAction("com.harmony.dsh.BOOT");
                context.startService(svc);
            } catch (Throwable t) {
                Log.e(TAG, "start service failed", t);
            }
        }
    }
}
