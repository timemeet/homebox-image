package com.harmony.dsh;

import android.content.Context;
import android.util.Log;

import com.whl.quickjs.android.QuickJSLoader;
import com.whl.quickjs.wrapper.JSCallFunction;
import com.whl.quickjs.wrapper.JSObject;
import com.whl.quickjs.wrapper.QuickJSContext;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

/**
 * HarnessEngine — QuickJS 上跑 Harness 框架打包的 harness.js(整链复用)。
 *
 * 协议(与 EyeMouMind HarnessClient 逐位对齐):
 *  - boot: setGlobal(__HARNESS_CWD/__HARNESS_ENV) + __harnessFsCall 同步桥
 *          → EVENT_GLUE → CONSOLE_SHIM → harness.js → PROCESS_TAKEOVER → PROBE → BOOTSTRAP_CALL
 *  - 调用: __harnessCall(name, jsonArgs) → {sync,resultJson} | callId(async)
 *  - 上行: __emmQueue 事件(fetchStart/emit/log/timer/settle) 每次 eval 后 drain
 *  - fetch 桥: __harnessOnFetchHeaders/Chunk/Done/Fail 回投
 *
 * 线程模型: QuickJS 单线程 executor 串行; async settle 由 drain 拉取。
 */
public final class HarnessEngine implements DshFetchClient.FetchCallback {
    private static final String TAG = "HarmonyDsh";

    public interface EventListener {
        void onEvent(String type, JSONObject data);
        void onLog(String line);
    }

    /** P0-4: 设备能力处理器 — 把 __deviceCall 的 op 路由到电视本地能力。
     *  返回 JSON 结果字符串（形如 {"ok":true,...} 或 {"ok":false,"error":...}）。 */
    public interface DeviceHandler {
        String handle(String op, JSONObject args);
    }
    private volatile DeviceHandler deviceHandler;
    public void setDeviceHandler(DeviceHandler h) { this.deviceHandler = h; }

    private final Context ctx;
    private final File sandboxRoot;
    private final DshFetchClient fetcher;
    private final DshTimerBridge timers;
    private EventListener listener;

