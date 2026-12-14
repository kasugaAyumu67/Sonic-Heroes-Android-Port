package com.heroesrecomp.sonicheroes;

import android.app.Application;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Runs before any Activity. Writes java-log.txt into the app's external
 * files folder (Android/data/com.heroesrecomp.sonicheroes/files) so that a
 * startup crash leaves something to read, even when the native log never
 * gets created.
 */
public class CrashLogApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        log("app created");

        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            StringWriter sw = new StringWriter();
            throwable.printStackTrace(new PrintWriter(sw));
            log("uncaught on " + thread.getName() + ":\n" + sw);
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
    }

    private void log(String message) {
        try {
            File dir = getExternalFilesDir(null);
            if (dir == null) {
                dir = getFilesDir();
            }
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            try (FileOutputStream out = new FileOutputStream(new File(dir, "java-log.txt"), true)) {
                out.write((stamp + " " + message + "\n").getBytes("UTF-8"));
            }
        } catch (Throwable ignored) {
            // Logging must never crash the app.
        }
    }
}
