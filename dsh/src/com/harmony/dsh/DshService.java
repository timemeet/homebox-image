package com.harmony.dsh;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * DshService — 常驻服务: HTTP/WS 服务器 + DLNA/AirPlay 文本投送接收。
 *
 * HTTP 端点(端口默认 8765):
 *   GET  /            配对配置页(token 校验; 显示 AI 端点/Key/模型 表单)
 *   POST /pair        提交配置(provider/baseUrl/apiKey/model) → 配对完成
 *   GET  /chat        手机对话页(已配对)
 *   POST /api/chat    对话(已配对; body {text}) → JSON {reply, steps[]}
 *   GET  /api/status  状态(AI 配置/引擎/会话)
 *   POST /api/kodi    Kodi JSON-RPC 直通道(已配对)
 *   POST /api/task    任务创建(下载/刮削 → 配套媒体服务队列)
 *   POST /setup       DLNA/AirPlay 投送文本落地(不鉴权 — 局域网限制)
 *   GET  /health      健康检查
 *
 * 投送接收: 手机通过投屏(DLNA/AirPlay)投文本 → 系统投屏接收器存文本 →
 * dsh 轮询/接收 → 解析配置 JSON(含 Key) → 入库。
 * 实现路径: POST /setup 由投屏文字通道(浏览器分享/快捷指令)调用。
 */
public class DshService extends android.app.Service {
    private static final String TAG = "HarmonyDsh";

