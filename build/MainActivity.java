package com.harmony.adbenabler;

import android.app.Activity;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String msg;
        try {
            Settings.Global.putInt(getContentResolver(), "adb_enabled", 1);
            Runtime.getRuntime().exec(new String[]{"setprop", "service.adb.tcp.port", "5555"});
            Runtime.getRuntime().exec(new String[]{"setprop", "ctl.restart", "adbd"});
            msg = "ADB enabled on :5555";
        } catch (Throwable t) {
            msg = "Failed: " + t;
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        finish();
    }
}
