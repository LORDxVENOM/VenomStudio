package ai.venomstudio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Optional floating performance HUD: a small draggable panel showing live CPU,
 * GPU, RAM, battery and network readings over other apps. Tap to expand/collapse.
 * All data comes from {@link DeviceStats}; nothing leaves the device.
 */
public final class MonitorHudService extends Service {
    private static final String CHANNEL = "venom_monitor";
    private static final int NOTIF_ID = 1003;
    private static final String PREFS = "monitor_hud";
    private static final int HISTORY = 48;

    private Handler main;
    private HandlerThread workerThread;
    private Handler worker;
    private WindowManager wm;
    private HudView view;
    private WindowManager.LayoutParams lp;

    private JSONObject snapshot;
    private boolean expanded;
    private final float[] cpuHist = new float[HISTORY];
    private final float[] gpuHist = new float[HISTORY];
    private final float[] ramHist = new float[HISTORY];
    private int histCount, histHead;
    private int lastW, lastH;

    private final Runnable sampleTask = new Runnable() {
        @Override public void run() {
            final JSONObject s;
            try { s = DeviceStats.sample(MonitorHudService.this); }
            catch (Throwable e) { return; }
            main.post(new Runnable() {
                @Override public void run() {
                    if (view == null) return;
                    snapshot = s;
                    pushHistory(s);
                    view.requestLayout();
                    view.invalidate();
                    if (worker != null) worker.postDelayed(sampleTask, 1000L);
                }
            });
        }
    };

    public static boolean isEnabled(Context c) {
        try {
            return c.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("enabled", false);
        } catch (Throwable e) { return false; }
    }

    public static void setEnabled(Context c, boolean on) {
        try {
            c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("enabled", on).apply();
        } catch (Throwable ignored) {}
    }

