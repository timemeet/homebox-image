package com.harmony.dsh;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * DshAccessibilityService — 无障碍执行层。
 *
 * dsh 工具 device_action 的实际执行器:
 *  - focus/click(按文本或 viewId 查找节点)  - key(模拟遥控按键 DPAD/BACK/HOME)
 *  - gesture(dpad 方向按 FocusFinder 语义用 Input.dispatchKey 或手势)
 *  - scroll  - type(输入文本, set text via ACTION_SET_TEXT)  - describe(当前界面树摘要)
 *  - launch(启动 App/Activity)
 *
 * 由 A11yExecutor 单例桥接调用, 事件不用于监听用户数据, 只用于执行用户下达的任务。
 */
public class DshAccessibilityService extends AccessibilityService {
    private static final String TAG = "HarmonyDshA11y";
    private static volatile DshAccessibilityService instance;

    public static DshAccessibilityService get() { return instance; }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "a11y service connected");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 不消费事件内容; 只保持服务存活供执行
    }

    @Override
    public void onInterrupt() {}

    // ── 执行 API(由 DshService 工具层调用) ──

    /** 按 JSON 指令执行, 返回结果 JSON 字符串 */
    public String execute(String actionJson) {
        try {
            JSONObject a = new JSONObject(actionJson);
            String op = a.optString("op", "");
            switch (op) {
                case "describe":
                    return describe();
                case "click": {
                    String text = a.optString("text", "");
                    String viewId = a.optString("viewId", "");
                    AccessibilityNodeInfo node = findNode(getRootInActiveWindow(), text, viewId);
                    if (node == null) return err("node not found: " + (text.isEmpty() ? viewId : text));
                    return clickNode(node);
                }
                case "key": {
                    String key = a.optString("key", "DPAD_CENTER").toUpperCase();
                    int kc = keyCodeFor(key);
                    if (kc < 0) return err("unknown key: " + key);
                    return dispatchKey(kc);
                }
                case "text": {
                    String key = a.optString("key", "DPAD_CENTER");
                    // 先聚焦再输入
                    return typeText(a.optString("value", ""));
                }
                case "gesture": {
                    String dir = a.optString("dir", "");
                    return dispatchKey(keyCodeFor(dir));
                }
                case "scroll": {
                    String dir = a.optString("dir", "down");
                    int kc = "up".equals(dir) ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN;
                    return dispatchKey(kc);
                }
                case "swipe": {
                    int x1 = a.optInt("x1"), y1 = a.optInt("y1");
                    int x2 = a.optInt("x2"), y2 = a.optInt("y2");
                    return swipe(x1, y1, x2, y2, a.optInt("duration", 300)) ? ok("swiped") : err("swipe failed");
                }
                default:
                    return err("unknown op: " + op);
            }
        } catch (Exception e) {
            return err(e.toString());
        }
    }

    private String clickNode(AccessibilityNodeInfo node) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return ok("clicked");
        }
        // 不可点击节点 → 由父链兜底
        AccessibilityNodeInfo p = node.getParent();
        for (int i = 0; i < 4 && p != null; i++) {
            if (p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return ok("clicked(parent)");
            p = p.getParent();
        }
        // 最后手段: 点击坐标
        int cx = r.centerX(), cy = r.centerY();
        if (cx > 0 && cy > 0 && tap(cx, cy)) return ok("clicked(tap " + cx + "," + cy + ")");
        return err("click failed");
    }

    private boolean tap(int x, int y) {
        return swipe(x, y, x, y, 50);
    }

    private String typeText(String value) {
        AccessibilityNodeInfo focused = findFocusNode();
        if (focused == null) return err("no focused editable node");
        android.os.Bundle args = new android.os.Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        boolean r = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        return r ? ok("typed " + value.length() + " chars") : err("set text failed");
    }

    private AccessibilityNodeInfo findFocusNode() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
    }

    private String dispatchKey(int keyCode) {
        // API 23+ 支持 dispatchGesture; 按键走 Instrumentation 不可用(无系统权限上下文),
        // 用无障碍 gesture 模拟 D-pad: 实际电视端 dispatchKey 通过 KeyEvent 注入:
        // AccessibilityService 无直接 key 注入 API; 电视场景用 performGlobalAction +
        // dsh 的 shell 桥(input keyevent) 更可靠 → 回落到 DshService shell 通道。
        // 此处仅处理 BACK/HOME/RECENT:
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            return performGlobalAction(GLOBAL_ACTION_BACK) ? ok("back") : err("back failed");
        }
        if (keyCode == KeyEvent.KEYCODE_HOME) {
            return performGlobalAction(GLOBAL_ACTION_HOME) ? ok("home") : err("home failed");
        }
        if (keyCode == KeyEvent.KEYCODE_APP_SWITCH) {
            return performGlobalAction(GLOBAL_ACTION_RECENTS) ? ok("recents") : err("recents failed");
        }
        // D-pad: 模拟焦点移动用 gesture 不可行, 用 shell input 兜底
        return "{\"delegated\":\"shell\",\"key\":" + keyCode + "}";
    }

    private boolean swipe(int x1, int y1, int x2, int y2, int duration) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription.Builder b = new GestureDescription.Builder();
        b.addStroke(new GestureDescription.StrokeDescription(p, 0, duration));
        return dispatchGesture(b.build(), null, null);
    }

    private AccessibilityNodeInfo findNode(AccessibilityNodeInfo root, String text, String viewId) {
        if (root == null) return null;
        if (!text.isEmpty()) {
            java.util.List<AccessibilityNodeInfo> l = root.findAccessibilityNodeInfosByText(text);
            if (l != null && !l.isEmpty()) {
                for (AccessibilityNodeInfo n : l) {
                    if (n.isClickable() || n.getParent() != null) return n;
                }
                return l.get(0);
            }
        }
        if (!viewId.isEmpty()) {
            java.util.List<AccessibilityNodeInfo> l = root.findAccessibilityNodeInfosByViewId(viewId);
            if (l != null && !l.isEmpty()) return l.get(0);
        }
        return null;
    }

    public String describe() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return err("no active window");
        StringBuilder sb = new StringBuilder();
        sb.append("{\"pkg\":\"").append(root.getPackageName()).append("\",\"items\":[");
        walk(root, sb, 0);
        sb.append("]}");
        return sb.toString();
    }

    private void walk(AccessibilityNodeInfo node, StringBuilder sb, int depth) {
        if (node == null || depth > 12) return;
        CharSequence txt = node.getText();
        CharSequence desc = node.getContentDescription();
        String viewId = node.getViewIdResourceName();
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if ((txt != null && txt.length() > 0) || (desc != null && desc.length() > 0) || viewId != null) {
            if (sb.length() > 3 && sb.charAt(sb.length() - 1) != '[') sb.append(",");
            sb.append("{\"text\":\"").append(jsonEsc(txt == null ? "" : txt.toString())).append('"')
                    .append(",\"desc\":\"").append(jsonEsc(desc == null ? "" : desc.toString())).append('"')
                    .append(",\"id\":\"").append(jsonEsc(viewId == null ? "" : viewId)).append('"')
                    .append(",\"clickable\":").append(node.isClickable())
                    .append(",\"rect\":[").append(r.left).append(",").append(r.top).append(",").append(r.width()).append(",").append(r.height()).append("]}");
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            walk(node.getChild(i), sb, depth + 1);
        }
    }

    private static String jsonEsc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    private static int keyCodeFor(String key) {
        switch (key) {
            case "DPAD_UP": return KeyEvent.KEYCODE_DPAD_UP;
            case "DPAD_DOWN": return KeyEvent.KEYCODE_DPAD_DOWN;
            case "DPAD_LEFT": return KeyEvent.KEYCODE_DPAD_LEFT;
            case "DPAD_RIGHT": return KeyEvent.KEYCODE_DPAD_RIGHT;
            case "DPAD_CENTER":
            case "OK":
            case "SELECT": return KeyEvent.KEYCODE_DPAD_CENTER;
            case "BACK": return KeyEvent.KEYCODE_BACK;
            case "HOME": return KeyEvent.KEYCODE_HOME;
            case "MENU": return KeyEvent.KEYCODE_MENU;
            case "VOL_UP": return KeyEvent.KEYCODE_VOLUME_UP;
            case "VOL_DOWN": return KeyEvent.KEYCODE_VOLUME_DOWN;
            case "MUTE": return KeyEvent.KEYCODE_VOLUME_MUTE;
            case "MEDIA_PLAY_PAUSE": return KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            case "MEDIA_PAUSE": return KeyEvent.KEYCODE_MEDIA_PAUSE;
            case "MEDIA_STOP": return KeyEvent.KEYCODE_MEDIA_STOP;
            default: return -1;
        }
    }

    private static String ok(String msg) { return "{\"ok\":true,\"result\":\"" + msg + "\"}"; }
    private static String err(String msg) { return "{\"ok\":false,\"error\":\"" + msg + "\"}"; }
}
