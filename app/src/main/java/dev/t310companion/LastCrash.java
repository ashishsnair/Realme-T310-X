package dev.t310companion;

import android.content.SharedPreferences;
import java.io.PrintWriter;
import java.io.StringWriter;

/** Saves the last uncaught crash locally so hardware testing issues can be inspected. */
final class LastCrash {
    private static final String KEY = "last_crash";

    private LastCrash() {}

    static void watch(final SharedPreferences prefs) {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String text = sw.toString();
                if (text.length() > 4000) text = text.substring(0, 4000);
                prefs.edit().putString(KEY, text).commit();
                if (previous != null) previous.uncaughtException(t, e);
            }
        });
    }

    static String read(SharedPreferences prefs) {
        return prefs.getString(KEY, null);
    }

    static void clear(SharedPreferences prefs) {
        prefs.edit().remove(KEY).apply();
    }
}
