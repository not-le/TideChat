package com.tidechat.app;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Tiny append-only debug log, readable with {@code run-as com.tidechat.app cat files/debug.log}. */
public final class DebugLog {
    private static File file;

    private DebugLog() {}

    public static void init(Context c) {
        file = new File(c.getFilesDir(), "debug.log");
    }

    public static synchronized void log(String message) {
        if (file == null) return;
        try {
            if (file.length() > 300_000) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
            try (FileWriter writer = new FileWriter(file, true)) {
                writer.write(new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()));
                writer.write(' ');
                writer.write(message == null ? "null" : message);
                writer.write('\n');
            }
        } catch (Throwable ignored) {}
    }

    public static void log(String message, Throwable t) {
        StringBuilder sb = new StringBuilder(message == null ? "" : message);
        if (t != null) {
            sb.append(" :: ").append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append('\n');
            for (StackTraceElement e : t.getStackTrace()) {
                sb.append("    at ").append(e).append('\n');
                if (sb.length() > 6000) break;
            }
        }
        log(sb.toString());
    }
}
