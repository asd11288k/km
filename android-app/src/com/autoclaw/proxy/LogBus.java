package com.autoclaw.proxy;

import android.os.Handler;
import android.os.Looper;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

public final class LogBus {
    public static final int STATE_STOPPED = 0;
    public static final int STATE_STARTING = 1;
    public static final int STATE_RUNNING = 2;
    public static final int STATE_ERROR = 3;

    public interface StateListener {
        void onStateChanged(int state, String detail);
    }

    public interface LogListener {
        void onLogLine(String line);
    }

    private static final int MAX_LINES = 800;
    private static final Pattern ANSI_PATTERN = Pattern.compile("\\u001B\\[[;\\d]*m");
    private static final Object LOCK = new Object();
    private static final ArrayDeque<String> LINES = new ArrayDeque<String>(MAX_LINES);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<StateListener> STATE_LISTENERS = new CopyOnWriteArraySet<StateListener>();
    private static final CopyOnWriteArraySet<LogListener> LOG_LISTENERS = new CopyOnWriteArraySet<LogListener>();

    private static final AtomicReference<Integer> STATE_REF = new AtomicReference<Integer>(STATE_STOPPED);
    private static volatile String statusDetail = "\u672a\u542f\u52a8";

    private LogBus() {}

    public static int getState() {
        return STATE_REF.get().intValue();
    }

    public static String getStatusDetail() {
        return statusDetail;
    }

    public static void append(String rawLine) {
        if (rawLine == null) return;
        String clean = ANSI_PATTERN.matcher(rawLine).replaceAll("").trim();
        if (clean.length() == 0) return;
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        final String entry = "[" + ts + "] " + clean;
        synchronized (LOCK) {
            if (LINES.size() >= MAX_LINES) {
                LINES.removeFirst();
            }
            LINES.addLast(entry);
        }
        MAIN_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                for (LogListener l : LOG_LISTENERS) {
                    l.onLogLine(entry);
                }
            }
        });
    }

    public static String snapshot() {
        StringBuilder sb = new StringBuilder();
        synchronized (LOCK) {
            boolean first = true;
            for (String s : LINES) {
                if (!first) sb.append('\n');
                sb.append(s);
                first = false;
            }
        }
        return sb.toString();
    }

    public static void clear() {
        synchronized (LOCK) {
            LINES.clear();
        }
    }

    public static void updateState(final int newState, final String detail) {
        STATE_REF.set(newState);
        statusDetail = detail;
        MAIN_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                for (StateListener l : STATE_LISTENERS) {
                    l.onStateChanged(newState, detail);
                }
            }
        });
    }

    public static void addStateListener(StateListener l) {
        STATE_LISTENERS.add(l);
        l.onStateChanged(getState(), statusDetail);
    }

    public static void removeStateListener(StateListener l) {
        STATE_LISTENERS.remove(l);
    }

    public static void addLogListener(LogListener l) {
        LOG_LISTENERS.add(l);
    }

    public static void removeLogListener(LogListener l) {
        LOG_LISTENERS.remove(l);
    }
}
