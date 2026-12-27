package com.yg.captionlite;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Captures microphone or device playback audio, runs offline Vosk speech recognition,
 * translates finalized sentences through a free HTTPS endpoint, and draws an overlay.
 */
public class CaptionService extends Service {
    public static final String ACTION_START_MIC = "com.yg.captionlite.START_MIC";
    public static final String ACTION_START_SYS = "com.yg.captionlite.START_SYS";
    public static final String ACTION_STOP = "com.yg.captionlite.STOP";
    public static final String EXTRA_LANG = "lang";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";

    public static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private static final String TAG = "CaptionLite";
    private static final String CHANNEL_ID = "caption_lite";
    private static final int NOTIFICATION_ID = 4101;
    private static final int TARGET_SAMPLE_RATE = 16000;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean ending = new AtomicBoolean(false);
    private final AtomicBoolean translationWorkerActive = new AtomicBoolean(false);
    private final AtomicReference<String> latestTranslationText = new AtomicReference<>();

    private String lang = "cn";
    private boolean systemMode;
    private volatile boolean stopRequested;

    private Thread worker;
    private volatile AudioRecord audioRecord;
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;

    private WindowManager windowManager;
    private View overlayView;
    private TextView tvOriginal;
    private TextView tvTranslated;

    private ExecutorService translator;
    private volatile long lastTranslateAt;

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        translator = Executors.newSingleThreadExecutor();
        createNotificationChannel();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopInternal();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopInternal();
            return START_NOT_STICKY;
        }
        if (!ACTION_START_MIC.equals(action) && !ACTION_START_SYS.equals(action)) {
            stopInternal();
            return START_NOT_STICKY;
        }
        if (RUNNING.get()) {
            Log.i(TAG, "already running");
            return START_NOT_STICKY;
        }

        lang = intent.getStringExtra(EXTRA_LANG);
        if (!"en".equals(lang) && !"ja".equals(lang)) lang = "cn";
        systemMode = ACTION_START_SYS.equals(action);
        stopRequested = false;
        ending.set(false);

        try {
            Notification notification = buildNotification();
            if (Build.VERSION.SDK_INT >= 30) {
                int fgsType = systemMode
                        ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        : ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                startForeground(NOTIFICATION_ID, notification, fgsType);
            } else if (Build.VERSION.SDK_INT >= 29 && systemMode) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Throwable t) {
            Log.e(TAG, "startForeground failed", t);
            stopSelf();
            return START_NOT_STICKY;
        }

        RUNNING.set(true);
        addOverlayIfNeeded();
        showStatus("准备中…");

        if (systemMode) {
            if (Build.VERSION.SDK_INT < 29) {
                failStart("系统声音模式需要 Android 10 及以上");
                return START_NOT_STICKY;
            }
            Intent data = null;
            try {
                @SuppressWarnings("deprecation")
                Intent tmp = intent.getParcelableExtra(EXTRA_RESULT_DATA);
                data = tmp;
            } catch (Throwable t) {
                Log.w(TAG, "result data", t);
            }
            int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            if (data == null) {
                failStart("缺少录屏授权数据");
                return START_NOT_STICKY;
            }
            try {
                MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                if (mpm == null) throw new IllegalStateException("MediaProjectionManager 不可用");
                projection = mpm.getMediaProjection(resultCode, data);
                if (projection == null) throw new IllegalStateException("录屏授权无效");
                // Android 14 requires the callback to be registered before creating a virtual display.
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        if (!stopRequested) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (!stopRequested) stopInternal();
                                }
                            });
                        }
                    }
                }, mainHandler);
                virtualDisplay = projection.createVirtualDisplay(
                        "caption-audio", 1, 1, 1,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        null, null, null);
            } catch (Throwable t) {
                Log.e(TAG, "projection setup failed", t);
                failStart("录屏授权失败：" + shortMessage(t));
                return START_NOT_STICKY;
            }
        }

        startWorker();
        return START_NOT_STICKY;
    }

    private void failStart(final String message) {
        Log.w(TAG, message);
        showStatus(message);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                stopInternal();
            }
        }, 2200);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "字幕服务", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("实时字幕识别与翻译");
            nm.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(this, CaptionService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String dir;
        if ("ja".equals(lang)) dir = "日本語 → 中文";
        else if ("en".equals(lang)) dir = "English → 中文";
        else dir = "中文 → 英文";
        String source = systemMode ? "系统声音" : "麦克风";

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("小译字幕 · " + source)
                .setContentText("识别中 · " + dir)
                .setOngoing(true)
                .setContentIntent(openPi)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                        "停止", stopPi).build());
        return b.build();
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private void addOverlayIfNeeded() {
        if (overlayView != null) return;
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "overlay permission missing");
            return;
        }
        try {
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(16), dp(10), dp(16), dp(12));

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xCC0B0B0B);
            bg.setCornerRadius(dp(12));
            root.setBackground(bg);

            final TextView original = new TextView(this);
            original.setTextColor(0xFFE0E0E0);
            original.setTextSize(13);
            original.setMaxLines(2);
            original.setEllipsize(TextUtils.TruncateAt.END);
            original.setSingleLine(false);

            final TextView translated = new TextView(this);
            translated.setTextColor(Color.WHITE);
            translated.setTextSize(19);
            translated.setTypeface(Typeface.DEFAULT_BOLD);
            translated.setMaxLines(3);
            translated.setEllipsize(TextUtils.TruncateAt.END);
            translated.setPadding(0, dp(3), 0, 0);

            root.addView(original, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            root.addView(translated, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(96);

            windowManager.addView(root, lp);
            overlayView = root;
            tvOriginal = original;
            tvTranslated = translated;
            tvOriginal.setText("小译字幕");
            tvTranslated.setText("准备中…");
        } catch (Throwable t) {
            Log.w(TAG, "addOverlay failed", t);
            overlayView = null;
            tvOriginal = null;
            tvTranslated = null;
        }
    }

    private void removeOverlay() {
        if (overlayView == null) return;
        try {
            windowManager.removeView(overlayView);
        } catch (Throwable ignored) {
        }
        overlayView = null;
        tvOriginal = null;
        tvTranslated = null;
    }

    private void showStatus(final String message) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (tvOriginal != null) tvOriginal.setText("小译字幕");
                if (tvTranslated != null) tvTranslated.setText(message);
            }
        });
    }

    private void updateOriginal(final String text) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (tvOriginal != null) tvOriginal.setText(text);
            }
        });
    }

    private void showTranslating() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (tvTranslated != null) tvTranslated.setText("翻译中…");
            }
        });
    }

    private void startWorker() {
        stopRequested = false;
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runCaptionLoop();
            }
        }, "caption-worker");
        worker.start();
    }

    private void runCaptionLoop() {
        AudioRecord record = null;
        Model model = null;
        Recognizer recognizer = null;
        boolean failed = false;

        try {
            showStatus("正在准备离线模型…");
            File modelDir = ensureModel(lang);
            if (stopRequested) return;

            showStatus("正在加载识别引擎…");
            model = new Model(modelDir.getAbsolutePath());
            recognizer = new Recognizer(model, TARGET_SAMPLE_RATE);
            if (stopRequested) return;

            showStatus("正在聆听…");
            record = openRecorder();
            if (record == null) throw new IOException("录音初始化失败");
            audioRecord = record;
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("录音未启动");
            }

            int inRate = record.getSampleRate();
            if (inRate <= 0) inRate = systemMode ? 48000 : TARGET_SAMPLE_RATE;
            int chunkBytes = Math.max(3200, (inRate / 10) * 2); // about 100 ms
            byte[] raw = new byte[chunkBytes];
            Log.i(TAG, "listening rate=" + inRate + " system=" + systemMode + " lang=" + lang);

            while (!stopRequested) {
                int n = record.read(raw, 0, raw.length);
                if (n < 0) {
                    if (!stopRequested) Log.w(TAG, "AudioRecord read error: " + n);
                    break;
                }
                if (n == 0) continue;

                byte[] pcm;
                int pcmLen;
                if (inRate == TARGET_SAMPLE_RATE) {
                    pcm = raw;
                    pcmLen = n;
                } else {
                    pcm = resampleTo16k(raw, n, inRate);
                    pcmLen = pcm.length;
                }
                if (pcmLen < 2) continue;

                boolean end = recognizer.acceptWaveForm(pcm, pcmLen);
                if (end) {
                    final String text = cleanText(parseField(recognizer.getResult(), "text"));
                    if (!text.isEmpty()) {
                        updateOriginal(text);
                        showTranslating();
                        submitTranslation(text);
                    }
                } else {
                    String partial = cleanText(parseField(recognizer.getPartialResult(), "partial"));
                    if (!partial.isEmpty()) updateOriginal(partial);
                }
            }

            if (!stopRequested && recognizer != null) {
                final String text = cleanText(parseField(recognizer.getFinalResult(), "text"));
                if (!text.isEmpty()) {
                    updateOriginal(text);
                    showTranslating();
                    submitTranslation(text);
                }
            }
        } catch (Throwable t) {
            if (!stopRequested) {
                failed = true;
                Log.e(TAG, "caption worker failed", t);
                showStatus("出错：" + shortMessage(t));
            }
        } finally {
            audioRecord = null;
            if (record != null) {
                try { record.stop(); } catch (Throwable ignored) {}
                try { record.release(); } catch (Throwable ignored) {}
            }
            if (recognizer != null) {
                try { recognizer.close(); } catch (Throwable ignored) {}
            }
            if (model != null) {
                try { model.close(); } catch (Throwable ignored) {}
            }
        }

        if (!stopRequested) {
            if (failed) {
                try { Thread.sleep(2500); } catch (InterruptedException ignored) {}
            }
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (!stopRequested) stopInternal();
                }
            });
        }
    }

    private AudioRecord openRecorder() throws Exception {
        if (systemMode) {
            if (Build.VERSION.SDK_INT < 29) return null;
            MediaProjection mp = projection;
            if (mp == null) return null;

            AudioPlaybackCaptureConfiguration config =
                    new AudioPlaybackCaptureConfiguration.Builder(mp)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();
            int[] rates = new int[]{48000, 44100, TARGET_SAMPLE_RATE};
            for (int rate : rates) {
                int minBuffer = AudioRecord.getMinBufferSize(rate,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (minBuffer <= 0) {
                    Log.w(TAG, "capture rate unsupported: " + rate + " min=" + minBuffer);
                    continue;
                }
                AudioFormat format = new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build();
                int bufferSize = Math.max(minBuffer * 2, rate / 5 * 2);
                try {
                    AudioRecord record = new AudioRecord.Builder()
                            .setAudioPlaybackCaptureConfig(config)
                            .setAudioFormat(format)
                            .setBufferSizeInBytes(bufferSize)
                            .build();
                    if (record.getState() == AudioRecord.STATE_INITIALIZED) return record;
                    try { record.release(); } catch (Throwable ignored) {}
                } catch (Throwable t) {
                    Log.w(TAG, "playback capture rate " + rate + " failed", t);
                }
            }
            return null;
        }

        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(TARGET_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build();
        int minBuffer = AudioRecord.getMinBufferSize(TARGET_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufferSize = Math.max(Math.max(minBuffer, 0) * 2, 6400);
        AudioRecord record = new AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .build();
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            try { record.release(); } catch (Throwable ignored) {}
            return null;
        }
        return record;
    }

    private File ensureModel(String language) throws IOException {
        File dir = new File(getFilesDir(), "vosk-" + language);
        File ready = new File(dir, ".ready");
        if (ready.exists()) return dir;

        deleteRecursively(dir);
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("创建模型目录失败");

        String assetName;
        if ("ja".equals(language)) assetName = "model-ja.zip";
        else if ("en".equals(language)) assetName = "model-en.zip";
        else assetName = "model-cn.zip";
        InputStream asset = getAssets().open(assetName);
        ZipInputStream zin = new ZipInputStream(new BufferedInputStream(asset, 64 * 1024));
        String basePath = dir.getCanonicalPath() + File.separator;
        byte[] buf = new byte[64 * 1024];
        try {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (stopRequested) throw new IOException("已停止");
                String name = entry.getName();
                int slash = name.indexOf('/');
                if (slash >= 0) name = name.substring(slash + 1);
                if (name.isEmpty()) {
                    zin.closeEntry();
                    continue;
                }
                File out = new File(dir, name);
                if (!out.getCanonicalPath().startsWith(basePath)) {
                    zin.closeEntry();
                    continue;
                }
                if (entry.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    out.mkdirs();
                } else {
                    File parent = out.getParentFile();
                    if (parent != null) {
                        //noinspection ResultOfMethodCallIgnored
                        parent.mkdirs();
                    }
                    FileOutputStream fos = new FileOutputStream(out);
                    try {
                        int n;
                        while ((n = zin.read(buf)) != -1) {
                            if (stopRequested) throw new IOException("已停止");
                            fos.write(buf, 0, n);
                        }
                    } finally {
                        try { fos.close(); } catch (Throwable ignored) {}
                    }
                }
                zin.closeEntry();
            }
        } finally {
            try { zin.close(); } catch (Throwable ignored) {}
        }
        if (stopRequested) throw new IOException("已停止");
        if (!ready.exists() && !ready.createNewFile()) {
            // marker failure is not fatal if the directory was extracted
        }
        return dir;
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static String parseField(String json, String field) {
        if (json == null) return "";
        try {
            return new JSONObject(json).optString(field, "");
        } catch (Throwable t) {
            return "";
        }
    }

    private String cleanText(String s) {
        if (s == null) return "";
        s = s.replaceAll("\\s+", " ").trim();
        if ("cn".equals(lang)) s = removeSpacesBetweenCjk(s, false);
        else if ("ja".equals(lang)) s = removeSpacesBetweenCjk(s, true);
        return s;
    }

    private static boolean isCjk(char c) {
        return (c >= 0x3400 && c <= 0x9FFF) || (c >= 0xF900 && c <= 0xFAFF);
    }

    private static boolean isKana(char c) {
        return (c >= 0x3040 && c <= 0x30FF) || (c >= 0x31F0 && c <= 0x31FF) || c == 0x30FC;
    }

    private static boolean isJapaneseChar(char c) {
        return isCjk(c) || isKana(c) || c == 0x3005;
    }

    private static String removeSpacesBetweenCjk(String s, boolean japanese) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' && sb.length() > 0 && i + 1 < s.length()) {
                char prev = sb.charAt(sb.length() - 1);
                char next = s.charAt(i + 1);
                boolean bothNative = japanese
                        ? (isJapaneseChar(prev) && isJapaneseChar(next))
                        : (isCjk(prev) && isCjk(next));
                if (bothNative) continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static byte[] resampleTo16k(byte[] in, int length, int inRate) {
        int inSamples = length / 2;
        if (inSamples <= 0) return new byte[0];
        if (inRate == TARGET_SAMPLE_RATE) {
            byte[] out = new byte[inSamples * 2];
            System.arraycopy(in, 0, out, 0, out.length);
            return out;
        }
        double step = inRate / (double) TARGET_SAMPLE_RATE;
        int outSamples = (int) Math.floor(inSamples / step);
        if (outSamples <= 0) return new byte[0];
        byte[] out = new byte[outSamples * 2];
        for (int i = 0; i < outSamples; i++) {
            double pos = i * step;
            int i0 = (int) pos;
            if (i0 >= inSamples) i0 = inSamples - 1;
            int i1 = Math.min(i0 + 1, inSamples - 1);
            double frac = pos - i0;
            int s0 = (short) ((in[2 * i0] & 0xFF) | ((in[2 * i0 + 1] & 0xFF) << 8));
            int s1 = (short) ((in[2 * i1] & 0xFF) | ((in[2 * i1 + 1] & 0xFF) << 8));
            int s = (int) Math.round(s0 * (1.0 - frac) + s1 * frac);
            if (s > 32767) s = 32767;
            if (s < -32768) s = -32768;
            out[2 * i] = (byte) (s & 0xFF);
            out[2 * i + 1] = (byte) ((s >> 8) & 0xFF);
        }
        return out;
    }

    private String translationPair() {
        if ("ja".equals(lang)) return "ja|zh-TW";
        if ("en".equals(lang)) return "en|zh-CN";
        return "zh-CN|en";
    }

    private void submitTranslation(final String text) {
        if (text == null || text.trim().isEmpty() || stopRequested) return;
        latestTranslationText.set(text);
        if (!translationWorkerActive.compareAndSet(false, true)) return;
        try {
            translator.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        while (true) {
                            String current = latestTranslationText.getAndSet(null);
                            if (current == null) break;
                            if (stopRequested) break;
                            long wait = 600L - (SystemClock.elapsedRealtime() - lastTranslateAt);
                            if (wait > 0) SystemClock.sleep(wait);
                            if (stopRequested) break;

                            String translated;
                            try {
                                translated = Translator.translate(current, translationPair());
                            } catch (Throwable t) {
                                Log.w(TAG, "translate failed: " + t);
                                translated = null;
                            }
                            lastTranslateAt = SystemClock.elapsedRealtime();
                            if (!stopRequested) {
                                final String out = translated;
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (tvTranslated == null) return;
                                        if (out != null && !out.isEmpty()) {
                                            tvTranslated.setText(out);
                                        } else {
                                            tvTranslated.setText("（翻译暂不可用）");
                                        }
                                    }
                                });
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "translator loop", t);
                    } finally {
                        translationWorkerActive.set(false);
                        if (!stopRequested && latestTranslationText.get() != null) {
                            String next = latestTranslationText.get();
                            if (next != null) submitTranslation(next);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            translationWorkerActive.set(false);
            Log.w(TAG, "submit translation", t);
        }
    }

    private void stopInternal() {
        if (!ending.compareAndSet(false, true)) return;
        stopRequested = true;
        RUNNING.set(false);

        AudioRecord r = audioRecord;
        if (r != null) {
            try { r.stop(); } catch (Throwable ignored) {}
        }
        cleanupUiAndProjection();
        if (translator != null) {
            try { translator.shutdownNow(); } catch (Throwable ignored) {}
        }
        try { stopSelf(); } catch (Throwable ignored) {}
    }

    private void cleanupUiAndProjection() {
        removeOverlay();
        if (virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (Throwable ignored) {}
            virtualDisplay = null;
        }
        if (projection != null) {
            MediaProjection p = projection;
            projection = null;
            try { p.stop(); } catch (Throwable ignored) {}
        }
        try { stopForeground(true); } catch (Throwable ignored) {}
    }

    private static String shortMessage(Throwable t) {
        if (t == null) return "";
        String msg = t.getMessage();
        String name = t.getClass().getSimpleName();
        if (msg == null) msg = "";
        if (msg.length() > 90) msg = msg.substring(0, 90);
        return msg.isEmpty() ? name : name + ": " + msg;
    }

    @Override
    public void onDestroy() {
        stopRequested = true;
        RUNNING.set(false);
        ending.set(true);
        AudioRecord r = audioRecord;
        if (r != null) {
            try { r.stop(); } catch (Throwable ignored) {}
        }
        cleanupUiAndProjection();
        if (translator != null) {
            try { translator.shutdownNow(); } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }
}
