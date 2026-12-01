package com.harmony.dsh;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

/**
 * DshConfig — dsh 配置存储（SharedPreferences）
 *
 * 存储: AI provider 配置(端点+Key+模型)、配对令牌、端口、Kodi 地址、媒体服务器地址。
 * 安全: Key 存私有 SharedPreferences(MODE_PRIVATE), 不落 sdcard, 不打日志。
 * 配置写入路径: ① 手机扫码 → 配对页 POST /pair ② DLNA/AirPlay 投送文本 → /setup
 */
public class DshConfig {
    private static final String PREFS = "dsh_config";

    private final SharedPreferences sp;

    public DshConfig(Context ctx) {
        sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ── AI provider ──
    public String getProvider() { return sp.getString("provider", "deepseek"); }
    public String getBaseUrl() { return sp.getString("baseUrl", ""); }
    public String getApiKey() { return sp.getString("apiKey", ""); }
    public String getModel() { return sp.getString("model", ""); }
    public boolean isAiConfigured() {
        return !getBaseUrl().isEmpty() && !getApiKey().isEmpty() && !getModel().isEmpty();
    }

    public void setAi(String provider, String baseUrl, String apiKey, String model) {
        sp.edit()
                .putString("provider", provider)
                .putString("baseUrl", baseUrl)
                .putString("apiKey", apiKey)
                .putString("model", model)
                .apply();
    }

    /** provider profile JSON — harness.js init() 的 providers 入参 */
    public String aiProfileJson() {
        try {
            JSONObject profile = new JSONObject();
            profile.put("provider", getProvider());
            profile.put("baseUrl", getBaseUrl());
            profile.put("apiKey", getApiKey());
            JSONObject models = new JSONObject();
            models.put("id", getModel());
            org.json.JSONArray arr = new org.json.JSONArray();
            arr.put(models);
            profile.put("models", arr);
            return profile.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    // ── 配对 ──
    public String getPairToken() { return sp.getString("pairToken", ""); }
    public void setPairToken(String token) { sp.edit().putString("pairToken", token).apply(); }

    /** 配对是否已完成(已扫码设置过 AI) */
    public boolean isPaired() { return sp.getBoolean("paired", false); }
    public void setPaired(boolean b) { sp.edit().putBoolean("paired", b).apply(); }

    // ── 网络 ──
    public int getPort() { return sp.getInt("port", 8765); }
    public String getKodiHost() { return sp.getString("kodiHost", "127.0.0.1:8080"); }
    public void setKodiHost(String v) { sp.edit().putString("kodiHost", v).apply(); }
    public String getMediaServer() { return sp.getString("mediaServer", ""); }
    public void setMediaServer(String v) { sp.edit().putString("mediaServer", v).apply(); }

    /** 一次性秘密(投送接收的 Key 内容), 用后即焚 */
    public String takeSetupPayload() {
        String v = sp.getString("setupPayload", null);
        if (v != null) sp.edit().remove("setupPayload").apply();
        return v;
    }
    public void setSetupPayload(String v) { sp.edit().putString("setupPayload", v).apply(); }
}