    public static void start(Context c) {
        try {
            setEnabled(c, true);
            Intent i = new Intent(c, MonitorHudService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {}
    }

    public static void stop(Context c) {
        try {
            c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("enabled", false).apply();
            c.stopService(new Intent(c, MonitorHudService.class));
        } catch (Throwable ignored) {}
    }

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(NOTIF_ID, buildNotification());
        main = new Handler(Looper.getMainLooper());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        workerThread = new HandlerThread("venom-monitor-hud");
        workerThread.start();
        worker = new Handler(workerThread.getLooper());

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        expanded = sp.getBoolean("expanded", false);
        view = new HudView(this);
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = sp.getInt("x", dp(14));
        lp.y = sp.getInt("y", dp(96));
        attachTouch();
        try {
            wm.addView(view, lp);
        } catch (Throwable e) {
            stopSelf();
            return;
        }
        worker.post(sampleTask);
    }

    private void attachTouch() {
        view.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startX, startY;
            boolean dragging;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (!dragging && dx * dx + dy * dy > dp(6) * dp(6)) dragging = true;
                        if (dragging) {
                            int nx = startX + Math.round(dx);
                            int ny = startY + Math.round(dy);
                            nx = Math.max(-dp(8), nx);
                            ny = Math.max(0, ny);
                            lp.x = nx;
                            lp.y = ny;
                            try { wm.updateViewLayout(view, lp); } catch (Throwable ignored) {}
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (dragging) {
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                    .putInt("x", lp.x).putInt("y", lp.y).apply();
                        } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                            expanded = !expanded;
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                    .putBoolean("expanded", expanded).apply();
                            try { wm.updateViewLayout(view, lp); } catch (Throwable ignored) {}
                            view.requestLayout();
                            view.invalidate();
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private void pushHistory(JSONObject s) {
        if (s == null) return;
        cpuHist[histHead] = (float) s.optDouble("cpuPercent", -1);
        gpuHist[histHead] = (float) s.optDouble("gpuPercent", -1);
        ramHist[histHead] = (float) s.optDouble("ramPercent", -1);
        histHead = (histHead + 1) % HISTORY;
        if (histCount < HISTORY) histCount++;
    }

    private static float histAt(float[] arr, int head, int count, int i) {
        if (count <= 0) return -1f;
        int idx = (head - count + i) % HISTORY;
        if (idx < 0) idx += HISTORY;
        return arr[idx];
    }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL);
        else b = new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("VenomStudio Monitor")
                .setContentText("Live CPU / GPU / RAM HUD · tap to manage")
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        return b.build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "VenomStudio Monitor HUD",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Floating CPU / GPU / RAM performance panel");
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!isEnabled(this)) { stopSelf(); return START_NOT_STICKY; }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        try { if (worker != null) worker.removeCallbacks(sampleTask); } catch (Throwable ignored) {}
        try { if (workerThread != null) workerThread.quitSafely(); } catch (Throwable ignored) {}
        try { if (wm != null && view != null) wm.removeView(view); } catch (Throwable ignored) {}
        view = null;
        try { stopForeground(true); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    /** Custom drawn panel: color-coded labels, monospace values, live sparkline. */
    private final class HudView extends View {
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint graph = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Typeface mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);

        private final int colCpu = 0xFF58A6FF;
        private final int colGpu = 0xFF5EE08A;
        private final int colRam = 0xFFFF7BC0;
        private final int colVram = 0xFFC98BFF;
        private final int colBat = 0xFFFFAB5E;
        private final int colValue = 0xFFF2F5F9;
        private final int colDim = 0xFF9AA4B2;
        private final int colAccent = 0xFF1A9FFF;

        HudView(Context context) {
            super(context);
            text.setTypeface(mono);
            bg.setStyle(Paint.Style.FILL);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(dp(1));
            graph.setStyle(Paint.Style.STROKE);
            graph.setStrokeWidth(dp(1.4f));
            graph.setStrokeCap(Paint.Cap.ROUND);
            graph.setStrokeJoin(Paint.Join.ROUND);
        }

        private String pct(JSONObject s, String key) {
            if (s == null) return "—";
            if (s.isNull(key)) return "—";
            int v = s.optInt(key, -1);
            return v < 0 ? "—" : v + "%";
        }

        private String temp(JSONObject s, String key) {
            if (s == null || s.isNull(key)) return null;
            return s.optInt(key, 0) + "°";
        }

        private String mhz(JSONObject s, String key) {
            if (s == null || s.isNull(key)) return null;
            int v = s.optInt(key, 0);
            if (v <= 0) return null;
            return v >= 1000 ? String.format(Locale.US, "%.1fGHz", v / 1000f) : v + "MHz";
        }

        private String gb(long bytes) {
            return String.format(Locale.US, "%.1fGB", bytes / 1073741824.0);
        }

        private String batteryLine(JSONObject s) {
            if (s == null) return "—";
            int p = s.optInt("batteryPercent", -1);
            StringBuilder b = new StringBuilder(p >= 0 ? p + "%" : "—");
            if (!s.isNull("batteryWatts")) b.append("  ").append(String.format(Locale.US, "%.1fW", s.optDouble("batteryWatts", 0)));
            if (!s.isNull("batteryTempC")) b.append("  ").append(s.optInt("batteryTempC")).append("°C");
            return b.toString();
        }

        private String netLine(JSONObject s) {
            if (s == null || s.isNull("netDownBps")) return "—";
            long down = s.optLong("netDownBps", 0);
            long up = s.optLong("netUpBps", 0);
            return "↓" + rate(down) + "  ↑" + rate(up);
        }

        private String rate(long bps) {
            if (bps < 1024) return bps + "B/s";
            if (bps < 1048576) return String.format(Locale.US, "%.0fKB/s", bps / 1024.0);
            return String.format(Locale.US, "%.1fMB/s", bps / 1048576.0);
        }

        private String compactText(JSONObject s) {
            return "CPU " + pct(s, "cpuPercent") + "  GPU " + pct(s, "gpuPercent")
                    + "  RAM " + pct(s, "ramPercent");
        }

        private android.graphics.RectF measureString(String str, float size) {
            text.setTextSize(size);
            float w = text.measureText(str);
            Paint.FontMetrics fm = text.getFontMetrics();
            return new RectF(0, 0, w, fm.descent - fm.ascent);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            JSONObject s = snapshot;
            int w, h;
            if (!expanded) {
                String line = compactText(s);
                RectF r = measureString(line, dp(11.5f));
                w = Math.round(r.width() + dp(22));
                h = dp(34);
            } else {
                w = dp(268);
                h = dp(204);
            }
            lastW = w; lastH = h;
            setMeasuredDimension(w, h);
        }

        @Override protected void onDraw(Canvas canvas) {
            JSONObject s = snapshot;
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            rect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f);
            float rad = dp(expanded ? 14 : 12);
            bg.setColor(0xF2121417);
            canvas.drawRoundRect(rect, rad, rad, bg);
            stroke.setColor(0x554F9CFF);
            canvas.drawRoundRect(rect, rad, rad, stroke);

            if (!expanded) {
                drawCompact(canvas, s, w, h);
            } else {
                drawExpanded(canvas, s, w, h);
            }
        }

        private void drawCompact(Canvas canvas, JSONObject s, float w, float h) {
            float size = dp(11.5f);
            text.setTextSize(size);
            text.setTypeface(mono);
            float x = dp(11);
            float baseline = h / 2f - (text.getFontMetrics().ascent + text.getFontMetrics().descent) / 2f;
            x = part(canvas, "CPU ", colCpu, x, baseline);
            x = part(canvas, pct(s, "cpuPercent"), colValue, x, baseline);
            x += dp(8);
            x = part(canvas, "GPU ", colGpu, x, baseline);
            x = part(canvas, pct(s, "gpuPercent"), colValue, x, baseline);
            x += dp(8);
            x = part(canvas, "RAM ", colRam, x, baseline);
            part(canvas, pct(s, "ramPercent"), colValue, x, baseline);
        }

        private float part(Canvas canvas, String str, int color, float x, float baseline) {
            text.setColor(color);
            canvas.drawText(str, x, baseline, text);
            return x + text.measureText(str);
        }

        private void drawExpanded(Canvas canvas, JSONObject s, float w, float h) {
            float size = dp(10.5f);
            float small = dp(9f);
            float rowH = dp(19);
            float x = dp(12);
            float right = w - dp(12);
            float headBase = dp(18);

            // Header dot + title + clock
            text.setTypeface(mono);
            text.setTextSize(small);
            canvas.drawCircle(x + dp(3), headBase - dp(3), dp(3), dotPaint(colGpu));
            text.setColor(colDim);
            text.setLetterSpacing(0.08f);
            canvas.drawText("PERFORMANCE", x + dp(11), headBase, text);
            text.setLetterSpacing(0f);
            String time = timeString(s);
            text.setColor(colDim);
            canvas.drawText(time, right - text.measureText(time), headBase, text);

            float y = dp(36);
            y = row(canvas, "CPU", colCpu, pct(s, "cpuPercent"), join(mhz(s, "cpuClockMhz"), temp(s, "cpuTempC")), x, right, y, rowH, size, small);
            y = row(canvas, "GPU", colGpu, pct(s, "gpuPercent"), join(mhz(s, "gpuClockMhz"), temp(s, "gpuTempC")), x, right, y, rowH, size, small);
            String ramVal = "—";
            if (s != null) {
                long total = s.optLong("ramTotal", 0);
                long used = s.optLong("ramUsed", 0);
                if (total > 0) ramVal = pct(s, "ramPercent") + "  " + gb(used) + "/" + gb(total);
            }
            y = row(canvas, "RAM", colRam, ramVal, null, x, right, y, rowH, size, small);
            String vramVal = "—";
            if (s != null && !s.isNull("vramUsed")) {
                long vu = s.optLong("vramUsed", 0);
                long vt = s.optLong("vramTotal", 0);
                vramVal = vt > 0 ? gb(vu) + "/" + gb(vt) : gb(vu);
            }
            y = row(canvas, "VRAM", colVram, vramVal, null, x, right, y, rowH, size, small);
            y = row(canvas, "BAT", colBat, batteryLine(s), null, x, right, y, rowH, size, small);
            y = row(canvas, "NET", colAccent, netLine(s), null, x, right, y, rowH, size, small);

            // Sparkline: CPU, GPU, RAM
            float top = y + dp(1);
            float bottom = h - dp(10);
            if (bottom - top >= dp(14) && histCount > 1) {
                stroke.setColor(0x1FFFFFFF);
                canvas.drawLine(x, top, right, top, stroke);
                canvas.save();
                canvas.clipRect(x, top, right, bottom);
                drawSeries(canvas, cpuHist, colCpu, x, top, right, bottom);
                drawSeries(canvas, gpuHist, colGpu, x, top, right, bottom);
                drawSeries(canvas, ramHist, colRam, x, top, right, bottom);
                canvas.restore();
            }
        }

        private String timeString(JSONObject s) {
            try {
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault());
                return f.format(new java.util.Date(s != null ? s.optLong("timeMs", System.currentTimeMillis()) : System.currentTimeMillis()));
            } catch (Throwable e) { return ""; }
        }

