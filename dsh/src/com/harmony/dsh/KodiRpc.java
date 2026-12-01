package com.harmony.dsh;

import android.util.Log;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Kodi JSON-RPC 客户端 — 播控/播放列表/搜索媒体库。
 * dsh 工具 tv_* 的执行端: play/pause/seek/volume/search/playurl 等。
 */
public final class KodiRpc {
    private static final String TAG = "HarmonyDsh";
    private static final int TIMEOUT = 5000;

    private final String endpoint; // http://host:port/jsonrpc

    public KodiRpc(String host) {
        // host 形如 127.0.0.1:8080
        this.endpoint = "http://" + host + "/jsonrpc";
    }

    /** 执行调用, 返回 result 部分(JSON 字符串); 失败返回 error JSON */
    public String call(String method, String paramsJson) {
        try {
            URL url = new URL(endpoint);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT);
            conn.setReadTimeout(TIMEOUT);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");

            JSONObject req = new JSONObject();
            req.put("jsonrpc", "2.0");
            req.put("id", "dsh");
            req.put("method", method);
            if (paramsJson != null && !paramsJson.isEmpty()) {
                req.put("params", new JSONObject(paramsJson));
            }

            try (OutputStream os = conn.getOutputStream()) {
                os.write(req.toString().getBytes("UTF-8"));
            }

            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (is == null) return "{\"error\":{\"message\":\"HTTP " + code + "\"}}";
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = is.read(b)) > 0) buf.write(b, 0, n);
            is.close();
            String body = new String(buf.toByteArray(), "UTF-8");
            JSONObject resp = new JSONObject(body);
            if (resp.has("result")) return resp.get("result").toString();
            return body;
        } catch (Exception e) {
            Log.w(TAG, "kodi rpc " + method + " failed: " + e.getMessage());
            return "{\"error\":{\"message\":\"" + e.getMessage() + "\"}}";
        }
    }

    // ── 常用包装 ──

    /** P1-5: 动态取活跃播放器 id（视频型优先），避免硬编码 0 对视频播放全部报错。 */
    private int activePlayerId() {
        try {
            String raw = getActivePlayers();
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            int audioId = -1;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject p = arr.getJSONObject(i);
                int id = p.getInt("playerid");
                if ("video".equals(p.optString("type"))) return id;
                if ("audio".equals(p.optString("type"))) audioId = id;
            }
            if (audioId >= 0) return audioId;
        } catch (Exception ignore) {}
        return 0; // 无活跃播放器时 Kodi 默认 0
    }

    public String playPause() { return call("Player.PlayPause", "{\"playerid\":" + activePlayerId() + "}"); }
    public String stop() { return call("Player.Stop", "{\"playerid\":" + activePlayerId() + "}"); }
    public String getActivePlayers() { return call("Player.GetActivePlayers", "{}"); }

    public String input(String key) {
        // OK/Up/Down/Left/Right/Back/Home/ContextMenu/Select
        return call("Input." + key, "{}");
    }

    public String searchMovies(String query) {
        String params = "{\"filter\":{\"field\":\"title\",\"operator\":\"contains\",\"value\":\"" + esc(query) + "\"},\"properties\":[\"title\",\"year\",\"rating\",\"file\",\"art\"]}";
        return call("VideoLibrary.GetMovies", params);
    }

    public String searchTvShows(String query) {
        String params = "{\"filter\":{\"field\":\"title\",\"operator\":\"contains\",\"value\":\"" + esc(query) + "\"},\"properties\":[\"title\",\"year\",\"rating\"]}";
        return call("VideoLibrary.GetTVShows", params);
    }

    public String playFile(String file) {
        return call("Player.Open", "{\"item\":{\"file\":\"" + esc(file) + "\"}}");
    }

    public String playMovieId(int movieId) {
        return call("Player.Open", "{\"item\":{\"movieid\":" + movieId + "}}");
    }

    public String setVolume(int pct) {
        return call("Application.SetVolume", "{\"volume\":" + pct + "}");
    }

    public String seek(String value) {
        return call("Player.Seek", "{\"playerid\":" + activePlayerId() + ",\"value\":\"" + esc(value) + "\"}");
    }

    public String getNowPlaying() {
        return call("Player.GetItem", "{\"playerid\":" + activePlayerId() + ",\"properties\":[\"title\",\"artist\",\"album\",\"runtime\",\"showtitle\",\"season\",\"episode\"]}");
    }

    public String scanLibrary() { return call("VideoLibrary.Scan", "{}"); }
    public String cleanLibrary() { return call("VideoLibrary.Clean", "{}"); }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