    private DshConfig cfg;
    private DshClient client;
    private KodiRpc kodi;
    private ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "dsh-http");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean running;

    @Override
    public void onCreate() {
        super.onCreate();
        cfg = new DshConfig(this);
        client = new DshClient(this);
        kodi = new KodiRpc(cfg.getKodiHost());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        startHttp();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignore) {}
        client.dispose();
        pool.shutdown();
        super.onDestroy();
    }

    @Override
    public android.os.IBinder onBind(Intent intent) { return null; }

    // ── HTTP ──

    private void startHttp() {
        pool.submit(() -> {
            try {
                server = new ServerSocket();
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(cfg.getPort()));
                Log.i(TAG, "dsh http listening on " + cfg.getPort());
                while (running) {
                    Socket s = server.accept();
                    pool.submit(() -> handle(s));
                }
            } catch (Exception e) {
                Log.e(TAG, "http server died", e);
            }
        });
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(20000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = s.getOutputStream();

            String requestLine = in.readLine();
            if (requestLine == null) { s.close(); return; }
            String[] parts = requestLine.split(" ");
            String method = parts[0], target = parts.length > 1 ? parts[1] : "/";

            // headers
            int contentLen = 0;
            String line;
            String contentType = "";
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                String lower = line.toLowerCase();
                if (lower.startsWith("content-length:")) contentLen = Integer.parseInt(line.substring(15).trim());
                if (lower.startsWith("content-type:")) contentType = line.substring(13).trim();
            }

            // body
            String body = "";
            if (contentLen > 0 && contentLen < 4 * 1024 * 1024) {
                char[] buf = new char[contentLen];
                int read = 0;
                while (read < contentLen) {
                    int n = in.read(buf, read, contentLen - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read);
            }

            String path = target;
            String query = "";
            int qi = target.indexOf('?');
            if (qi >= 0) {
                path = target.substring(0, qi);
                query = target.substring(qi + 1);
            }

            String resp = route(method, path, query, body, contentType);
            byte[] data = resp.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                    + (path.endsWith(".html") || path.equals("/") || path.equals("/chat")
                        ? "Content-Type: text/html; charset=utf-8\r\n" : "")
                    + "Content-Length: " + data.length + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(data);
            out.flush();
            s.close();
        } catch (Exception e) {
            try { s.close(); } catch (IOException ignore) {}
        }
    }

    private String route(String method, String path, String query, String body, String contentType) {
        switch (path) {
            case "/health":
                return "{\"ok\":true,\"version\":\"1.0\"}";
            case "/setup": {
                // 投送配置落地: {provider, baseUrl, apiKey, model, kodiHost?, mediaServer?}
                try {
                    JSONObject j = new JSONObject(body);
                    JSONObject ai = j.optJSONObject("ai");
                    if (ai != null) {
                        cfg.setAi(
                                ai.optString("provider", "custom"),
                                ai.optString("baseUrl"),
                                ai.optString("apiKey"),
                                ai.optString("model"));
                        cfg.setPaired(true);
                    }
                    if (j.has("kodiHost")) cfg.setKodiHost(j.optString("kodiHost"));
                    if (j.has("mediaServer")) cfg.setMediaServer(j.optString("mediaServer"));
                    return "{\"ok\":true}";
                } catch (Exception e) {
                    return err(400, "bad json: " + e.getMessage());
                }
            }
            case "/": {
                String token = param(query, "t");
                if (!cfg.getPairToken().isEmpty() && token != null && token.equals(cfg.getPairToken())) {
                    return PAIR_PAGE;
                }
                if (cfg.isPaired()) return "{\"ok\":true,\"msg\":\"paired. open /chat\"}";
                return "{\"ok\":false,\"msg\":\"scan QR on TV to pair\"}";
            }
            case "/pair": {
                if (!"POST".equals(method)) return err(405, "POST only");
                try {
                    JSONObject j = new JSONObject(body);
                    // token 校验(若已发 token)
                    String t = j.optString("token", "");
                    if (!cfg.getPairToken().isEmpty() && !t.equals(cfg.getPairToken())) {
                        return err(403, "token mismatch");
                    }
                    cfg.setAi(
                            j.optString("provider", "custom"),
                            j.optString("baseUrl"),
                            j.optString("apiKey"),
                            j.optString("model"));
                    if (j.has("kodiHost")) cfg.setKodiHost(j.optString("kodiHost"));
                    if (j.has("mediaServer")) cfg.setMediaServer(j.optString("mediaServer"));
                    cfg.setPaired(true);
                    // 广播配对完成 → PairActivity 刷新
                    Intent pairDone = new Intent("com.harmony.dsh.PAIRED");
                    sendBroadcast(pairDone);
                    return "{\"ok\":true,\"msg\":\"configured\"}";
                } catch (Exception e) {
                    return err(400, "bad json: " + e.getMessage());
                }
            }
            case "/chat":
                return cfg.isPaired() ? CHAT_PAGE : "{\"ok\":false,\"msg\":\"not paired\"}";
            case "/api/chat": {
                if (!"POST".equals(method)) return err(405, "POST only");
                if (!cfg.isPaired()) return err(403, "not paired");
                try {
                    JSONObject j = new JSONObject(body);
                    String text = j.optString("text");
                    if (text.isEmpty()) return err(400, "text required");
                    // 同步等待回合(最多 5 分钟; 电视场景手机端显示"执行中")
                    final List<String> steps = new ArrayList<>();
                    final String[] reply = {null};
                    final String[] error = {null};
                    final Object done = new Object();
                    client.chat(text, new DshClient.ChatListener() {
                        @Override public void onReply(String r) { reply[0] = r; synchronized (done) { done.notifyAll(); } }
                        @Override public void onStep(String s) { steps.add(s); }
                        @Override public void onError(String e) { error[0] = e; synchronized (done) { done.notifyAll(); } }
                    });
                    long deadline = System.currentTimeMillis() + 300000;
                    synchronized (done) {
                        while (reply[0] == null && error[0] == null && System.currentTimeMillis() < deadline) {
                            done.wait(1000);
                        }
                    }
                    JSONObject out = new JSONObject();
                    if (error[0] != null) out.put("error", error[0]);
                    else if (reply[0] != null) out.put("reply", reply[0]);
                    else out.put("error", "timeout");
                    out.put("steps", new org.json.JSONArray(steps));
                    return out.toString();
                } catch (Exception e) {
                    return err(500, e.getMessage());
                }
            }
            case "/api/status": {
                try {
                    JSONObject out = new JSONObject();
                    out.put("paired", cfg.isPaired());
                    out.put("provider", cfg.getProvider());
                    out.put("model", cfg.getModel());
                    out.put("baseUrl", cfg.getBaseUrl().replaceAll("(://[^/]+).*", "$1"));
                    out.put("engineReady", client != null);
                    JSONObject ai = new JSONObject();
                    ai.put("configured", cfg.isAiConfigured());
                    out.put("ai", ai);
                    out.put("kodi", kodi.getActivePlayers());
                    return out.toString();
                } catch (Exception e) {
                    return err(500, e.getMessage());
                }
            }
            case "/api/kodi": {
                if (!cfg.isPaired()) return err(403, "not paired");
                try {
                    JSONObject j = new JSONObject(body);
                    return kodi.call(j.optString("method"), j.optString("params", "{}"));
                } catch (Exception e) {
                    return err(400, e.getMessage());
                }
            }
            case "/api/task": {
                if (!cfg.isPaired()) return err(403, "not paired");
                // 任务转发配套媒体服务(下载/刮削)；未配置则明确报错
                try {
                    JSONObject j = new JSONObject(body);
                    String type = j.optString("type", "scrape");
                    JSONObject task = new JSONObject();
                    task.put("type", type);
                    task.put("title", j.optString("title"));
                    task.put("query", j.optString("query", j.optString("title")));
                    task.put("magnet", j.optString("magnet", ""));
                    String server = cfg.getMediaServer();
                    if (server == null || server.trim().isEmpty()) {
                        return err(400, "media server not configured");
                    }
                    String result = httpPostJson(server.replaceAll("/+$", "") + "/scanner/task", task.toString());
                    return result == null ? err(502, "media server unreachable") : result;
                } catch (Exception e) {
                    return err(500, e.getMessage());
                }
            }
            case "/api/describe": {
                DshAccessibilityService a11y = DshAccessibilityService.get();
                if (a11y == null) return err(503, "a11y not enabled");
                return a11y.describe();
            }
            case "/api/device": {
                if (!"POST".equals(method)) return err(405, "POST only");
                DshAccessibilityService a11y = DshAccessibilityService.get();
                if (a11y == null) return err(503, "a11y not enabled");
                return a11y.execute(body);
            }
            default:
                return err(404, "not found");
        }
    }

    // ── helpers ──

    private String httpPostJson(String url, String json) {
        try {
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(30000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(json.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (is == null) return null;
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = is.read(b)) > 0) buf.write(b, 0, n);
            is.close();
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.w(TAG, "httpPostJson " + url + ": " + e.getMessage());
            return null;
        }
    }

    private static String param(String query, String key) {
        if (query == null) return null;
        for (String p : query.split("&")) {
            int eq = p.indexOf('=');
            if (eq > 0 && p.substring(0, eq).equals(key)) return p.substring(eq + 1);
        }
        return null;
    }

    private static String err(int code, String msg) {
        return "{\"error\":{\"code\":" + code + ",\"message\":\"" + msg.replace("\"", "'") + "\"}}";
    }

    // ── 页面 ──

    private static final String PAIR_PAGE = """
            <!DOCTYPE html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Harmony DSH 配置</title>
            <style>
              body{font-family:-apple-system,sans-serif;background:#101010;color:#eee;margin:0;padding:24px;max-width:520px}
              h1{font-size:22px} label{display:block;margin-top:16px;font-size:14px;color:#aaa}
              input{width:100%;box-sizing:border-box;padding:12px;font-size:16px;border-radius:8px;border:1px solid #333;background:#1a1a1a;color:#fff;margin-top:6px}
              button{width:100%;padding:14px;font-size:17px;border-radius:8px;border:0;background:#e73;margin-top:24px;color:#fff}
              .ok{color:#5c5;margin-top:16px}
            </style></head><body>
            <h1>🛰 Harmony DSH 配置</h1>
            <p style="color:#888;font-size:13px">电视 AI 助手 — 配置你的 AI 服务商。Key 只存电视本机,不外传。</p>
            <form id="f">
            <label>服务
            <select id="provider" style="width:100%;padding:12px;font-size:16px;border-radius:8px;border:1px solid #333;background:#1a1a1a;color:#fff;margin-top:6px">
              <option value="deepseek">DeepSeek</option>
              <option value="openai">OpenAI 兼容</option>
              <option value="local">内网(自定义)</option>
            </select></label>
            <label>端点 Base URL<input id="baseUrl" placeholder="https://api.deepseek.com/v1" value="https://api.deepseek.com/v1"></label>
            <label>API Key<input id="apiKey" type="password" placeholder="sk-..."></label>
            <label>模型<input id="model" placeholder="deepseek-chat" value="deepseek-chat"></label>
            <label>Kodi 地址(可选)<input id="kodiHost" placeholder="127.0.0.1:8080" value="127.0.0.1:8080"></label>
            <label>媒体服务器(可选,留空则纯本地)<input id="mediaServer" placeholder="http://your-host:8099" value=""></label>
            <button type="submit">保存并配对</button>
            </form>
            <div class="ok" id="ok"></div>
            <script>
            document.getElementById('f').onsubmit = async (e) => {
              e.preventDefault();
              const t = new URLSearchParams(location.search).get('t') || '';
              const body = {
                provider: document.getElementById('provider').value,
                baseUrl: document.getElementById('baseUrl').value,
                apiKey: document.getElementById('apiKey').value,
                model: document.getElementById('model').value,
                kodiHost: document.getElementById('kodiHost').value,
                mediaServer: document.getElementById('mediaServer').value,
                token: t
              };
              const r = await fetch('/pair', {method:'POST', body: JSON.stringify(body)});
              const j = await r.json();
              document.getElementById('ok').textContent = j.ok ? '✓ 配置完成,电视已配对。正在跳转对话页…' : ('失败: ' + (j.error ? j.error.message : 'unknown'));
              if (j.ok) setTimeout(() => location.href = '/chat', 1200);
            };
            </script></body></html>
            """;

    private static final String CHAT_PAGE = """
            <!DOCTYPE html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Harmony DSH</title>
            <style>
              body{font-family:-apple-system,sans-serif;background:#101010;color:#eee;margin:0;display:flex;flex-direction:column;height:100vh}
              #h{padding:14px 18px;border-bottom:1px solid #222;font-size:16px}
              #chat{flex:1;overflow-y:auto;padding:16px}
              .m{margin:10px 0;padding:12px 14px;border-radius:12px;max-width:85%;white-space:pre-wrap;font-size:15px;line-height:1.5}
              .u{background:#2a2d35;align-self:flex-end;margin-left:auto}
              .a{background:#1c2229}
              .s{color:#8a8;font-size:12px;padding:2px 14px}
              #f{display:flex;padding:12px;border-top:1px solid #222}
              #i{flex:1;padding:12px;font-size:16px;border-radius:20px;border:1px solid #333;background:#1a1a1a;color:#fff}
              #b{margin-left:8px;padding:12px 18px;font-size:16px;border-radius:20px;border:0;background:#e73;color:#fff}
              .busy{color:#c73;font-size:13px;text-align:center;padding:6px}
            </style></head><body>
            <div id="h">🛰 Harmony DSH · 电视 AI 助手</div>
            <div id="chat"><div class="m a">已连接电视。可以说「搜索一部科幻片」「暂停播放」「继续刮削海报」「下载 xxx」。</div></div>
            <div id="busy" class="busy" style="display:none">思考/执行中…</div>
            <form id="f"><input id="i" placeholder="输入指令" autocomplete="off"><button id="b">发送</button></form>
            <script>
            const chat = document.getElementById('chat');
            function add(cls, text) {
              const d = document.createElement('div');
              d.className = 'm ' + cls; d.textContent = text;
              chat.appendChild(d); chat.scrollTop = chat.scrollHeight;
              return d;
            }
            document.getElementById('f').onsubmit = async (e) => {
              e.preventDefault();
              const input = document.getElementById('i');
              const text = input.value.trim(); if (!text) return;
              input.value = ''; add('u', text);
              document.getElementById('busy').style.display = 'block';
              try {
                const r = await fetch('/api/chat', {method:'POST', body: JSON.stringify({text})});
                const j = await r.json();
                if (j.steps && j.steps.length) j.steps.forEach(s => add('s', '⚙ ' + s));
                if (j.reply) add('a', j.reply);
                else if (j.error) add('a', '⚠ ' + j.error);
              } catch (err) { add('a', '⚠ ' + err); }
              document.getElementById('busy').style.display = 'none';
            };
            </script></body></html>
            """;
}
