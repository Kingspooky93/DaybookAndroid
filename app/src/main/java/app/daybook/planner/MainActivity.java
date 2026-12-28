package app.daybook.planner;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class MainActivity extends Activity {
    private static final String PAGE = "file:///android_asset/index.html";
    private static final String VIEWED_DAY = "daybook.viewedDay";
    private static final int PICK_FILE = 10, SAVE_FILE = 11, NOTIFICATIONS = 12;
    private static final int STEP_ACTIVITY = 13, STEP_NOTIFICATIONS = 14;
    private WebView web;
    private ValueCallback<Uri[]> picker;
    private String backupText;
    private volatile String viewedDay = "";

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) viewedDay = saved.getString(VIEWED_DAY, "");
        setVolumeControlStream(android.media.AudioManager.STREAM_ALARM);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setBackgroundColor(0xfff6f7f3);
        web.addJavascriptInterface(new Bridge(), "DaybookAndroid");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !PAGE.equals(request.getUrl().toString());
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (picker != null) picker.onReceiveValue(null);
                picker = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*");
                startActivityForResult(intent, PICK_FILE);
                return true;
            }
        });
        FrameLayout content = new FrameLayout(this);
        content.setBackgroundColor(0xfff6f7f3);
        content.addView(web, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int topGap = Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, 12, getResources().getDisplayMetrics()));
        content.setPadding(0, topGap, 0, 0);
        if (Build.VERSION.SDK_INT >= 35) {
            getWindow().setDecorFitsSystemWindows(false);
            int topTypes = WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout();
            content.setPadding(0, windowTopInset(topTypes) + topGap, 0, 0);
            content.setOnApplyWindowInsetsListener((view, insets) -> {
                var controller = view.getWindowInsetsController();
                if (controller != null) controller.setSystemBarsAppearance(
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
                var safe = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                // Window metrics are independent of insets already consumed higher in the view tree.
                int safeTop = Math.max(safe.top, windowTopInset(topTypes));
                view.setPadding(safe.left, safeTop + topGap, safe.right, safe.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(content);
        content.requestApplyInsets();
        web.loadUrl(PAGE);
    }

    @android.annotation.TargetApi(30)
    private int windowTopInset(int types) {
        return getWindowManager().getCurrentWindowMetrics().getWindowInsets()
            .getInsetsIgnoringVisibility(types).top;
    }

    @Override protected void onResume() {
        super.onResume();
        AlarmReceiver.refreshAsync(this);
        if (web != null) web.evaluateJavascript("if (typeof render === 'function') render()", null);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(VIEWED_DAY, viewedDay);
    }

    private final class Bridge {
        @JavascriptInterface public String stepTrackerStatus() { return StepTrackerService.status(MainActivity.this); }
        @JavascriptInterface public long stepsForDate(String date) { return StepTrackerService.stepsForDate(MainActivity.this, date); }
        @JavascriptInterface public void toggleStepTracker() { runOnUiThread(MainActivity.this::toggleStepTracker); }
        @JavascriptInterface public String readViewedDay() { return viewedDay; }
        @JavascriptInterface public void rememberViewedDay(String day) { viewedDay = day; }

        @JavascriptInterface public String readSchedule() {
            // Use an explicit marker because the WebView bridge can coerce a null string.
            try {
                String saved = ScheduleStorage.read(MainActivity.this, true);
                return saved == null ? "daybook:no-saved-schedule" : saved;
            } catch (RuntimeException error) {
                Log.e("Daybook", "Could not read the schedule", error);
                return "daybook:schedule-read-failed";
            }
        }

        @JavascriptInterface public boolean saveSchedule(String schedule) {
            synchronized (AlarmReceiver.class) {
                if (!ScheduleStorage.save(MainActivity.this, schedule)) return false;
                AlarmReceiver.refreshAsync(MainActivity.this);
                return true;
            }
        }

        @JavascriptInterface public void checkAlarms() { runOnUiThread(MainActivity.this::checkAlarmPermissions); }
        @JavascriptInterface public boolean isRinging() { return AlarmService.isRinging(); }
        @JavascriptInterface public void stopRinging() { stopService(new Intent(MainActivity.this, AlarmService.class)); }

        @JavascriptInterface public void downloadBackup(String name, String text) {
            runOnUiThread(() -> {
                backupText = text;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, name);
                startActivityForResult(intent, SAVE_FILE);
            });
        }

    }

    private void toggleStepTracker() {
        String status = StepTrackerService.status(this);
        if ("running".equals(status)) {
            stopService(new Intent(this, StepTrackerService.class));
        } else if (!"starting".equals(status) && !"unsupported".equals(status)) {
            if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACTIVITY_RECOGNITION}, STEP_ACTIVITY);
            } else startStepTracking();
        }
    }

    private void startStepTracking() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            && !getPreferences(MODE_PRIVATE).getBoolean("askedStepNotifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedStepNotifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, STEP_NOTIFICATIONS);
        } else StepTrackerService.start(this);
    }

    private void checkAlarmPermissions() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
        } else if (Build.VERSION.SDK_INT >= 31 && !getSystemService(AlarmManager.class).canScheduleExactAlarms()) {
            new AlertDialog.Builder(this).setTitle("Allow exact alarms")
                .setMessage("Enable Daybook under Alarms & reminders so events can ring on time while the app is closed.")
                .setNegativeButton("Not now", (dialog, which) -> message("Your alarm preference is saved, but alarms are not enabled."))
                .setPositiveButton("Open settings", (dialog, which) -> startActivity(
                    new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName()))))
                .show();
        } else {
            AlarmReceiver.refreshAsync(this);
            if (!getSystemService(NotificationManager.class).areNotificationsEnabled()) {
                new AlertDialog.Builder(this).setTitle("Enable alarm notifications")
                    .setMessage("Allow Daybook notifications to show the Stop button when an alarm rings.")
                    .setNegativeButton("Not now", null)
                    .setPositiveButton("Open settings", (dialog, which) -> startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())))
                    .show();
            } else if (Build.VERSION.SDK_INT >= 34 && !getSystemService(NotificationManager.class).canUseFullScreenIntent()) {
                new AlertDialog.Builder(this).setTitle("Show alarms on the lock screen")
                    .setMessage("Allow full-screen notifications for Daybook to show a large Stop button while the phone is locked.")
                    .setNegativeButton("Not now", null)
                    .setPositiveButton("Open settings", (dialog, which) -> startActivity(
                        new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + getPackageName()))))
                    .show();
            }
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == STEP_ACTIVITY) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startStepTracking();
            else message("Allow Physical activity to track steps.");
        }
        if (request == STEP_NOTIFICATIONS) StepTrackerService.start(this);
        if (request == NOTIFICATIONS) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) checkAlarmPermissions();
            else message("Daybook needs notification permission for the alarm's Stop button.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_FILE && picker != null) {
            picker.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            picker = null;
        }
        if (request == SAVE_FILE) {
            String text = backupText;
            backupText = null;
            if (result != RESULT_OK || data == null || data.getData() == null) return;
            try (OutputStream output = getContentResolver().openOutputStream(data.getData(), "wt")) {
                if (output == null || text == null) throw new IOException("Backup output was not available");
                output.write(text.getBytes(StandardCharsets.UTF_8));
                message("Daybook backup saved.");
            } catch (IOException | SecurityException error) {
                Log.e("Daybook", "Could not write backup", error);
                message("Could not save the Daybook backup.");
            }
        }
    }

    void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }
}
