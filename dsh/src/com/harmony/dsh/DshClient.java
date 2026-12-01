package com.harmony.dsh;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * DshClient — 对话编排器: QuickJS harness 引擎生命周期 + 会话 + 消息循环。
 *
 * 流程(复用 EyeMouMind HarnessEngine 协议):
 *   init({providers, defaultProvider, defaultModel, cwd, capabilities})
 *   createSession({}) → chat({text}) → ChatOutcome{text, reason, details}
 * settle 事件即 chat 完成信号 — 与 EyeMouMind 相同的轮询/drain 模型,
 * 但本实现为电视单会话常驻: chat 的 Promise settle 由 drain 排水驱动。
 */
public final class DshClient implements HarnessEngine.EventListener {
    private static final String TAG = "HarmonyDsh";

    public interface ChatListener {
        void onReply(String reply);
        void onStep(String step);
        void onError(String err);
    }

    final DshConfig cfg;
    private final Context ctx;
    private final DshFetchClient fetcher;
    private final DshTimerBridge timers;
    private HarnessEngine engine;

    private String sessionId = null;
    private volatile boolean initializing = false;
    private final Object initLock = new Object();

    // 在途 chat 的 settle 捕获(单会话串行)
    private final ConcurrentLinkedQueue<String> stepQueue = new ConcurrentLinkedQueue<>();

    private final AtomicLong logSeq = new AtomicLong();

    public DshClient(Context context) {
        this.ctx = context;
        this.cfg = new DshConfig(context);
        this.fetcher = new DshFetchClient();
        this.timers = new DshTimerBridge();
    }

    DshConfig cfg() { return cfg; }

    /** 引擎懒启动: 首次对话时 boot + init + createSession */
    private boolean ensureEngine() {
        synchronized (initLock) {
            if (engine != null && engine.isReady()) return true;
            if (initializing) return false;
            if (!cfg.isAiConfigured()) return false;
            initializing = true;
            try {
                if (engine != null) { engine.dispose(); engine = null; }

                File sandbox = new File(ctx.getDir("dsh", Context.MODE_PRIVATE), "workspace");
                engine = new HarnessEngine(ctx, sandbox, fetcher, timers);
                engine.setListener(this);
                engine.setDeviceHandler(this::handleDeviceCall);
                hookSettle(engine);

                String harnessJs = loadHarnessJs();
                String envJson = "{\"HARNESS_KEY_" + cfg.getProvider().toUpperCase() + "\":\"" + cfg.getApiKey() + "\"}";
                engine.boot(harnessJs, envJson);

                // init
                JSONObject initArg = new JSONObject();
                JSONArray providers = new JSONArray();
                JSONObject profile = new JSONObject(cfg.aiProfileJson());
                providers.put(profile);
                initArg.put("providers", providers);
                initArg.put("defaultProvider", cfg.getProvider());
                initArg.put("defaultModel", cfg.getModel());
                initArg.put("cwd", sandbox.getAbsolutePath());
                // 电视能力清单: fs/web/todo + 设备操控(对齐 harness DeviceToolsPlugin)。
                // P0-4: device 族已由 handleDeviceCall 接线，暴露给模型真正可用。
                // 注意 'terminal'/'run_script' 宿主未实现，不暴露（否则模型调用必失败）。
                initArg.put("capabilities", new JSONArray()
                        .put("todo").put("fs").put("web_fetch").put("search").put("ask_user")
                        .put("device"));

                HarnessEngine.CallResult r = engine.callFunc("init", initArg.toString());
                if (r.error != null) throw new IllegalStateException("init failed: " + r.error);
                // init 是 async — settle 通过 drain 到来; 简化: 等待首个 settle
                waitForSettle(30000);

                // createSession
                lastSettle = null;
                HarnessEngine.CallResult r2 = engine.callFunc("createSession", "{}");
                if (r2.error != null) throw new IllegalStateException("createSession failed: " + r2.error);
                waitForSettle(15000);

                Log.i(TAG, "dsh engine ready");
                return true;
            } catch (Exception e) {
                Log.e(TAG, "engine boot failed", e);
                engine = null;
                return false;
            } finally {
                initializing = false;
            }
        }
    }

    /**
     * P0-4: 设备能力桥 — 把 harness 的 __deviceCall(op,args) 路由到电视本地能力。
     * 返回 {"ok":true,...} 或 {"ok":false,"error":...}，由 HarnessEngine 回投 JS Promise。
     * op 命名对齐 harness DeviceToolsPlugin 风格（点分命名空间）。
     */
    private String handleDeviceCall(String op, JSONObject args) {
        try {
            // 电视管家能力自述：让模型知道它能操控什么
            if (op.equals("device_capabilities_query") || op.equals("device.describe")) {
                JSONObject r = new JSONObject();
                r.put("ok", true);
                r.put("device", "android-tv");
                r.put("capabilities", new JSONArray()
                        .put("kodi.playPause").put("kodi.stop").put("kodi.seek")
                        .put("kodi.volume").put("kodi.search").put("kodi.scanLibrary")
                        .put("kodi.nowPlaying").put("input.key").put("screen.describe"));
                return r.toString();
            }
            // Kodi 播放控制
            if (op.startsWith("kodi.")) {
                KodiRpc kodi = new KodiRpc(cfg.getKodiHost());
                String result;
                switch (op) {
                    case "kodi.playPause": result = kodi.playPause(); break;
                    case "kodi.stop": result = kodi.stop(); break;
                    case "kodi.seek": result = kodi.seek(args.optString("value", "0")); break;
                    case "kodi.volume": result = kodi.setVolume(args.optInt("percent", 50)); break;
                    case "kodi.search": result = kodi.searchMovies(args.optString("query", "")); break;
                    case "kodi.scanLibrary": result = kodi.scanLibrary(); break;
                    case "kodi.nowPlaying": result = kodi.getNowPlaying(); break;
                    default: return errJson("unknown kodi op: " + op);
                }
                // KodiRpc.call 返回原始 JSON-RPC 结果；统一包成 ok 信封
                JSONObject r = new JSONObject();
                r.put("ok", true);
                try { r.put("result", new JSONObject(result)); }
                catch (Exception ignore) { r.put("result", result); }
                return r.toString();
            }
            // 按键注入 / 屏幕描述（无障碍）
            if (op.equals("input.key") || op.equals("screen.describe")) {
                DshAccessibilityService a11y = DshAccessibilityService.get();
                if (a11y == null) return errJson("accessibility service not active");
                JSONObject action = new JSONObject();
                if (op.equals("screen.describe")) {
                    action.put("action", "describe");
                } else {
                    action.put("action", "key");
                    action.put("key", args.optString("key", "BACK"));
                }
                return a11y.execute(action.toString());
            }
            return errJson("unsupported device op: " + op);
        } catch (Exception e) {
            return errJson(String.valueOf(e.getMessage()));
        }
    }

