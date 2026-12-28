package app.daybook.planner;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.os.Handler;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import java.io.IOException;

public final class AlarmService extends Service {
    private static final String CHANNEL = "daybook-alarms";
    private static final String STOP = "app.daybook.planner.STOP";
    private static final long FIVE_MINUTES = 300_000L;
    private static volatile boolean ringing;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::stopAlarm;
    private MediaPlayer player;

    static boolean isRinging() { return ringing; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopAlarm();
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Event alarms", NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(null, null);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        manager.createNotificationChannel(channel);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, RingingActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, AlarmService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        String title = intent.getStringExtra("title");
        Notification.Action stopAction = new Notification.Action.Builder(null, "Stop", stop).build();
        Notification publicAlarm = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm).setContentTitle("Daybook alarm")
            .setCategory(Notification.CATEGORY_ALARM).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open).setOngoing(true).addAction(stopAction).build();
        Notification.Builder notification = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm).setContentTitle(title).setContentText("Daybook event alarm")
            .setCategory(Notification.CATEGORY_ALARM).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicAlarm).setContentIntent(open).setOngoing(true).addAction(stopAction);
        ringing = true;
        if (Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()) notification.setFullScreenIntent(open, true);
        startForeground(1, notification.build());
        timer.removeCallbacks(timeout);
        timer.postDelayed(timeout, FIVE_MINUTES);
        if (player == null) play(intent.getStringExtra("sound"));
        return START_NOT_STICKY;
    }

    private void play(String soundName) {
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            int resource = switch (soundName == null ? "" : soundName) {
                case "chime" -> R.raw.alarm_chime;
                case "pulse" -> R.raw.alarm_pulse;
                case "rise" -> R.raw.alarm_rise;
                default -> 0;
            };
            var sound = resource == 0 ? RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
                : android.net.Uri.parse("android.resource://" + getPackageName() + "/" + resource);
            if (sound == null) sound = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE);
            if (sound == null) throw new IOException("No system alarm tone is configured");
            player.setDataSource(this, sound);
            player.setLooping(true);
            player.setOnPreparedListener(MediaPlayer::start);
            player.setOnErrorListener((media, what, extra) -> {
                Log.e("Daybook", "Alarm audio failed: " + what + "/" + extra);
                releasePlayer();
                return true;
            });
            player.prepareAsync();
        } catch (IOException | RuntimeException error) {
            Log.e("Daybook", "Could not play alarm tone", error);
            releasePlayer();
        }
    }

    private void stopAlarm() {
        timer.removeCallbacks(timeout);
        releasePlayer();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void releasePlayer() {
        if (player == null) return;
        player.release();
        player = null;
    }

    @Override public void onDestroy() {
        ringing = false;
        timer.removeCallbacks(timeout);
        releasePlayer();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
