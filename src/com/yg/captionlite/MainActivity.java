package com.yg.captionlite;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_PERMISSIONS = 1001;
    private static final int REQ_PROJECTION = 1002;

    private RadioGroup sourceGroup;
    private RadioButton rbMic;
    private RadioButton rbSystem;
    private RadioGroup modeGroup;
    private RadioButton rbCnEn;
    private RadioButton rbEnCn;
    private RadioButton rbJaCn;
    private TextView statusView;
    private TextView overlayStateView;

    private String pendingLang = "cn";
    private boolean pendingSystem;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private TextView label(String text, int topDp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setTextColor(Color.rgb(40, 40, 40));
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(topDp), 0, dp(4));
        return tv;
    }

    private LinearLayout.LayoutParams buttonLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.WHITE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(28), dp(22), dp(28));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("小译字幕");
        title.setTextSize(30);
        title.setTextColor(Color.rgb(20, 20, 20));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("本机离线识别 · 悬浮字幕 · 免费在线翻译");
        sub.setTextSize(14);
        sub.setTextColor(Color.rgb(110, 110, 110));
        sub.setPadding(0, dp(4), 0, dp(16));
        root.addView(sub);

        root.addView(label("声音来源", 8));
        sourceGroup = new RadioGroup(this);
        sourceGroup.setOrientation(RadioGroup.VERTICAL);
        rbMic = new RadioButton(this);
        rbMic.setId(View.generateViewId());
        rbMic.setText("麦克风（外放 / 现场说话）");
        rbSystem = new RadioButton(this);
        rbSystem.setId(View.generateViewId());
        rbSystem.setText("系统声音（视频 / 音乐内录）");
        sourceGroup.addView(rbMic);
        sourceGroup.addView(rbSystem);
        sourceGroup.check(rbMic.getId());
        root.addView(sourceGroup);

        root.addView(label("识别语言 → 翻译方向", 12));
        modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        rbCnEn = new RadioButton(this);
        rbCnEn.setId(View.generateViewId());
        rbCnEn.setText("中文语音 → 英文");
        rbEnCn = new RadioButton(this);
        rbEnCn.setId(View.generateViewId());
        rbEnCn.setText("English speech → 中文");
        rbJaCn = new RadioButton(this);
        rbJaCn.setId(View.generateViewId());
        rbJaCn.setText("日本語 → 中文（简体）");
        modeGroup.addView(rbCnEn);
        modeGroup.addView(rbEnCn);
        modeGroup.addView(rbJaCn);
        modeGroup.check(rbCnEn.getId());
        root.addView(modeGroup);

        Button start = new Button(this);
        start.setAllCaps(false);
        start.setText("开始字幕");
        start.setTextSize(17);
        start.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onStartClicked();
            }
        });
        root.addView(start, buttonLp(16));

        Button stop = new Button(this);
        stop.setAllCaps(false);
        stop.setText("停止字幕");
        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopCaption();
            }
        });
        root.addView(stop, buttonLp(4));

        Button overlayBtn = new Button(this);
        overlayBtn.setAllCaps(false);
        overlayBtn.setText("开启悬浮窗权限");
        overlayBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverlaySettings();
            }
        });
        root.addView(overlayBtn, buttonLp(4));

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setTextColor(Color.rgb(30, 99, 198));
        statusView.setPadding(0, dp(16), 0, dp(2));
        root.addView(statusView);

        overlayStateView = new TextView(this);
        overlayStateView.setTextSize(13);
        overlayStateView.setTextColor(Color.rgb(120, 120, 120));
        root.addView(overlayStateView);

        TextView note = new TextView(this);
        note.setText("使用步骤\n"
                + "1. 点「开启悬浮窗权限」并允许“显示在其他应用上层”。\n"
                + "2. 选择声音来源和语言，点「开始字幕」。\n"
                + "3. 系统声音模式会弹出录屏授权；允许后即可开始。\n\n"
                + "说明\n"
                + "· 识别使用本机离线 Vosk 模型（中 / 英 / 日），首次启动会解压模型，稍等几秒。\n"
                + "· 译文由 MyMemory 免费接口提供，需联网；每日有免费额度。\n"
                + "· 听不到声音时请调高媒体音量，或切回麦克风模式。");
        note.setTextSize(13);
        note.setTextColor(Color.rgb(90, 90, 90));
        note.setLineSpacing(dp(2), 1.0f);
        note.setPadding(0, dp(22), 0, dp(10));
        root.addView(note);

        setContentView(scroll);
    }

    private void refreshStatus() {
        boolean running = CaptionService.RUNNING.get();
        statusView.setText(running ? "状态：字幕运行中" : "状态：未运行");
        boolean overlay = Settings.canDrawOverlays(this);
        overlayStateView.setText(overlay ? "悬浮窗权限：已开启" : "悬浮窗权限：未开启");
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void openOverlaySettings() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            toast("请到系统设置中开启悬浮窗权限");
        }
    }

    private void onStartClicked() {
        if (CaptionService.RUNNING.get()) {
            toast("字幕正在运行，先点「停止字幕」");
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("请先开启悬浮窗权限");
            openOverlaySettings();
            return;
        }
        requestAudioPermissions();
    }

    private void requestAudioPermissions() {
        List<String> needed = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            needed.add("android.permission.POST_NOTIFICATIONS");
        }
        if (needed.isEmpty()) {
            proceedStart();
            return;
        }
        requestPermissions(needed.toArray(new String[0]), REQ_PERMISSIONS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                proceedStart();
            } else {
                toast("需要录音权限才能识别字幕");
            }
        }
    }

    private void proceedStart() {
        int checked = modeGroup.getCheckedRadioButtonId();
        if (checked == rbEnCn.getId()) pendingLang = "en";
        else if (checked == rbJaCn.getId()) pendingLang = "ja";
        else pendingLang = "cn";
        pendingSystem = (sourceGroup.getCheckedRadioButtonId() == rbSystem.getId());

        if (pendingSystem && Build.VERSION.SDK_INT < 29) {
            toast("系统声音内录需要 Android 10 及以上");
            return;
        }

        if (pendingSystem) {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            if (mpm == null) {
                toast("系统服务不可用");
                return;
            }
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
        } else {
            startCaptionService(CaptionService.ACTION_START_MIC, 0, null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                startCaptionService(CaptionService.ACTION_START_SYS, resultCode, data);
            } else {
                toast("已取消录屏授权");
            }
        }
    }

    private void startCaptionService(String action, int resultCode, Intent data) {
        Intent i = new Intent(this, CaptionService.class);
        i.setAction(action);
        i.putExtra(CaptionService.EXTRA_LANG, pendingLang);
        if (data != null) {
            i.putExtra(CaptionService.EXTRA_RESULT_CODE, resultCode);
            i.putExtra(CaptionService.EXTRA_RESULT_DATA, data);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        statusView.setText("状态：正在启动…");
    }

    private void stopCaption() {
        stopService(new Intent(this, CaptionService.class));
        statusView.setText("状态：正在停止…");
    }
}