        private String join(String a, String b) {
            if (a == null && b == null) return null;
            if (a == null) return b;
            if (b == null) return a;
            return a + " " + b;
        }

        private float row(Canvas canvas, String label, int color, String value, String sub,
                          float x, float right, float baseline, float rowH, float size, float small) {
            text.setTextSize(size);
            text.setTypeface(mono);
            text.setColor(color);
            canvas.drawText(label, x, baseline, text);
            text.setColor(colValue);
            float subW = 0f;
            if (sub != null) {
                text.setTextSize(small);
                subW = text.measureText(sub) + dp(6);
                text.setColor(colDim);
                canvas.drawText(sub, right - text.measureText(sub), baseline, text);
            }
            text.setTextSize(size);
            text.setColor(colValue);
            float vx = x + dp(36);
            float maxV = right - subW - vx;
            float vw = text.measureText(value);
            if (vw > maxV && maxV > 0) {
                text.setTextScaleX(maxV / vw);
            } else {
                text.setTextScaleX(1f);
            }
            canvas.drawText(value, vx, baseline, text);
            text.setTextScaleX(1f);
            return baseline + rowH;
        }

        private Paint dotPaint(int color) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(color);
            return p;
        }

        private void drawSeries(Canvas canvas, float[] arr, int color, float left, float top, float right, float bottom) {
            graph.setColor(color);
            float plotW = right - left;
            float plotH = bottom - top;
            float prevX = 0f, prevY = 0f;
            boolean hasPrev = false;
            for (int i = 0; i < histCount; i++) {
                float v = histAt(arr, histHead, histCount, i);
                if (v < 0f) { hasPrev = false; continue; }
                float px = left + plotW * (histCount <= 1 ? 1f : i / (float) (histCount - 1));
                float py = bottom - plotH * Math.max(0f, Math.min(100f, v)) / 100f;
                if (hasPrev) canvas.drawLine(prevX, prevY, px, py, graph);
                prevX = px; prevY = py; hasPrev = true;
            }
        }
    }
}
