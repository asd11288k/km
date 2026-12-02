package com.autoclaw.proxy;

import android.content.Context;
import android.content.SharedPreferences;

public final class Prefs {
    private static final String NAME = "autoclaw_proxy_prefs";
    private static final String KEY_PORT = "port";
    private static final String KEY_ALLOW_LAN = "allow_lan";
    private static final String KEY_AUTO_START = "auto_start";

    private Prefs() {}

    public static int getPort(Context context) {
        SharedPreferences sp = context.getSharedPreferences(NAME, Context.MODE_PRIVATE);
        int p = sp.getInt(KEY_PORT, 8080);
        return (p >= 1024 && p <= 65535) ? p : 8080;
    }

    public static void setPort(Context context, int port) {
        if (port < 1024) port = 1024;
        if (port > 65535) port = 65535;
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_PORT, port).apply();
    }

    public static boolean isAllowLan(Context context) {
        return context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ALLOW_LAN, false);
    }

    public static void setAllowLan(Context context, boolean allow) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ALLOW_LAN, allow).apply();
    }

    public static boolean isAutoStart(Context context) {
        return context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_START, true);
    }

    public static void setAutoStart(Context context, boolean enabled) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_START, enabled).apply();
    }

    public static String listenAddr(Context context) {
        String host = isAllowLan(context) ? "0.0.0.0" : "127.0.0.1";
        return host + ":" + getPort(context);
    }

    public static String consoleUrl(Context context) {
        return "http://127.0.0.1:" + getPort(context);
    }
}
