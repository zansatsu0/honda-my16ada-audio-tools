package io.github.zansatsu0.carbtrouter;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class Prefs {
    private static final String PREF_NAME = "car_bt_router_prefs";
    private static final String KEY_CAR_MAC = "car_mac";
    private static final String KEY_CAR_NAME = "car_name";
    private static final String KEY_AUTO_CALL_RESTORE = "auto_call_restore";
    private static final String KEY_SERVICE_ENABLED = "service_enabled";

    private static final List<String> LOG_LINES = new ArrayList<String>();
    private static final int MAX_LOGS = 120;

    public interface LogListener {
        void onLogUpdated();
    }

    private static final List<LogListener> LISTENERS = new ArrayList<LogListener>();

    private Prefs() {}

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static String getCarMac(Context ctx) {
        return sp(ctx).getString(KEY_CAR_MAC, "");
    }

    public static String getCarName(Context ctx) {
        return sp(ctx).getString(KEY_CAR_NAME, "");
    }

    public static void setCarDevice(Context ctx, String mac, String name) {
        sp(ctx).edit()
                .putString(KEY_CAR_MAC, mac == null ? "" : mac)
                .putString(KEY_CAR_NAME, name == null ? "" : name)
                .apply();
    }

    public static boolean isAutoCallRestore(Context ctx) {
        return sp(ctx).getBoolean(KEY_AUTO_CALL_RESTORE, true);
    }

    public static void setAutoCallRestore(Context ctx, boolean enabled) {
        sp(ctx).edit().putBoolean(KEY_AUTO_CALL_RESTORE, enabled).apply();
    }

    public static boolean isServiceEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_SERVICE_ENABLED, false);
    }

    public static void setServiceEnabled(Context ctx, boolean enabled) {
        sp(ctx).edit().putBoolean(KEY_SERVICE_ENABLED, enabled).apply();
    }

    public static synchronized void addLogListener(LogListener l) {
        if (!LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static synchronized void removeLogListener(LogListener l) {
        LISTENERS.remove(l);
    }

    public static void log(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String line = "[" + ts + "] " + msg;
        List<LogListener> copy;
        synchronized (Prefs.class) {
            LOG_LINES.add(line);
            while (LOG_LINES.size() > MAX_LOGS) {
                LOG_LINES.remove(0);
            }
            copy = new ArrayList<LogListener>(LISTENERS);
        }
        for (LogListener l : copy) {
            try {
                l.onLogUpdated();
            } catch (Throwable ignored) {
            }
        }
    }

    public static synchronized String getLogText() {
        StringBuilder sb = new StringBuilder();
        for (int i = LOG_LINES.size() - 1; i >= 0; i--) {
            sb.append(LOG_LINES.get(i)).append("\n");
        }
        return sb.toString();
    }
}