    private final ExecutorService jsExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dsh-quickjs");
        t.setDaemon(true);
        return t;
    });

    private QuickJSContext context;
    private JSObject global;
    private volatile boolean booted = false;
    private final ConcurrentHashMap<String, java.util.function.Function<String, String>> syncCallbacks = new ConcurrentHashMap<>();
    /** settle 观察器: DshClient 挂接, 捕获 async 调用完成 */
    public interface SettleObserver { void onSettle(org.json.JSONArray ev); }
    private volatile SettleObserver settleObserver;
    public void setSettleObserver(SettleObserver o) { this.settleObserver = o; }

    // JS 回调句柄(在 JS 线程内调用)
    private JSCallFunction fetchStartFn;
    private JSCallFunction emitFn;
    private JSCallFunction stdoutFn;
    private JSCallFunction stderrFn;

    public HarnessEngine(Context context, File sandboxRoot, DshFetchClient fetcher, DshTimerBridge timers) {
        this.ctx = context;
        this.sandboxRoot = sandboxRoot;
        this.fetcher = fetcher;
        this.timers = timers;
        if (!sandboxRoot.exists()) sandboxRoot.mkdirs();
        fetcher.setCallback(this);
    }

    public void setListener(EventListener l) { this.listener = l; }

    // ── boot ──

    public void boot(String harnessJs, String envJson) throws Exception {
        QuickJSLoader.init();
        runOnJs(() -> {
            QuickJSContext qjs = QuickJSContext.create();
            context = qjs;
            global = qjs.getGlobalObject();
            return null;
        });

        // 同步 fs 桥
        syncCallbacks.put("__harnessFsCall", this::fsCall);

        runOnJs(() -> {
            global.setProperty("__HARNESS_CWD", sandboxRoot.getAbsolutePath());
            global.setProperty("__HARNESS_ENV", envJson == null ? "{}" : envJson);
            global.setProperty("__harnessFsCall", (JSCallFunction) args -> {
                Object a0 = args.length > 0 ? args[0] : "{}";
                return fsCall(String.valueOf(a0));
            });
            return null;
        });

        evalOrThrow(DshGlueJs.EVENT_GLUE, "event glue");
        evalOrThrow(DshGlueJs.CONSOLE_SHIM, "console shim");
        evalOrThrow(harnessJs, "harness.js");
        evalOrThrow(DshGlueJs.PROCESS_TAKEOVER, "process takeover");

        String probe = runOnJs(() -> (String) context.evaluate(DshGlueJs.PROBE, "probe"));
        if (probe == null || !probe.contains("\"final\":true")) {
            throw new IllegalStateException("createEngine probe failed: " + probe);
        }
        evalOrThrow(DshGlueJs.BOOTSTRAP_CALL, "bootstrapCall");
        booted = true;
        drainEvents();
        Log.i(TAG, "harness booted, sandbox=" + sandboxRoot);
    }

    public boolean isReady() { return booted; }

    // ── 调用 ──

    /** 异步调用: 返回 callId; settle 后通过 drain 拉结果。同步调用直接返回结果。 */
    public CallResult callFunc(String funcName, String jsonArgs) {
        if (!booted) return CallResult.error("engine not ready");
        try {
            String argsLiteral = jsonArgs == null ? "null" : jsonLiteral(jsonArgs);
            String expr = "JSON.stringify(globalThis.__harnessCall('" + funcName + "', " + argsLiteral + "))";
            Object raw = runOnJs(() -> {
                Object r = context.evaluate(expr, "call");
                drainEvents();
                return r;
            });
            if (raw == null) return CallResult.error("js eval failed");
            String t = String.valueOf(raw).trim();
            // P0-1: 对齐上游 HarnessClient.parseEnvelope —— async 调用返回裸 callId(数字)，
            // 必须先按数字解析；只有非数字才当 JSON 信封。原实现直接 new JSONObject("5") 抛异常。
            Long callId = parseCallId(t);
            if (callId != null) return CallResult.async(callId);
            try {
                JSONObject env = new JSONObject(t);
                String err = env.optString("error", null);
                if (err != null && !err.isEmpty()) return CallResult.error(err);
                if (env.optBoolean("sync")) {
                    return CallResult.sync(env.optString("resultJson", "null"));
                }
                return CallResult.async(env.optLong("callId", -1));
            } catch (Exception pe) {
                return CallResult.error("envelope parse failed: " + t);
            }
        } catch (Exception e) {
            Log.e(TAG, "callFunc " + funcName, e);
            return CallResult.error(e.toString());
        }
    }

    /** 裸 callId 判定：纯十进制整数（可带正负号）→ Long；否则 null。对齐上游 toLongOrNull。 */
    private static Long parseCallId(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            if (s.matches("[+-]?\\d+")) return Long.valueOf(s);
        } catch (NumberFormatException ignore) {}
        return null;
    }

    public static final class CallResult {
        public final boolean isAsync;
        public final long callId;
        public final String resultJson;
        public final String error;
        private CallResult(boolean a, long id, String r, String e) {
            isAsync = a; callId = id; resultJson = r; error = e;
        }
        public static CallResult sync(String r) { return new CallResult(false, -1, r, null); }
        public static CallResult async(long id) { return new CallResult(true, id, null, null); }
        public static CallResult error(String e) { return new CallResult(false, -1, null, e); }
    }

    // ── 事件排水 ──

    private void drainEvents() {
        try {
            Object drained = context.evaluate("globalThis.__emmDrain ? globalThis.__emmDrain() : '[]'", "drain");
            if (drained == null) return;
            String json = String.valueOf(drained);
            org.json.JSONArray events = new org.json.JSONArray(json);
            for (int i = 0; i < events.length(); i++) {
                org.json.JSONArray ev = events.getJSONArray(i);
                dispatchEvent(ev);
            }
        } catch (Throwable t) {
            // drain 失败不阻断
        }
    }

    private void dispatchEvent(org.json.JSONArray ev) {
        try {
            String kind = ev.optString(0);
            switch (kind) {
                case "emit": {
                    String ej = ev.optString(1);
                    if (listener != null) {
                        try {
                            JSONObject o = new JSONObject(ej);
                            listener.onEvent(o.optString("type", "unknown"), o);
                        } catch (Exception ignore) {}
                    }
                    break;
                }
                case "log": {
                    String stream = ev.optString(1, "");
                    String chunk = ev.optString(2, "");
                    if (listener != null) listener.onLog((stream.equals("stderr") ? "[E] " : "") + chunk);
                    break;
                }
                case "fetchStart": {
                    long id = Long.parseLong(ev.optString(1));
                    String reqJson = ev.optString(2);
                    fetcher.startFetch(id, reqJson);
                    break;
                }
                case "timer": {
                    long id = Long.parseLong(ev.optString(1));
                    long ms = (long) ev.optDouble(2, 0);
                    timers.schedule(id, ms, () -> {
                        runOnJsQuiet(() -> {
                            context.evaluate("globalThis.__harnessTimerFire(" + id + ")", "timerFire");
                            drainEvents();
                            return null;
                        });
                    });
                    break;
                }
                case "timerCancel": {
                    long id = Long.parseLong(ev.optString(1));
                    timers.cancel(id);
                    break;
                }
                case "settle": {
                    // async 调用完成: 通知观察器(DshClient 单会话串行消费)
                    if (settleObserver != null) {
                        settleObserver.onSettle(ev);
                    }
                    Log.d(TAG, "settle " + ev.optString(1));
                    break;
                }
                case "deviceCall": {
                    // P0-4: harness.js 的 __deviceCall(op,args) → __harnessDeviceCall(requestJson)
                    // → 本事件。必须异步执行设备操作，再回调 JS 的 __harnessOnDeviceResult
                    // 才能让工具的 Promise settle（否则模型调用 device_* 永久挂起）。
                    final String id = ev.optString(1);
                    final String requestJson = ev.optString(2);
                    new Thread(() -> {
                        boolean ok = false;
                        String result = "{\"error\":\"device handler unavailable\"}";
                        try {
                            JSONObject req = new JSONObject(requestJson);
                            String op = req.optString("op");
                            JSONObject args = req.optJSONObject("args");
                            if (args == null) args = new JSONObject();
                            DeviceHandler h = deviceHandler;
                            if (h != null) {
                                result = h.handle(op, args);
                                JSONObject r = new JSONObject(result);
                                ok = !r.optBoolean("error") && (r.optBoolean("ok") || !r.has("ok"));
                            }
                        } catch (Exception e) {
                            result = "{\"error\":" + jsonLiteral(String.valueOf(e.getMessage())) + "}";
                        }
                        final boolean fOk = ok;
                        final String fResult = result;
                        runOnJsQuiet(() -> {
                            context.evaluate("__harnessOnDeviceResult(" + jsonLiteral(id) + ","
                                    + fOk + "," + jsonLiteral(fResult) + ")", "deviceResult");
                            drainEvents();
                            return null;
                        });
                    }, "dsh-device-" + id).start();
                    break;
                }
                default:
                    Log.d(TAG, "emm event: " + kind);
            }
        } catch (Exception e) {
            Log.w(TAG, "dispatchEvent", e);
        }
    }

    // ── fetch 回投(DshFetchClient.FetchCallback) ──

    @Override
    public void onFetchHeaders(final long id, final int status, final String headersJson) {
        runOnJsQuiet(() -> {
            context.evaluate("__harnessOnFetchHeaders(" + id + "," + status + "," + jsonLiteral(headersJson) + ")", "fh");
            drainEvents();
            return null;
        });
    }

    @Override
    public void onFetchChunk(final long id, final String chunkText) {
        runOnJsQuiet(() -> {
            context.evaluate("__harnessOnFetchChunk(" + id + "," + jsonLiteral(chunkText) + ")", "fc");
            drainEvents();
            return null;
        });
    }

    @Override
    public void onFetchDone(final long id) {
        runOnJsQuiet(() -> {
            context.evaluate("__harnessOnFetchDone(" + id + ")", "fd");
            drainEvents();
            return null;
        });
    }

    @Override
    public void onFetchFail(final long id, final String error) {
        runOnJsQuiet(() -> {
            context.evaluate("__harnessOnFetchFail(" + id + "," + jsonLiteral(error) + ")", "ff");
            drainEvents();
            return null;
        });
    }

    // ── fs 同步桥(沙箱) ──

    /**
     * P0-2: 与上游 host-bridge.js fs shim 逐位对齐。
     * 契约（host-bridge.js:911-1147）：
     *  - 每个成功结果必须带 ok:true；失败带 error（可空）
     *  - readFile text:true → data=文本本身；text:false → data=真 base64
     *  - writeFile base64:true → data 是 base64，需解码后写
     *  - exists → {ok,exists}；readdir → {ok,entries:[{name,isDir}|string]}
     *  - stat → {ok,size,mtimeMs,isDir}；mkdir recursive；rm recursive/force；rename path→newPath
     */
    private String fsCall(String reqJson) {
        JSONObject out = new JSONObject();
        try {
            JSONObject req = new JSONObject(reqJson);
            String op = req.optString("op");
            String path = req.optString("path");
            File f = sandboxFile(path);

            switch (op) {
                case "exists": {
                    out.put("ok", true);
                    out.put("exists", f.exists());
                    break;
                }
                case "readFile": {
                    if (!f.exists() || !f.isFile()) return fsErr("ENOENT: " + path);
                    byte[] data = readAll(f);
                    out.put("ok", true);
                    boolean text = req.optBoolean("text", false);
                    if (text) {
                        out.put("data", new String(data, StandardCharsets.UTF_8));
                    } else {
                        out.put("data", base64Encode(data));
                    }
                    break;
                }
                case "writeFile": {
                    String dataStr = req.optString("data", "");
                    byte[] data = req.optBoolean("base64", false)
                            ? base64Decode(dataStr) : dataStr.getBytes(StandardCharsets.UTF_8);
                    File parent = f.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        return fsErr("EACCES: cannot mkdir " + parent);
                    }
                    writeAll(f, data);
                    out.put("ok", true);
                    out.put("bytes", data.length);
                    break;
                }
                case "stat": {
                    if (!f.exists()) return fsErr("ENOENT: " + path);
                    out.put("ok", true);
                    out.put("size", f.length());
                    out.put("mtimeMs", f.lastModified());
                    out.put("isDir", f.isDirectory());
                    break;
                }
                case "readdir": {
                    if (!f.exists() || !f.isDirectory()) return fsErr("ENOENT: " + path);
                    org.json.JSONArray entries = new org.json.JSONArray();
                    String[] children = f.list();
                    if (children != null) {
                        java.util.Arrays.sort(children);
                        for (String c : children) {
                            JSONObject e = new JSONObject();
                            e.put("name", c);
                            e.put("isDir", new File(f, c).isDirectory());
                            entries.put(e);
                        }
                    }
                    out.put("ok", true);
                    out.put("entries", entries);
                    break;
                }
                case "mkdir": {
                    boolean recursive = req.optBoolean("recursive", false);
                    boolean ok = recursive ? (f.exists() ? f.isDirectory() : f.mkdirs())
                                           : f.mkdir();
                    if (ok) {
                        out.put("ok", true);
                    } else {
                        return fsErr("EEXIST: " + path);
                    }
                    break;
                }
                case "rm": {
                    boolean recursive = req.optBoolean("recursive", false);
                    boolean force = req.optBoolean("force", false);
                    if (!f.exists()) {
                        if (force) { out.put("ok", true); break; }
                        return fsErr("ENOENT: " + path);
                    }
                    boolean ok = recursive ? deleteRecursive(f) : f.delete();
                    if (ok) {
                        out.put("ok", true);
                    } else if (force) {
                        out.put("ok", true);
                    } else {
                        return fsErr("EACCES: rm failed " + path);
                    }
                    break;
                }
                case "rename": {
                    String newPath = req.optString("newPath");
                    File dst = sandboxFile(newPath);
                    File dstParent = dst.getParentFile();
                    if (dstParent != null && !dstParent.exists()) dstParent.mkdirs();
                    if (!f.exists()) return fsErr("ENOENT: " + path);
                    if (!f.renameTo(dst)) return fsErr("rename failed: " + path + " -> " + newPath);
                    out.put("ok", true);
                    break;
                }
                default:
                    return fsErr("unsupported op: " + op);
            }
        } catch (Exception e) {
            return fsErr(String.valueOf(e.getMessage()));
        }
        return out.toString();
    }

    private static String fsErr(String msg) {
        try { return new JSONObject().put("error", msg).toString(); }
        catch (Exception e) { return "{\"error\":\"fs error\"}"; }
    }

    private static boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            String[] children = f.list();
            if (children != null) {
                for (String c : children) {
                    if (!deleteRecursive(new File(f, c))) return false;
                }
            }
        }
        return f.delete();
    }

    private static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private static String base64Encode(byte[] data) {
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int a = data[i] & 0xff;
            int b = i + 1 < data.length ? data[i + 1] & 0xff : 0;
            int c = i + 2 < data.length ? data[i + 2] & 0xff : 0;
            sb.append(B64[a >> 2]).append(B64[((a & 3) << 4) | (b >> 4)]);
            sb.append(i + 1 < data.length ? B64[((b & 15) << 2) | (c >> 6)] : '=');
            sb.append(i + 2 < data.length ? B64[c & 63] : '=');
        }
        return sb.toString();
    }

    private static byte[] base64Decode(String s) {
        String t = s.replaceAll("[^A-Za-z0-9+/]", "");
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream(t.length() * 3 / 4);
        int acc = 0, bits = 0;
        for (int i = 0; i < t.length(); i++) {
            int idx = new String(B64).indexOf(t.charAt(i));
            if (idx < 0) continue;
            acc = (acc << 6) | idx;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                buf.write((acc >> bits) & 0xff);
            }
        }
        return buf.toByteArray();
    }

    private File sandboxFile(String relPath) {
        if (relPath == null || relPath.isEmpty()) relPath = ".";
        File f;
        File rootDir;
        try {
            rootDir = sandboxRoot.getCanonicalFile();
            // P0-3: harness 传的 cwd 是 sandbox 根绝对路径（如 .../workspace/x）。
            // 若路径已是绝对路径：以 sandbox 根开头则原样用，否则拒绝（视作越界）；
            // 相对路径才拼到 sandbox 根。原实现无脑去首个 '/' 导致双重嵌套。
            File abs = new File(relPath);
            if (abs.isAbsolute()) {
                String canonical = abs.getCanonicalPath();
                String root = rootDir.getCanonicalPath();
                if (!canonical.equals(root) && !canonical.startsWith(root + File.separator)) {
                    return new File(rootDir, "__blocked__");
                }
                f = abs;
            } else {
                f = new File(rootDir, relPath);
            }
            // 路径穿越防护（相对路径的 ../ 也在 canonical 处拦截）
            String canonical = f.getCanonicalPath();
            String root = rootDir.getCanonicalPath() + File.separator;
            if (!canonical.startsWith(root) && !canonical.equals(rootDir.getCanonicalPath())) {
                return new File(rootDir, "__blocked__");
            }
        } catch (IOException ignore) {
            f = new File(sandboxRoot, relPath);
        }
        return f;
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            return buf.toByteArray();
        }
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }

    // ── eval 工具 ──

    private void evalOrThrow(String js, String label) throws Exception {
        try {
            runOnJs(() -> {
                context.evaluate(js, label);
                drainEvents();
                return null;
            });
        } catch (Exception e) {
            throw new Exception(label + " eval failed: " + e.getMessage(), e);
        }
    }

    private <T> T runOnJs(Callable<T> c) throws Exception {
        try {
            return jsExecutor.submit(c).get(120, TimeUnit.SECONDS);
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("js executor down");
        }
    }

    private void runOnJsQuiet(Callable<?> c) {
        try {
            jsExecutor.submit(c);
        } catch (Exception ignore) {}
    }

    private static String jsonLiteral(String s) {
        return org.json.JSONObject.quote(s);
    }

    public void dispose() {
        booted = false;
        runOnJsQuiet(() -> {
            if (context != null) {
                try { context.destroy(); } catch (Throwable ignore) {}
                context = null;
            }
            return null;
        });
        jsExecutor.shutdown();
    }
}
