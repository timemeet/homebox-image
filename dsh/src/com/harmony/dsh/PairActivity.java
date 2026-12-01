package com.harmony.dsh;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.UUID;

/**
 * PairActivity — 配对页: 电视全屏显示二维码。
 *
 * 内容: http://<本机IP>:<port>/?t=<一次性token>
 * 手机扫码 → 打开配置页(HTML 表单: AI 端点/Key/模型 + Kodi 地址) → POST /pair 完成。
 * 已配置时显示已配对状态 + 重新配对指引。
 */
public class PairActivity extends Activity {
    private static final String TAG = "HarmonyDsh";

    private DshConfig cfg;
    private Handler handler;
    private TextView statusText;
    private ImageView qrView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cfg = new DshConfig(this);
        handler = new Handler(Looper.getMainLooper());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xFF000000);

        qrView = new ImageView(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(760, 760);
        root.addView(qrView, lp);

        statusText = new TextView(this);
        statusText.setTextColor(0xFFEEEEEE);
        statusText.setTextSize(18);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, 40, 0, 0);
        root.addView(statusText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    private void refresh() {
        if (cfg.isPaired() && !getIntent().getBooleanExtra("repair", false)) {
            qrView.setVisibility(android.view.View.GONE);
            statusText.setText("已配对 ✓\n手机连接同一 Wi-Fi, 访问 http://" + lanIp() + ":" + cfg.getPort() + "\n长按遥控器「菜单」键可重新配对");
            return;
        }
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        cfg.setPairToken(token);
        String url = "http://" + lanIp() + ":" + cfg.getPort() + "/?t=" + token;
        Log.i(TAG, "pair url: " + url);

        new Thread(() -> {
            Bitmap bmp = QrGenerator.generate(url, 760);
            handler.post(() -> {
                if (bmp != null) qrView.setImageBitmap(bmp);
                statusText.setText("用手机扫码配置 AI");
            });
        }).start();
    }

    private String lanIp() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        if (a.getHostAddress().startsWith("192.168.") || a.getHostAddress().startsWith("10.")
                                || a.getHostAddress().startsWith("172.")) {
                            return a.getHostAddress();
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "lanIp", e);
        }
        return "127.0.0.1";
    }
}
