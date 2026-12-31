package dev.t310companion;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;

/** Optional foreground status notification for persistent T310 monitoring and quick ANC switches. */
public class StatusService extends Service implements T310App.Watcher {
    private static final int NOTIFICATION_ID = 1;
    private static final long STOP_GRACE_MS = 45_000L;
    private static final String ACTION_SET_NOISE = "dev.t310companion.SET_NOISE";
    private static final String EXTRA_MODE = "mode";

    private static StatusService running;
    private final Handler main = new Handler(Looper.getMainLooper());
    private T310App app;
    private String lastSignature = "";
    private boolean stopPending;
    private int lastStartId;

    static void start(Context context) {
        try {
            context.startForegroundService(new Intent(context, StatusService.class));
        } catch (RuntimeException e) {
            Log.i("T310Service", "Unable to start foreground service: " + e.getMessage());
        }
    }

    static void stop() {
        if (running != null) running.stopSelf(running.lastStartId);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;
        app = T310App.of(this);
        app.watch(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, buildNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIFICATION_ID, buildNotification());
            }
        } catch (RuntimeException e) {
            Log.w("T310Service", "startForeground failed", e);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_SET_NOISE.equals(intent.getAction())) {
            String mode = intent.getStringExtra(EXTRA_MODE);
            if (mode != null) app.setNoiseSoon(mode);
        }
        lastSignature = "";
        onChanged();
        return START_NOT_STICKY;
    }

    @Override
    public void onChanged() {
        if (app.isConnected()) {
            stopPending = false;
            main.removeCallbacks(delayedStop);
        } else if (!stopPending) {
            stopPending = true;
            main.postDelayed(delayedStop, STOP_GRACE_MS);
        }
        String sig = buildSummary() + "|" + app.mode() + "|" + app.isConnected();
        if (sig.equals(lastSignature)) return;
        lastSignature = sig;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification());
    }

    private final Runnable delayedStop = new Runnable() {
        @Override
        public void run() {
            stopSelf(lastStartId);
            stopPending = false;
        }
    };

    private String buildSummary() {
        if (!app.isConnected()) return getString(R.string.status_disconnected);
        Battery bat = app.battery();
        List<String> parts = new ArrayList<>();
        if (bat.left != null) parts.add("L " + bat.left + "%" + (bat.chargingLeft ? "+" : ""));
        if (bat.right != null) parts.add("R " + bat.right + "%" + (bat.chargingRight ? "+" : ""));
        if (bat.box != null) parts.add("Case " + bat.box + "%" + (bat.chargingBox ? "+" : ""));
        return parts.isEmpty() ? getString(R.string.status_connected) : String.join("  ", parts);
    }

    private Notification buildNotification() {
        String title = app.deviceDisplayName();
        Notification.Builder b = new Notification.Builder(this, T310App.CHANNEL_STATUS)
                .setSmallIcon(R.drawable.ic_mark)
                .setColor(getColor(R.color.accent))
                .setContentTitle(title)
                .setContentText(buildSummary())
                .setContentIntent(app.openAppIntent())
                .setCategory(Notification.CATEGORY_STATUS)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(true);
        if (app.isConnected()) {
            b.setSubText(getString(Modes.label(app.mode())));
            b.addAction(noiseAction(1, "ANC", R.string.mode_anc));
            b.addAction(noiseAction(2, "TRANSPARENCY", R.string.mode_transparency));
            b.addAction(noiseAction(3, "OFF", R.string.mode_normal));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    static PendingIntent setNoisePendingIntent(Context ctx, int code, String mode) {
        Intent intent = new Intent(ctx, StatusService.class)
                .setAction(ACTION_SET_NOISE)
                .putExtra(EXTRA_MODE, mode);
        return PendingIntent.getForegroundService(ctx, code, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Action noiseAction(int code, String mode, int labelRes) {
        PendingIntent pi = setNoisePendingIntent(this, code, mode);
        Icon icon = Icon.createWithResource(this, R.drawable.ic_mark);
        return new Notification.Action.Builder(icon, getString(labelRes), pi).build();
    }

    @Override
    public void onDestroy() {
        running = null;
        app.unwatch(this);
        main.removeCallbacks(delayedStop);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
