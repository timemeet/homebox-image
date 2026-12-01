package com.harmony.dsh;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * ChatActivity — 电视端对话 UI(可选入口)。
 * 主交互路径是手机浏览器(配对后 http://tv:8765/chat); 电视端此页用于
 * 遥控器直接对话和查看执行状态。
 */
public class ChatActivity extends Activity {

    private TextView chatView;
    private EditText input;
    private DshClient client;
    private final StringBuilder transcript = new StringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        client = new DshClient(this);
        buildUi();
        appendLog("dsh", "输入指令, 或用手机访问 http://" + client.lanIp() + ":" + client.cfg().getPort() + " 对话");
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101010);
        root.setPadding(48, 40, 48, 40);

        chatView = new TextView(this);
        chatView.setTextColor(0xFFEAEAEA);
        chatView.setTextSize(20);
        chatView.setLineSpacing(6, 1f);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(chatView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                0, 0, 1f);
        root.addView(scroll, sp);

        input = new EditText(this);
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0xFF888888);
        input.setHint("说点什么… (遥控器输入)");
        input.setTextSize(20);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ip.topMargin = 24;
        root.addView(input, ip);

        setContentView(root);

        input.setOnEditorActionListener((v, actionId, event) -> {
            if (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                send();
                return true;
            }
            return false;
        });
    }

    private void send() {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) return;
        input.setText("");
        appendLog("你", text);
        client.chat(text, new DshClient.ChatListener() {
            @Override public void onReply(String reply) { appendLog("AI", reply); }
            @Override public void onStep(String step) { appendLog("执行", step); }
            @Override public void onError(String err) { appendLog("错误", err); }
        });
    }

    private void appendLog(String who, String what) {
        transcript.append("【").append(who).append("】 ").append(what).append("\n\n");
        runOnUiThread(() -> {
            chatView.setText(transcript.toString());
            if (chatView.getParent() instanceof ScrollView) {
                ((ScrollView) chatView.getParent()).fullScroll(ScrollView.FOCUS_DOWN);
            }
        });
    }
}
