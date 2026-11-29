package com.harmony.home;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * HarmonyHome — 精简 Android TV 家庭启动器 (system/priv-app, platform key 签名)
 *
 * 行为:
 *  - 启动即全屏拉起 Kodi (org.xbmc.kodi); 自身退到后台
 *  - Kodi 未安装/崩溃时显示提示页(保留 Home 而非黑屏死循环)
 *  - 逃生口: 在提示页或 Kodi 退出后, 上方向键 → 系统设置, 菜单键 → 重拉 Kodi
 *  - 不做任何网络/下载, 零依赖
 */
public class HomeActivity extends Activity {
    private static final String KODI_PKG = "org.xbmc.kodi";
    private static final long RECHECK_MS = 1500;

    private Handler handler;
    private TextView statusText;
    private boolean kodiAlive = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handler = new Handler(Looper.getMainLooper());
        buildFallbackUi();
        launchKodi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Kodi 退出/崩溃回到 Home: 稍候重新拉起(用户按返回退 Kodi 后 1.5s 内可按上键进设置)
        handler.removeCallbacks(kickRunnable);
        handler.postDelayed(kickRunnable, RECHECK_MS * 2);
        handler.postDelayed(statusRunnable, 400);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(kickRunnable);
    }

    private final Runnable kickRunnable = new Runnable() {
        @Override public void run() { launchKodi(); }
    };

    private final Runnable statusRunnable = new Runnable() {
        @Override public void run() { refreshStatus(); }
    };

    private void launchKodi() {
        Intent i = getPackageManager().getLaunchIntentForPackage(KODI_PKG);
        if (i != null) {
            kodiAlive = true;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                     | Intent.FLAG_ACTIVITY_CLEAR_TOP
                     | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try {
                startActivity(i);
            } catch (Throwable t) {
                kodiAlive = false;
            }
        } else {
            kodiAlive = false;
        }
        refreshStatus();
    }

    private void refreshStatus() {
        if (statusText != null) {
            statusText.setVisibility(kodiAlive ? View.INVISIBLE : View.VISIBLE);
        }
    }

    /** 极简兜底 UI: Kodi 缺失时给出指引,平时完全不可见 */
    private void buildFallbackUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, Gravity.CENTER);

        statusText = new TextView(this);
        statusText.setText("HARMONY TV\n\nKodi 未安装或已停止\n\n[上] 系统设置    [OK] 重新启动 Kodi");
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(18);
        statusText.setGravity(Gravity.CENTER);
        statusText.setVisibility(View.INVISIBLE);
        box.addView(statusText);
        root.addView(box, lp);
        setContentView(root);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            // 逃生口: 直接进系统设置(不经 Kodi)
            openSettings();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER) {
            launchKodi();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            launchKodi();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void openSettings() {
        try {
            Intent s = new Intent(android.provider.Settings.ACTION_SETTINGS);
            s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(s);
        } catch (Throwable ignored) { }
    }
}
