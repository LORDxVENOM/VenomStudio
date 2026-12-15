package ai.venomstudio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import org.json.JSONObject;

/** Keeps model downloads (and local generation) alive while the app is in the background. */
public final class VenomService extends Service {
    public static final String CHANNEL = "venom_background";
    private static final int ID = 1001;
    public static final String ACTION_FOCUS_ON = "ai.venomstudio.FOCUS_ON";
    public static final String ACTION_FOCUS_OFF = "ai.venomstudio.FOCUS_OFF";
    public static final String ACTION_EXIT_FOCUS = "ai.venomstudio.EXIT_FOCUS";

    private static volatile boolean focusMode = false;
    private static volatile Runnable exitFocusHandler;

    public static boolean isFocusMode() { return focusMode; }
    public static void setExitFocusHandler(Runnable r) { exitFocusHandler = r; }

    private final Downloader.Listener listener = new Downloader.Listener() {
        @Override public void onEvent(JSONObject event) {
            String type = event.optString("type", "");
            if ("download".equals(type)) {
                String state = event.optString("state", "");
                String name = event.optString("name", "Model download");
                long done = event.optLong("done", 0);
                long total = event.optLong("total", 0);
                int pct = total > 0 ? (int) Math.min(100, (done * 100L) / total) : 0;
                String text = state + "  " + ModelStore.human(done) + " / " + (total > 0 ? ModelStore.human(total) : "…");
                int speed = event.optInt("speed", 0);
                if (speed > 0) text += "  ·  " + ModelStore.human(speed) + "/s";
                update(name, text, pct, total > 0, "downloading".equals(state));
                if (!focusMode && !Downloader.active()) stopSelfSafely();
            } else if ("generationStart".equals(type)) {
                update(focusMode ? "VenomStudio Focus Mode - Max Performance" : "VenomStudio generating",
                        focusMode ? "Generating (max performance)" : event.optString("model", "Local model"),
                        0, false, true);
            } else if ("generationDone".equals(type)) {
                if (focusMode) showFocusNotification();
                else if (!Downloader.active()) stopSelfSafely();
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        Downloader.addListener(listener);
        Downloader.restore(this);
        startForeground(ID, build("VenomStudio", "Ready for background work", 0, false, false));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        createChannel();
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (ACTION_EXIT_FOCUS.equals(action)) {
            focusMode = false;
            Runnable h = exitFocusHandler;
            if (h != null) { try { h.run(); } catch (Exception ignored) {} }
            showFocusNotification();
            if (!Downloader.active()) stopSelfSafely();
            return START_STICKY;
        } else if (ACTION_FOCUS_ON.equals(action)) {
            focusMode = true;
            showFocusNotification();
            return START_STICKY;
        } else if (ACTION_FOCUS_OFF.equals(action)) {
            focusMode = false;
            if (!Downloader.active()) stopSelfSafely();
            else startForeground(ID, build("VenomStudio", "Ready for background work", 0, false, false));
            return START_STICKY;
        }
        if (focusMode) showFocusNotification();
        else startForeground(ID, build("VenomStudio", "Ready for background work", 0, false, false));
        return START_STICKY;
    }

    @Override public void onDestroy() {
        Downloader.removeListener(listener);
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void stopSelfSafely() {
        if (focusMode) { showFocusNotification(); return; }
        try { stopForeground(true); } catch (Exception ignored) {}
        try { stopSelf(); } catch (Exception ignored) {}
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "VenomStudio background", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Model downloads and local generation");
            try { nm.createNotificationChannel(ch); } catch (Exception ignored) {}
        }
    }

    private void showFocusNotification() {
        if (focusMode) {
            update("VenomStudio Focus Mode - Max Performance", "Downloads paused · background tasks stopped", 0, false, true);
        } else {
            update("VenomStudio", "Ready for background work", 0, false, false);
        }
    }

    private void update(String title, String text, int pct, boolean progress, boolean ongoing) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(ID, build(title, text, pct, progress, ongoing));
        } catch (Exception ignored) {}
    }

    private Notification build(String title, String text, int pct, boolean progress, boolean ongoing) {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);

        Intent exit = new Intent(this, VenomService.class);
        exit.setAction(ACTION_EXIT_FOCUS);
        int sf = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) sf |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent exitPi = PendingIntent.getService(this, 1, exit, sf);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL);
        else b = new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true);
        if (focusMode) {
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Exit Focus", exitPi);
        }
        if (progress) b.setProgress(100, pct, false);
        return b.build();
    }

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, VenomService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {}
    }

    public static void startFocus(Context c) {
        focusMode = true;
        try {
            Intent i = new Intent(c, VenomService.class);
            i.setAction(ACTION_FOCUS_ON);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) { start(c); }
    }

    public static void stopFocus(Context c) {
        focusMode = false;
        try {
            Intent i = new Intent(c, VenomService.class);
            i.setAction(ACTION_FOCUS_OFF);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {}
    }
}
