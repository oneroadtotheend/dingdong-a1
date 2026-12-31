package com.dingdong.wake;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {
    private TextView statusView;
    private TextView logView;
    private final Handler handler = new Handler();
    private final Runnable refresher = new Runnable() {
        public void run() {
            refresh();
            handler.postDelayed(this, 800);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.rgb(246, 247, 249));

        TextView title = new TextView(this);
        title.setText("叮咚唤醒");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTextColor(Color.rgb(20, 20, 20));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("说「叮咚叮咚」唤醒，音乐会停止并进入聆听");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setTextColor(Color.rgb(100, 100, 100));
        root.addView(sub);

        statusView = new TextView(this);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusView.setTextColor(Color.rgb(30, 30, 30));
        statusView.setPadding(0, dp(10), 0, dp(6));
        root.addView(statusView);

        root.addView(buttonRow(
                new String[]{"启动", "停止", "立即唤醒", "重载引擎"},
                new String[]{"start", "stop", "trigger", "reload"}));
        root.addView(buttonRow(
                new String[]{"阈值-", "阈值+", "AGC开关", "自测"},
                new String[]{"thr_down", "thr_up", "agc_toggle", "selftest"}));

        TextView lt = new TextView(this);
        lt.setText("运行日志");
        lt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        lt.setTextColor(Color.rgb(90, 90, 90));
        lt.setPadding(0, dp(8), 0, dp(2));
        root.addView(lt);

        ScrollView sv = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setTextColor(Color.rgb(50, 50, 50));
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        sv.addView(logView);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        // 打开界面即确保服务在跑
        sendCmd("start");
    }

    private View buttonRow(String[] labels, final String[] cmds) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < labels.length; i++) {
            Button b = new Button(this);
            b.setText(labels[i]);
            b.setAllCaps(false);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            final String c = cmds[i];
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    sendCmd(c);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(b, lp);
        }
        return row;
    }

    private void sendCmd(String cmd) {
        Intent i = new Intent(this, WakeService.class);
        i.setAction(WakeService.ACTION_CMD);
        i.putExtra("cmd", cmd);
        startService(i);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void refresh() {
        statusView.setText(WakeService.statusText(this));
        logView.setText(WakeService.recentLogs());
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }
}
