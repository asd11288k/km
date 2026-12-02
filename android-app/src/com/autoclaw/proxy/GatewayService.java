package com.autoclaw.proxy;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Base64;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

public class GatewayService extends Service {
    public static final String ACTION_START = "com.autoclaw.proxy.ACTION_START";
    public static final String ACTION_STOP = "com.autoclaw.proxy.ACTION_STOP";
    public static final String ACTION_RESTART = "com.autoclaw.proxy.ACTION_RESTART";

    private static final String CHANNEL_ID = "autoclaw_gateway_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final int FLAG_IMMUTABLE = 0x04000000;

    private volatile Process process;
    private volatile boolean stopRequested;
    private PowerManager.WakeLock wakeLock;

    public static void start(Context context) {
        Intent intent = new Intent(context, GatewayService.class);
        intent.setAction(ACTION_START);
        context.startService(intent);
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, GatewayService.class);
        intent.setAction(ACTION_STOP);
        context.startService(intent);
    }

    public static void restart(Context context) {
        Intent intent = new Intent(context, GatewayService.class);
        intent.setAction(ACTION_RESTART);
        context.startService(intent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannelCompat();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopGateway();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_RESTART.equals(action)) {
            startForeground(NOTIFICATION_ID, buildNotification("\u6b63\u5728\u91cd\u542f\u7f51\u5173..."));
            new Thread(new Runnable() {
                @Override
                public void run() {
                    stopGateway();
                    try { Thread.sleep(350); } catch (InterruptedException ignored) {}
                    startGateway();
                }
            }).start();
            return START_STICKY;
        }
        startForeground(NOTIFICATION_ID, buildNotification("\u6b63\u5728\u542f\u52a8 AutoClaw2API..."));
        if (!isProcessAlive(process)) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    startGateway();
                }
            }).start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopGateway();
        super.onDestroy();
    }

    private boolean isProcessAlive(Process p) {
        if (p == null) return false;
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    private void startGateway() {
        if (isProcessAlive(process)) return;
        stopRequested = false;
        final int port = Prefs.getPort(this);
        final String listenAddr = Prefs.listenAddr(this);
        LogBus.updateState(LogBus.STATE_STARTING, "\u6b63\u5728\u542f\u52a8 " + listenAddr);
        updateNotification("\u6b63\u5728\u542f\u52a8 (" + listenAddr + ")...");

        File nativeDir = new File(getApplicationInfo().nativeLibraryDir);
        File coreBin = new File(nativeDir, "libautoclaw2api.so");
        if (!coreBin.exists()) {
            LogBus.append("[Android] \u672a\u627e\u5230 Go \u5185\u6838: " + coreBin.getAbsolutePath());
            LogBus.updateState(LogBus.STATE_ERROR, "\u5185\u6838\u7f3a\u5931");
            updateNotification("\u542f\u52a8\u5931\u8d25\uff1a\u5185\u6838\u7f3a\u5931");
            return;
        }

        File workDir = new File(getFilesDir(), "autoclaw_work");
        workDir.mkdirs();
        String configPath = new File(workDir, "config.json").getAbsolutePath();
        File mihomoBin = new File(nativeDir, "libmihomo.so");
        File caBundle = exportSystemCaBundle(workDir);

        acquireWakeLock();

        try {
            ProcessBuilder pb = new ProcessBuilder(
                coreBin.getAbsolutePath(),
                "-config", configPath,
                "-listen", listenAddr
            );
            pb.directory(workDir);
            pb.redirectErrorStream(true);

            Map<String, String> env = pb.environment();
            env.put("HOME", workDir.getAbsolutePath());
            env.put("TMPDIR", getCacheDir().getAbsolutePath());
            env.put("AUTOCLAW_DNS_SERVERS", resolveDnsServers());
            if (caBundle != null) {
                env.put("SSL_CERT_FILE", caBundle.getAbsolutePath());
            }
            env.put("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts");

            if (mihomoBin.exists()) {
                env.put("MIHOMO_BIN_PATH", mihomoBin.getAbsolutePath());
                LogBus.append("[Android] \u5df2\u68c0\u6d4b\u5230\u5185\u7f6e mihomo \u5185\u6838: " + mihomoBin.getName());
            } else {
                LogBus.append("[Android] \u5f53\u524d\u672a\u5185\u7f6e mihomo \u5185\u6838");
            }

            LogBus.append("[Android] \u542f\u52a8\u7f51\u5173: -listen " + listenAddr);
            final Process proc = pb.start();
            process = proc;

            new Thread(new Runnable() {
                @Override
                public void run() {
                    BufferedReader reader = null;
                    try {
                        reader = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                        String line;
                        while ((line = reader.readLine()) != null) {
                            LogBus.append(line);
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (reader != null) {
                            try { reader.close(); } catch (Exception ignored) {}
                        }
                    }
                }
            }).start();

            boolean ready = waitForPort(proc, port, 12000L);
            if (ready && isProcessAlive(proc)) {
                LogBus.updateState(LogBus.STATE_RUNNING, listenAddr);
                updateNotification("\u8fd0\u884c\u4e2d \u00b7 " + listenAddr);
            } else if (!isProcessAlive(proc)) {
                int code = proc.exitValue();
                LogBus.append("[Android] \u8fdb\u7a0b\u63d0\u524d\u9000\u51fa, exitCode=" + code);
                LogBus.updateState(LogBus.STATE_ERROR, "\u9000\u51fa\u7801 " + code);
                updateNotification("\u542f\u52a8\u5931\u8d25 (exit=" + code + ")");
            } else {
                LogBus.updateState(LogBus.STATE_RUNNING, listenAddr);
                updateNotification("\u8fd0\u884c\u4e2d \u00b7 " + listenAddr);
            }

            int exitCode = proc.waitFor();
            if (!stopRequested) {
                LogBus.append("[Android] \u7f51\u5173\u8fdb\u7a0b\u5df2\u9000\u51fa (code=" + exitCode + ")");
                LogBus.updateState(LogBus.STATE_STOPPED, "\u5df2\u9000\u51fa (" + exitCode + ")");
                updateNotification("\u670d\u52a1\u5df2\u505c\u6b62");
            }
        } catch (Exception e) {
            LogBus.append("[Android] \u542f\u52a8\u5f02\u5e38: " + e.getMessage());
            LogBus.updateState(LogBus.STATE_ERROR, "\u542f\u52a8\u5f02\u5e38");
            updateNotification("\u542f\u52a8\u5f02\u5e38");
        } finally {
            process = null;
            releaseWakeLock();
        }
    }

    private File exportSystemCaBundle(File workDir) {
        FileOutputStream fos = null;
        try {
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm()
            );
            tmf.init((KeyStore) null);
            TrustManager[] tms = tmf.getTrustManagers();
            StringBuilder sb = new StringBuilder();
            int count = 0;
            if (tms != null) {
                for (int i = 0; i < tms.length; i++) {
                    if (tms[i] instanceof X509TrustManager) {
                        X509Certificate[] issuers = ((X509TrustManager) tms[i]).getAcceptedIssuers();
                        if (issuers != null) {
                            for (int j = 0; j < issuers.length; j++) {
                                String b64 = Base64.encodeToString(issuers[j].getEncoded(), Base64.NO_WRAP);
                                sb.append("-----BEGIN CERTIFICATE-----\n");
                                for (int k = 0; k < b64.length(); k += 64) {
                                    int end = Math.min(k + 64, b64.length());
                                    sb.append(b64, k, end).append('\n');
                                }
                                sb.append("-----END CERTIFICATE-----\n");
                                count++;
                            }
                        }
                    }
                }
            }
            if (count == 0) return null;
            File outFile = new File(workDir, "cacert.pem");
            fos = new FileOutputStream(outFile);
            fos.write(sb.toString().getBytes("UTF-8"));
            fos.flush();
            LogBus.append("[Android] \u5df2\u5bfc\u51fa\u7cfb\u7edf\u6839\u8bc1\u4e66 (" + count + " \u4e2a)");
            return outFile;
        } catch (Exception e) {
            LogBus.append("[Android] \u5bfc\u51fa\u7cfb\u7edf\u6839\u8bc1\u4e66\u5931\u8d25: " + e.getMessage());
            return null;
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void stopGateway() {
        stopRequested = true;
        Process p = process;
        if (p != null) {
            try {
                LogBus.append("[Android] \u6b63\u5728\u505c\u6b62\u7f51\u5173\u670d\u52a1...");
                p.destroy();
            } catch (Exception ignored) {
            }
            process = null;
        }
        releaseWakeLock();
        LogBus.updateState(LogBus.STATE_STOPPED, "\u5df2\u505c\u6b62");
    }

    private boolean waitForPort(Process proc, int port, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!isProcessAlive(proc)) return false;
            Socket s = null;
            try {
                s = new Socket();
                s.connect(new InetSocketAddress("127.0.0.1", port), 300);
                return true;
            } catch (Exception ignored) {
                try { Thread.sleep(200); } catch (InterruptedException ie) { return false; }
            } finally {
                if (s != null) {
                    try { s.close(); } catch (Exception ignored) {}
                }
            }
        }
        return false;
    }

    private String resolveDnsServers() {
        LinkedHashSet<String> set = new LinkedHashSet<String>();
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && Build.VERSION.SDK_INT >= 23) {
                Network net = cm.getActiveNetwork();
                if (net != null) {
                    LinkProperties lp = cm.getLinkProperties(net);
                    if (lp != null) {
                        List<InetAddress> dnsList = lp.getDnsServers();
                        if (dnsList != null) {
                            for (InetAddress addr : dnsList) {
                                if (addr instanceof Inet4Address) {
                                    String ip = addr.getHostAddress();
                                    if (ip != null && ip.length() > 0 && !ip.startsWith("127.")) {
                                        set.add(ip + ":53");
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        set.add("223.5.5.5:53");
        set.add("119.29.29.29:53");
        set.add("8.8.8.8:53");
        set.add("1.1.1.1:53");
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String s : set) {
            if (!first) sb.append(',');
            sb.append(s);
            first = false;
        }
        return sb.toString();
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoClawProxy:WakeLock");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void createNotificationChannelCompat() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            Class<?> chClass = Class.forName("android.app.NotificationChannel");
            Constructor<?> ctor = chClass.getConstructor(String.class, CharSequence.class, int.class);
            Object ch = ctor.newInstance(CHANNEL_ID, "AutoClawProxy Gateway", 2);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                Method m = NotificationManager.class.getMethod("createNotificationChannel", chClass);
                m.invoke(nm, ch);
            }
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String contentText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPending = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(this, GatewayService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE
        );

        Notification.Builder b = new Notification.Builder(this);
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                Method m = Notification.Builder.class.getMethod("setChannelId", String.class);
                m.invoke(b, CHANNEL_ID);
            } catch (Exception ignored) {
            }
        }
        b.setContentTitle("AutoClawProxy")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "\u505c\u6b62\u670d\u52a1", stopPending);
        return b.build();
    }

    private void updateNotification(String contentText) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(contentText));
        }
    }
}
