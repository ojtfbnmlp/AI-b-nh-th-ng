package com.ailua.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;

public class OverlayService extends Service {

    private WindowManager wm;
    private WebView web;
    private WindowManager.LayoutParams lp;
    private float density;
    private boolean collapsed = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private SpeechRecognizer sr;
    private TextToSpeech tts;
    private boolean ttsReady = false;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(new Locale("vi", "VN"));
                ttsReady = true;
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        if (web == null) createOverlay();
        return START_STICKY;
    }

    private void startAsForeground() {
        String channelId = "ailua";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(channelId, "AI Lửa", NotificationManager.IMPORTANCE_MIN);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, channelId)
                : new Notification.Builder(this);
        Notification n = nb.setContentTitle("AI Lửa đang chạy")
                .setContentText("Chạm hình tròn để mở AI")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private int expandedW() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        return Math.min(m.widthPixels - dp(8), dp(380));
    }

    private int expandedH() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        return Math.min(m.heightPixels - dp(120), dp(540));
    }

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    private void createOverlay() {
        density = getResources().getDisplayMetrics().density;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        lp = new WindowManager.LayoutParams(
                expandedW(), expandedH(), type,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(8);
        lp.y = dp(120);
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN;

        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl("file:///android_asset/index.html");

        wm.addView(web, lp);
    }

    private void applyCollapsed(boolean c) {
        if (web == null || c == collapsed) return;
        int oldW = lp.width, oldH = lp.height;
        collapsed = c;
        if (c) {
            lp.width = dp(128);
            lp.height = dp(128);
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        } else {
            lp.width = expandedW();
            lp.height = expandedH();
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        }
        lp.x += (oldW - lp.width) / 2;
        lp.y += (oldH - lp.height) / 2;
        DisplayMetrics m = getResources().getDisplayMetrics();
        lp.x = Math.max(0, Math.min(m.widthPixels - lp.width, lp.x));
        lp.y = Math.max(0, Math.min(m.heightPixels - lp.height, lp.y));
        wm.updateViewLayout(web, lp);
    }

    private void js(String code) {
        if (web != null) web.evaluateJavascript(code, null);
    }

    private String b64(String s) {
        return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private class Bridge {

        @JavascriptInterface
        public void moveBy(final float dx, final float dy) {
            ui.post(() -> {
                if (web == null) return;
                DisplayMetrics m = getResources().getDisplayMetrics();
                lp.x = Math.max(0, Math.min(m.widthPixels - lp.width, lp.x + Math.round(dx * density)));
                lp.y = Math.max(0, Math.min(m.heightPixels - lp.height, lp.y + Math.round(dy * density)));
                wm.updateViewLayout(web, lp);
            });
        }

        @JavascriptInterface
        public void setCollapsed(final boolean c) {
            ui.post(() -> applyCollapsed(c));
        }

        @JavascriptInterface
        public void close() {
            ui.post(() -> stopSelf());
        }

        @JavascriptInterface
        public void copy(final String text) {
            ui.post(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("AI Lửa", text));
            });
        }

        @JavascriptInterface
        public void speak(final String text) {
            ui.post(() -> {
                if (tts == null || !ttsReady || text == null) return;
                int max = Math.min(TextToSpeech.getMaxSpeechInputLength(), 3000);
                tts.stop();
                int i = 0, n = 0;
                while (i < text.length()) {
                    int end = Math.min(text.length(), i + max);
                    tts.speak(text.substring(i, end),
                            n == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, null, "ailua" + n);
                    i = end;
                    n++;
                }
            });
        }

        @JavascriptInterface
        public void stopSpeak() {
            ui.post(() -> {
                if (tts != null) tts.stop();
            });
        }

        @JavascriptInterface
        public void listen() {
            ui.post(() -> startListening());
        }

        @JavascriptInterface
        public void stopListen() {
            ui.post(() -> {
                if (sr != null) sr.stopListening();
            });
        }

        @JavascriptInterface
        public void ask(final String key, final String messagesJson, final String optsJson, final int id) {
            new Thread(() -> {
                String out;
                try {
                    out = callApi(key, messagesJson, optsJson);
                } catch (Exception e) {
                    out = "ERR:" + e.getMessage();
                }
                final String enc = b64(out);
                ui.post(() -> js("onAnswer(" + id + ",'" + enc + "')"));
            }).start();
        }
    }

    private void startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            js("onSpeechError('perm')");
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("onSpeechError('na')");
            return;
        }
        if (sr != null) {
            sr.destroy();
            sr = null;
        }
        if (tts != null) tts.stop();
        sr = SpeechRecognizer.createSpeechRecognizer(this);
        sr.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) { }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float rmsdB) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onEvent(int eventType, Bundle params) { }

            @Override
            public void onError(int error) {
                js("onSpeechError('" + error + "')");
            }

            @Override
            public void onResults(Bundle results) {
                ArrayList<String> l = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                String t = (l != null && !l.isEmpty()) ? l.get(0) : "";
                js("onSpeech('" + b64(t) + "',true)");
            }

            @Override
            public void onPartialResults(Bundle partialResults) {
                ArrayList<String> l = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (l != null && !l.isEmpty()) js("onSpeech('" + b64(l.get(0)) + "',false)");
            }
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        sr.startListening(i);
    }

    /* Đổi mọi tên model cũ (2.x, *-latest) sang model Gemini 3 đang hoạt động */
    private String resolveModel(String m) {
        if (m == null || m.isEmpty()) return "gemini-3.8-flash";
        if (m.contains("flash-lite")) return "gemini-3.5-flash-lite";
        if (m.contains("pro")) return "gemini-3.1-pro-preview";
        return "gemini-3.8-flash";
    }

    private String callApi(String key, String messagesJson, String optsJson) throws Exception {
        JSONObject opts = new JSONObject(optsJson);
        String first = resolveModel(opts.optString("model", ""));

        LinkedHashSet<String> chain = new LinkedHashSet<>();
        chain.add(first);
        chain.add("gemini-3.8-flash");
        chain.add("gemini-3.5-flash-lite");

        String last = "";
        int n = 0;
        for (String model : chain) {
            JSONObject o = new JSONObject(optsJson);
            o.put("model", model);
            last = callOnce(key, messagesJson, o.toString());
            boolean retry = last.startsWith("ERR:503") || last.startsWith("ERR:429")
                    || last.startsWith("ERR:500") || last.startsWith("ERR:404");
            if (!retry) return last;
            n++;
            if (n < chain.size()) Thread.sleep(1200);
        }
        return last;
    }

    private String callOnce(String key, String messagesJson, String optsJson) throws Exception {
        JSONObject opts = new JSONObject(optsJson);
        String model = opts.optString("model", "gemini-3.8-flash");
        boolean search = opts.optBoolean("search", true);
        String system = opts.optString("system", "");

        JSONArray in = new JSONArray(messagesJson);
        JSONArray contents = new JSONArray();
        for (int i = 0; i < in.length(); i++) {
            JSONObject m = in.getJSONObject(i);
            JSONObject part = new JSONObject();
            part.put("text", m.getString("content"));
            JSONObject item = new JSONObject();
            item.put("role", "assistant".equals(m.getString("role")) ? "model" : "user");
            item.put("parts", new JSONArray().put(part));
            contents.put(item);
        }

        JSONObject body = new JSONObject();
        body.put("systemInstruction", new JSONObject()
                .put("parts", new JSONArray().put(new JSONObject().put("text", system))));
        body.put("contents", contents);
        body.put("generationConfig", new JSONObject().put("maxOutputTokens", 16000));
        if (search) {
            body.put("tools", new JSONArray().put(new JSONObject().put("google_search", new JSONObject())));
        }

        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(180000);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("x-goog-api-key", key.trim());
        c.setDoOutput(true);
        OutputStream os = c.getOutputStream();
        os.write(body.toString().getBytes("UTF-8"));
        os.close();

        int code = c.getResponseCode();
        InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = is.read(buf)) > 0) bos.write(buf, 0, r);
        String resp = bos.toString("UTF-8");

        JSONObject j = new JSONObject(resp);
        if (code >= 400) {
            JSONObject err = j.optJSONObject("error");
            return "ERR:" + code + " " + (err != null ? err.optString("message") : resp);
        }
        JSONArray cands = j.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) return "ERR:AI không trả lời được, thử câu khác.";
        JSONObject cand = cands.getJSONObject(0);
        JSONObject cont = cand.optJSONObject("content");
        if (cont == null) return "ERR:AI không trả lời được, thử câu khác.";
        JSONArray parts = cont.optJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        if (parts != null) {
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.getJSONObject(i);
                if (p.optBoolean("thought", false)) continue;
                sb.append(p.optString("text"));
            }
        }

        JSONObject gm = cand.optJSONObject("groundingMetadata");
        if (gm != null) {
            JSONArray chunks = gm.optJSONArray("groundingChunks");
            if (chunks != null && chunks.length() > 0) {
                LinkedHashSet<String> titles = new LinkedHashSet<>();
                for (int i = 0; i < chunks.length() && titles.size() < 5; i++) {
                    JSONObject w = chunks.getJSONObject(i).optJSONObject("web");
                    if (w != null && w.optString("title").length() > 0) titles.add(w.optString("title"));
                }
                if (!titles.isEmpty()) {
                    sb.append("\n\n🔎 Nguồn: ").append(String.join(", ", titles));
                }
            }
        }
        return sb.toString();
    }

    @Override
    public void onDestroy() {
        if (sr != null) {
            sr.destroy();
            sr = null;
        }
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        if (web != null && wm != null) {
            wm.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
            }
