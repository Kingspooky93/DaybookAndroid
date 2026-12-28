package app.daybook.planner;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

final class ScheduleStorage {
    private ScheduleStorage() {}

    static synchronized String read(Context context, boolean initializeRecovery) {
        var preferences = AlarmReceiver.store(context);
        String saved = preferences.getString("schedule", null);
        AtomicFile recovery = recoveryFile(context);
        if (saved != null) {
            if (initializeRecovery && !recovery.getBaseFile().isFile()) {
                try {
                    validate(saved);
                    writeRecovery(recovery, saved);
                } catch (JSONException error) {
                    Log.e("Daybook", "Could not initialize the schedule recovery copy", error);
                }
            }
            return saved;
        }
        try {
            String restored = new String(recovery.readFully(), StandardCharsets.UTF_8);
            validate(restored);
            if (!preferences.edit().putString("schedule", restored).commit()) {
                Log.e("Daybook", "Could not copy the recovered schedule back to preferences");
            }
            return restored;
        } catch (FileNotFoundException missing) {
            if (!recovery.getBaseFile().exists()) return null;
            throw new IllegalStateException("Could not open the schedule recovery copy", missing);
        } catch (IOException | JSONException error) {
            throw new IllegalStateException("Could not read the schedule recovery copy", error);
        }
    }

    static synchronized boolean save(Context context, String schedule) {
        if (!AlarmReceiver.store(context).edit().putString("schedule", schedule).commit()) return false;
        writeRecovery(recoveryFile(context), schedule);
        return true;
    }

    private static void validate(String saved) throws JSONException {
        JSONObject schedule = new JSONObject(saved);
        schedule.getJSONArray("events");
        schedule.getJSONObject("completed");
        if (schedule.has("templates")) schedule.getJSONArray("templates");
    }

    private static AtomicFile recoveryFile(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "daybook-schedule.json"));
    }

    private static void writeRecovery(AtomicFile file, String schedule) {
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(schedule.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (IOException error) {
            file.failWrite(output);
            Log.e("Daybook", "Could not write the schedule recovery copy", error);
        }
    }
}
