package app.daybook.planner;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class AlarmReceiver extends BroadcastReceiver {
    private static final String RING = "app.daybook.planner.RING";
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    static SharedPreferences store(Context context) {
        return context.getSharedPreferences("daybook", Context.MODE_PRIVATE);
    }

    static void refreshAsync(Context context) {
        Context app = context.getApplicationContext();
        WORK.execute(() -> refresh(app, null));
    }

    @Override public void onReceive(Context context, Intent intent) {
        PendingResult result = goAsync();
        Context app = context.getApplicationContext();
        Long fired = RING.equals(intent.getAction()) ? intent.getLongExtra("at", -1L) : null;
        WORK.execute(() -> {
            try { refresh(app, fired); }
            finally { result.finish(); }
        });
    }

    private static synchronized void refresh(Context context, Long fired) {
        try {
            AlarmManager manager = context.getSystemService(AlarmManager.class);
            SharedPreferences prefs = store(context);
            if (fired != null && fired != prefs.getLong("nextAlarm", -1L)) return;
            if (android.os.Build.VERSION.SDK_INT >= 31 && !manager.canScheduleExactAlarms()) return;
            long now = System.currentTimeMillis();
            if (fired == null && prefs.getLong("nextAlarm", -1L) <= now
                && prefs.getLong("nextAlarm", -1L) > now - 60_000L) {
                // Let the exact-alarm broadcast deliver the due event.
                return;
            }
            String raw = ScheduleStorage.read(context, false);
            JSONObject schedule = raw == null ? null : new JSONObject(raw);
            if (fired != null && schedule != null && fired <= now && now - fired < 300_000L) {
                Alarm current = nextAlarm(schedule, fired);
                if (current != null && current.at == fired) {
                    try {
                        context.startForegroundService(new Intent(context, AlarmService.class)
                            .putExtra("title", current.title).putExtra("sound", current.sound));
                    } catch (RuntimeException error) {
                        Log.e("Daybook", "Could not start alarm playback", error);
                    }
                }
            }
            Alarm next = schedule == null ? null : nextAlarm(schedule, now + 1L);
            Intent intent = new Intent(context, AlarmReceiver.class).setAction(RING);
            if (next == null) {
                PendingIntent pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
                if (pending != null) manager.cancel(pending);
                prefs.edit().remove("nextAlarm").apply();
            } else {
                PendingIntent pending = PendingIntent.getBroadcast(context, 0, intent.putExtra("at", next.at),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
                manager.setAlarmClock(new AlarmManager.AlarmClockInfo(next.at, open), pending);
                prefs.edit().putLong("nextAlarm", next.at).apply();
            }
        } catch (JSONException | RuntimeException error) {
            Log.e("Daybook", "Could not refresh Android alarms", error);
        }
    }

    private static final class Alarm {
        final long at;
        final String title;
        final String sound;
        Alarm(long at, String title, String sound) { this.at = at; this.title = title; this.sound = sound; }
    }

    private record Reminder(int start, int lead, String title, String sound, String stepId) {}

    private static List<Reminder> reminders(JSONObject event, JSONArray steps) throws JSONException {
        List<Reminder> result = new ArrayList<>();
        String title = event.getString("title");
        String sound = event.optString("alarmSound", "");
        if (!event.isNull("alarmMinutes") && !event.isNull("start")) {
            result.add(new Reminder(event.getInt("start"), event.getInt("alarmMinutes"), title, sound, null));
        }
        if (steps != null) for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.getJSONObject(i);
            if (!step.isNull("alarmMinutes") && !step.isNull("start")) {
                result.add(new Reminder(step.getInt("start"), step.getInt("alarmMinutes"),
                    title + ": " + step.getString("title"), sound, step.getString("id")));
            }
        }
        return result;
    }

    private static boolean isChecked(JSONObject completed, JSONObject event, JSONArray steps,
        String key, String stepId) throws JSONException {
        if (stepId != null) return completed.optBoolean(key + ":" + stepId);
        if (steps == null || !"active".equals(event.optString("kind"))) return completed.optBoolean(key);
        boolean hasTasks = false;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.getJSONObject(i);
            if (!"active".equals(step.optString("kind"))) continue;
            hasTasks = true;
            if (!completed.optBoolean(key + ":" + step.getString("id"))) return false;
        }
        return hasTasks || completed.optBoolean(key);
    }

    private static Alarm nextAlarm(JSONObject schedule, long from) throws JSONException {
        ZoneId zone = ZoneId.systemDefault();
        long firstDay = Instant.ofEpochMilli(from).atZone(zone).toLocalDate().toEpochDay();
        Alarm earliest = null;
        int matches = 0;
        JSONArray events = schedule.getJSONArray("events");
        JSONObject completed = schedule.getJSONObject("completed");
        Set<Long> mutedDays = values(schedule.optJSONArray("mutedAlarmDays"));
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.getJSONObject(i);
            JSONObject multi = event.optJSONObject("multi");
            JSONArray steps = multi == null ? null : multi.optJSONArray("steps");
            List<Reminder> alarms = reminders(event, steps);
            if (alarms.isEmpty()) continue;
            String eventId = event.getString("id");
            long anchor = event.getLong("day");
            long until = LocalDate.of(9999, 12, 31).toEpochDay();
            long limit = Long.MAX_VALUE, interval = 1;
            int weekStart = 1;
            String frequency = "";
            boolean includeAnchor = false;
            Set<Long> excluded = new HashSet<>();
            Set<Long> days = new HashSet<>();
            JSONObject rule = event.optJSONObject("repeat");
            if (rule != null) {
                frequency = rule.getString("frequency");
                interval = rule.optLong("interval", 1);
                until = Math.min(until, rule.optLong("until", until));
                limit = rule.optLong("count", Long.MAX_VALUE);
                weekStart = rule.optInt("weekStart", 1);
                includeAnchor = rule.optBoolean("includeAnchor");
                excluded = values(rule.optJSONArray("excluded"));
                days = values(rule.optJSONArray("days"));
            } else until = anchor;
            LocalDate startDate = LocalDate.ofEpochDay(anchor);
            long anchorWeek = anchor - Math.floorMod(startDate.getDayOfWeek().getValue() % 7 - weekStart, 7);
            for (Reminder reminder : alarms) {
                long count = 0L;
                long start = limit == Long.MAX_VALUE ? Math.max(anchor, firstDay - reminder.start() / 1440) : anchor;
                for (long day = start; day <= until; day++) {
                    LocalDate date = LocalDate.ofEpochDay(day);
                    long at = date.atStartOfDay().plusMinutes(reminder.start()).atZone(zone).toInstant().toEpochMilli()
                        - reminder.lead() * 60_000L;
                    if (earliest != null && at > earliest.at) break;
                    int weekday = date.getDayOfWeek().getValue() % 7;
                    long week = day - Math.floorMod(weekday - weekStart, 7);
                    long monthDistance = (date.getYear() - startDate.getYear()) * 12L + date.getMonthValue() - startDate.getMonthValue();
                    boolean matchesRule = switch (frequency) {
                        case "daily" -> (day - anchor) % interval == 0;
                        case "weekly" -> days.contains((long) weekday) && (week - anchorWeek) / 7 % interval == 0;
                        case "monthly" -> date.getDayOfMonth() == startDate.getDayOfMonth() && monthDistance % interval == 0;
                        case "yearly" -> date.getMonth() == startDate.getMonth() && date.getDayOfMonth() == startDate.getDayOfMonth()
                            && (date.getYear() - startDate.getYear()) % interval == 0;
                        default -> day == anchor;
                    };
                    if (!matchesRule && !(includeAnchor && day == anchor)) continue;
                    if (++count > limit) break;
                    if (at < from || excluded.contains(day) || mutedDays.contains(day)
                        || isChecked(completed, event, steps, eventId + ":" + day, reminder.stepId())) continue;
                    if (earliest == null || at < earliest.at) {
                        earliest = new Alarm(at, reminder.title(), reminder.sound());
                        matches = 1;
                    } else if (at == earliest.at) matches++;
                    break;
                }
            }
        }
        return matches > 1 ? new Alarm(earliest.at, earliest.title + " and " + (matches - 1) + " more", earliest.sound) : earliest;
    }

    private static Set<Long> values(JSONArray array) throws JSONException {
        Set<Long> result = new HashSet<>();
        if (array != null) for (int i = 0; i < array.length(); i++) result.add(array.getLong(i));
        return result;
    }
}
