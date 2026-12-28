package app.daybook.planner;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import java.time.Instant;
import java.time.ZoneId;

public final class StepTrackerService extends Service implements SensorEventListener {
    private static final String CHANNEL = "daybook-step-tracker";
    private static final String STOP = "app.daybook.planner.STOP_STEPS";
    private static final int NOTIFICATION_ID = 2;
    private static volatile String status = "off";
    private SensorManager sensors;
    private long lastTimestamp;
    private long previous = -1;
    private int bootCount;

    static Sensor stepCounter(Context context) {
        SensorManager manager = context.getSystemService(SensorManager.class);
        if (manager == null) return null;
        Sensor wakeUp = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER, true);
        return wakeUp == null ? manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) : wakeUp;
    }

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("daybook_steps", Context.MODE_PRIVATE);
    }

    static String status(Context context) {
        return stepCounter(context) == null ? "unsupported" : status;
    }

    static long stepsForDate(Context context, String date) {
        return store(context).getLong("day:" + date, 0L);
    }

    static void start(Context context) {
        status = "starting";
        try {
            context.startForegroundService(new Intent(context, StepTrackerService.class));
        } catch (RuntimeException error) {
            Log.e("Daybook", "Could not start step tracking", error);
            status = "error";
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if ("running".equals(status)) return START_STICKY;
        Sensor counter = stepCounter(this);
        if (counter == null) {
            status = "error";
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            NotificationManager notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "Step tracking", NotificationManager.IMPORTANCE_LOW));
            PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE);
            PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, StepTrackerService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
            startForeground(NOTIFICATION_ID, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_steps).setContentTitle("Daybook is tracking steps")
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop tracking", stop).build()).build());

            bootCount = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            SharedPreferences prefs = store(this);
            // Only a system restart of this service should reuse the previous sensor baseline.
            if (intent == null && bootCount >= 0 && prefs.getInt("boot", -2) == bootCount) {
                previous = prefs.getLong("counter", -1L);
                lastTimestamp = prefs.getLong("timestamp", 0L);
            } else prefs.edit().remove("counter").remove("timestamp").apply();
            sensors = getSystemService(SensorManager.class);
            if (!sensors.registerListener(this, counter, SensorManager.SENSOR_DELAY_NORMAL)) {
                throw new IllegalStateException("Step counter registration failed");
            }
            status = "running";
            return START_STICKY;
        } catch (RuntimeException error) {
            Log.e("Daybook", "Step tracking is unavailable", error);
            status = "error";
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_STEP_COUNTER || event.timestamp <= lastTimestamp
            || !Float.isFinite(event.values[0]) || event.values[0] < 0) return;
        long counter = (long) event.values[0];
        long added = previous < 0 || counter < previous ? 0 : counter - previous;
        previous = counter;
        lastTimestamp = event.timestamp;
        SharedPreferences prefs = store(this);
        SharedPreferences.Editor update = prefs.edit().putLong("counter", counter)
            .putLong("timestamp", lastTimestamp).putInt("boot", bootCount);
        if (added > 0) {
            long delayMillis = Math.max(0L, (SystemClock.elapsedRealtimeNanos() - event.timestamp) / 1_000_000);
            String day = Instant.ofEpochMilli(System.currentTimeMillis() - delayMillis)
                .atZone(ZoneId.systemDefault()).toLocalDate().toString();
            update.putLong("day:" + day, prefs.getLong("day:" + day, 0L) + added);
        }
        update.apply();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override public void onDestroy() {
        if (sensors != null) sensors.unregisterListener(this);
        if (!"error".equals(status)) status = "off";
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
