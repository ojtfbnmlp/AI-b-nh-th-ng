package com.ailua.app;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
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

public class OverlayService extends Service {

    // Nếu Google đổi tên model, chỉ cần sửa dòng này
    private static final String MODEL = "gemini-flash-latest";
    private static final String SYSTEM =
            "Bạn là trợ lý AI. Người dùng hỏi gì thì làm đúng việc đó, ghi gì trả lời đúng cái đó. "
            + "Trả lời ngắn gọn, đúng trọng tâm, bằng ngôn ngữ người dùng dùng (mặc định tiếng Việt). "
            + "Tuyệt đối không tự xây dựng hay tạo bản đồ (build map) và không làm việc ngoài yêu cầu. "
            + "Nếu được yêu cầu viết code thì viết đầy đủ, không cắt ngắn.";

    private WindowManager wm;
    private WebView web;
    private WindowManager.LayoutParams lp;
    private float density;
    private boolean collapsed = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    public IBinder onBind(Intent intent) {
        return null;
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
        return Math.min(m.widthPixels - dp(8), dp(372));
    }

    private int expandedH() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        return Math.min(m.heightPixels - dp(120), dp(500));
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
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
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
        public void ask(final String key, final String messagesJson, final int id) {
            new Thread(() -> {
                String out;
                try {
                    out = callApi(key, messagesJson);
                } catch (Exception e) {
                    out = "ERR:" + e.getMessage();
                }
                final String b64 = Base64.encodeToString(out.getBytes(java.nio.charset.StandardCharsets.UTF_8), Base64.NO_WRAP);
                ui.post(() -> {
                    if (web != null) web.evaluateJavascript("onAnswer(" + id + ",'" + b64 + "')", null);
                });
            }).start();
        }
    }

    private String callApi(String key, String messagesJson) throws Exception {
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

        JSONObject sys = new JSONObject();
        sys.put("parts", new JSONArray().put(new JSONObject().put("text", SYSTEM)));

        JSONObject body = new JSONObject();
        body.put("systemInstruction", sys);
        body.put("contents", contents);
        body.put("generationConfig", new JSONObject().put("maxOutputTokens", 8000));

        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + MODEL + ":generateContent";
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
        JSONObject cont = cands.getJSONObject(0).optJSONObject("content");
        if (cont == null) return "ERR:AI không trả lời được, thử câu khác.";
        JSONArray parts = cont.optJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        if (parts != null) {
            for (int i = 0; i < parts.length(); i++) sb.append(parts.getJSONObject(i).optString("text"));
        }
        return sb.toString();
    }

    @Override
    public void onDestroy() {
        if (web != null && wm != null) {
            wm.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
  }