    private static String errJson(String msg) {
        try { return new JSONObject().put("ok", false).put("error", msg).toString(); }
        catch (Exception e) { return "{\"ok\":false,\"error\":\"device error\"}"; }
    }

    /** settle 等待: chat 调用的 Promise settle 经 drain 上行(此实现以短轮询驱动) */
    private void waitForSettle(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (lastSettle != null) return;
            // 轻触发 drain: engine 每次调用/回投都会 drain; 空转时 timer fire 也会
            try { Thread.sleep(100); } catch (InterruptedException e) { return; }
        }
    }

    /** 发起对话(异步; 回调在调用线程) */
    public void chat(String text, ChatListener listener) {
        if (!ensureEngine()) {
            listener.onError("AI 未配置 — 请手机扫码或访问 http://" + lanIp() + ":" + cfg.getPort() + " 配置");
            return;
        }
        new Thread(() -> {
            try {
                lastSettle = null;
                JSONObject arg = new JSONObject();
                arg.put("text", text);
                HarnessEngine.CallResult r = engine.callFunc("chat", arg.toString());
                if (r.error != null) {
                    listener.onError(r.error);
                    return;
                }
                if (!r.isAsync) {
                    // 同步返回(不该发生, chat 是 async)
                    deliverOutcome(r.resultJson, listener);
                    return;
                }
                // 等 settle
                long deadline = System.currentTimeMillis() + 300000; // 5min
                while (System.currentTimeMillis() < deadline && lastSettle == null) {
                    // 排空步骤队列
                    String step;
                    while ((step = stepQueue.poll()) != null) listener.onStep(step);
                    try { Thread.sleep(150); } catch (InterruptedException e) { break; }
                }
                String step;
                while ((step = stepQueue.poll()) != null) listener.onStep(step);
                if (lastSettle != null) {
                    String json = lastSettle.optString(3, "null");
                    deliverOutcome(json, listener);
                } else {
                    listener.onError("超时无响应");
                }
            } catch (Exception e) {
                listener.onError(String.valueOf(e.getMessage()));
            }
        }, "dsh-chat").start();
    }

    private void deliverOutcome(String json, ChatListener listener) {
        try {
            JSONObject outcome = new JSONObject(json);
            String text = outcome.optString("text", "");
            if (text.isEmpty()) {
                JSONObject reason = outcome.optJSONObject("reason");
                if (reason != null) text = "(无输出: " + reason.optString("kind", "unknown") + ")";
            }
            listener.onReply(text);
        } catch (Exception e) {
            listener.onReply(json);
        }
    }

    // ── EventListener: engine emit 事件 ──

    @Override
    public void onEvent(String type, JSONObject data) {
        switch (type) {
            case "chat":
            case "log-reset":
                // chat 完成也会 emit('chat',...) — 双保险
                break;
            case "assistant/message":
                // 流式 assistant 文本(节流后) — 电视端不必逐 token 刷新
                break;
            case "tool/call":
                stepQueue.add("调用工具 " + data.optString("name", "?"));
                break;
            case "tool/result":
                break;
            default:
                Log.d(TAG, "event: " + type);
        }
    }

    @Override
    public void onLog(String line) {
        if (logSeq.incrementAndGet() < 50) {
            Log.d(TAG, "[js] " + line.trim());
        }
    }

    // settle 捕获通道: engine dispatchEvent settle → observer → lastSettle
    volatile JSONArray lastSettle;

    private void hookSettle(HarnessEngine e) {
        e.setSettleObserver(ev -> {
            lastSettle = ev;
            // settle 后需要一次 drain 推进后续微任务
        });
    }

    public String lanIp() {
        return new IpUtil().lanIp();
    }

    private String loadHarnessJs() throws Exception {
        java.io.InputStream in = ctx.getAssets().open("harness.js");
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) buf.write(b, 0, n);
        in.close();
        return new String(buf.toByteArray(), "UTF-8");
    }

    private static final class IpUtil {
        String lanIp() {
            try {
                java.util.Enumeration<java.net.NetworkInterface> nis = java.net.NetworkInterface.getNetworkInterfaces();
                while (nis.hasMoreElements()) {
                    java.net.NetworkInterface ni = nis.nextElement();
                    if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                    java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                    while (addrs.hasMoreElements()) {
                        java.net.InetAddress a = addrs.nextElement();
                        if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                            String ip = a.getHostAddress();
                            if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) return ip;
                        }
                    }
                }
            } catch (Exception ignore) {}
            return "127.0.0.1";
        }
    }

    public void dispose() {
        if (engine != null) engine.dispose();
        fetcher.dispose();
        timers.cancelAll();
    }
}
