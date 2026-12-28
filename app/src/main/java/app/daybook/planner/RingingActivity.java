package app.daybook.planner;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class RingingActivity extends Activity {
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable closeWhenStopped = new Runnable() {
        @Override public void run() {
            if (!AlarmService.isRinging()) finish();
            else timer.postDelayed(this, 300);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!AlarmService.isRinging()) {
            finish();
            return;
        }
        setVolumeControlStream(android.media.AudioManager.STREAM_ALARM);
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setBackgroundColor(0xfff6f7f3);
        var title = new TextView(this);
        title.setText("Daybook alarm");
        title.setTextSize(26);
        var stop = new Button(this);
        stop.setText("Stop alarm");
        stop.setOnClickListener(view -> {
            stopService(new Intent(this, AlarmService.class));
            finish();
        });
        layout.addView(title);
        layout.addView(stop);
        setContentView(layout);
    }

    @Override protected void onStart() {
        super.onStart();
        timer.post(closeWhenStopped);
    }

    @Override protected void onStop() {
        timer.removeCallbacks(closeWhenStopped);
        super.onStop();
    }
}
