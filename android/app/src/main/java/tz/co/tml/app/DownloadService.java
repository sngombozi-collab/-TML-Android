package tz.co.tml.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.ContentValues;
import android.provider.MediaStore;
import android.os.Build;
import android.os.IBinder;
import android.os.Environment;
import android.net.Uri;
import android.media.MediaScannerConnection;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DownloadService extends Service {
    public static final String ACTION_START = "tz.co.tml.app.download.START";
    public static final String ACTION_PAUSE = "tz.co.tml.app.download.PAUSE";
    public static final String ACTION_RESUME = "tz.co.tml.app.download.RESUME";
    public static final String ACTION_CANCEL = "tz.co.tml.app.download.CANCEL";
    public static final String ACTION_PROGRESS = "tz.co.tml.app.download.PROGRESS";
    public static final String EXTRA_URL = "download_url";
    public static final String EXTRA_FILENAME = "download_filename";
    public static final String EXTRA_STATE = "download_state";
    public static final String EXTRA_DOWNLOADED = "downloaded_bytes";
    public static final String EXTRA_TOTAL = "total_bytes";
    public static final String EXTRA_SPEED = "speed_bytes_sec";
    public static final String EXTRA_MESSAGE = "download_message";
    public static final String EXTRA_COOKIE = "download_cookie";
    public static final String EXTRA_USER_AGENT = "download_user_agent";

    private static final String CHANNEL = "bujura_downloads";
    private static final int NOTIFICATION_ID = 2030;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean paused = false;
    private volatile boolean cancelled = false;
    private volatile HttpURLConnection activeConnection;
    private volatile boolean running = false;
    private File outputFile;
    private String fileName = "BUJURA-download.mp4";
    private String downloadUrl = "";
    private String cookieHeader = "";
    private String userAgent = "";

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (ACTION_PAUSE.equals(action)) {
            paused = true;
            HttpURLConnection c = activeConnection;
            if (c != null) c.disconnect();
            publish("paused", 0, 0, 0, "Download imesitishwa.");
        } else if (ACTION_RESUME.equals(action)) {
            paused = false;
            publish("running", outputFile == null ? 0 : outputFile.length(), -1, 0, "Inaendelea...");
            if (!running && !downloadUrl.isEmpty()) {
                running = true;
                worker.execute(this::downloadLoop);
            }
        } else if (ACTION_CANCEL.equals(action)) {
            cancelled = true;
            paused = false;
            HttpURLConnection c = activeConnection;
            if (c != null) c.disconnect();
            if (!running) {
                if (outputFile != null) outputFile.delete();
                publish("cancelled", 0, -1, 0, "Download imefutwa.");
                stopForeground(true);
                stopSelf();
            } else {
                publish("cancelled", 0, -1, 0, "Download imefutwa.");
            }
        } else if (ACTION_START.equals(action) && !running) {
            downloadUrl = intent.getStringExtra(EXTRA_URL);
            cookieHeader = intent.getStringExtra(EXTRA_COOKIE);
            userAgent = intent.getStringExtra(EXTRA_USER_AGENT);
            fileName = safeName(intent.getStringExtra(EXTRA_FILENAME));
            outputFile = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName);
            paused = false;
            cancelled = false;
            running = true;
            startForeground(NOTIFICATION_ID, notification("Download inaanza...", 0, false));
            worker.execute(this::downloadLoop);
        }
        return START_NOT_STICKY;
    }

    private String safeName(String name) {
        if (name == null || name.trim().isEmpty()) return "BUJURA-download.mp4";
        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private void downloadLoop() {
        long total = -1;
        long lastBytes = outputFile != null && outputFile.exists() ? outputFile.length() : 0;
        long lastTime = System.currentTimeMillis();
        try {
            if (outputFile == null) throw new Exception("Faili la download halipo.");
            while (!cancelled) {
                while (paused && !cancelled) Thread.sleep(200);
                if (cancelled) break;

                long offset = outputFile.exists() ? outputFile.length() : 0;
                HttpURLConnection connection = (HttpURLConnection) new URL(downloadUrl).openConnection();
                activeConnection = connection;
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(25000);
                connection.setRequestProperty("Accept-Encoding", "identity");
                if (cookieHeader != null && !cookieHeader.isEmpty()) {
                    connection.setRequestProperty("Cookie", cookieHeader);
                }
                if (userAgent != null && !userAgent.isEmpty()) {
                    connection.setRequestProperty("User-Agent", userAgent);
                }
                if (offset > 0) connection.setRequestProperty("Range", "bytes=" + offset + "-");
                int code = connection.getResponseCode();
                if (offset > 0 && code == HttpURLConnection.HTTP_OK) {
                    // Server ignored Range; restart cleanly rather than corrupting the file.
                    offset = 0;
                    try (FileOutputStream truncate = new FileOutputStream(outputFile, false)) {}
                } else if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    throw new Exception("Server imerudisha HTTP " + code);
                }

                long contentLength = connection.getContentLength();
                total = contentLength > 0 ? offset + contentLength : total;
                try (InputStream in = connection.getInputStream();
                     FileOutputStream out = new FileOutputStream(outputFile, offset > 0)) {
                    byte[] buffer = new byte[64 * 1024];
                    int n;
                    while (!paused && !cancelled && (n = in.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                        out.flush();
                        long current = outputFile.length();
                        long now = System.currentTimeMillis();
                        if (now - lastTime >= 500) {
                            long delta = Math.max(0, current - lastBytes);
                            long speed = delta * 1000L / Math.max(1, now - lastTime);
                            publish("running", current, total, speed, "Inaendelea kupakua...");
                            lastBytes = current;
                            lastTime = now;
                            updateNotification(current, total);
                        }
                    }
                } finally {
                    connection.disconnect();
                    activeConnection = null;
                }
                if (cancelled) break;
                if (paused) continue;
                if (total > 0 && outputFile.length() < total) {
                    // Resume automatically if the connection ended before all bytes arrived.
                    continue;
                }
                break;
            }

            if (cancelled) {
                if (outputFile != null) outputFile.delete();
                publish("cancelled", 0, total, 0, "Download imefutwa.");
            } else if (!paused) {
                long completedBytes = outputFile.length();
                String savedLocation = publishToDownloads();
                publish("complete", completedBytes, total, 0,
                    "Imekamilika. Ipo Downloads/BUJURA: " + fileName
                        + (savedLocation == null ? "" : " • " + savedLocation));
                updateNotification(completedBytes, total);
            }
        } catch (Exception e) {
            if (paused) {
                publish("paused", outputFile == null ? 0 : outputFile.length(), total, 0,
                    "Download imesitishwa. Bonyeza Resume.");
            } else if (!cancelled) {
                publish("error", outputFile == null ? 0 : outputFile.length(), total, 0,
                    "Download imeshindwa: " + e.getMessage());
            }
        } finally {
            activeConnection = null;
            running = false;
            if (cancelled || !paused) {
                stopForeground(true);
                stopSelf();
            }
        }
    }

    private String publishToDownloads() {
        if (Build.VERSION.SDK_INT >= 29) {
            android.content.ContentResolver resolver = getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(MediaStore.Downloads.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/BUJURA");
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri destination = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (destination == null) return null;
            try (InputStream input = new java.io.FileInputStream(outputFile);
                 java.io.OutputStream output = resolver.openOutputStream(destination, "w")) {
                if (output == null) throw new Exception("Imeshindwa kufungua Downloads folder");
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.flush();
                ContentValues ready = new ContentValues();
                ready.put(MediaStore.Downloads.IS_PENDING, 0);
                resolver.update(destination, ready, null, null);
                outputFile.delete();
                return destination.toString();
            } catch (Exception e) {
                resolver.delete(destination, null, null);
                return null;
            }
        }
        File publicDir = new File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "BUJURA");
        if (!publicDir.exists()) publicDir.mkdirs();
        File destination = new File(publicDir, fileName);
        try (InputStream input = new java.io.FileInputStream(outputFile);
             java.io.OutputStream output = new FileOutputStream(destination, false)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.flush();
            outputFile.delete();
            MediaScannerConnection.scanFile(this,
                new String[]{destination.getAbsolutePath()}, null, null);
            return destination.getAbsolutePath();
        } catch (Exception e) {
            MediaScannerConnection.scanFile(this,
                new String[]{outputFile.getAbsolutePath()}, null, null);
            return outputFile.getAbsolutePath();
        }
    }

    private void publish(String state, long downloaded, long total, long speed, String message) {
        Intent event = new Intent(ACTION_PROGRESS);
        event.setPackage(getPackageName());
        event.putExtra(EXTRA_STATE, state);
        event.putExtra(EXTRA_DOWNLOADED, downloaded);
        event.putExtra(EXTRA_TOTAL, total);
        event.putExtra(EXTRA_SPEED, speed);
        event.putExtra(EXTRA_MESSAGE, message);
        event.putExtra(EXTRA_FILENAME, fileName);
        sendBroadcast(event);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL, "BUJURA Downloads", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private Notification notification(String message, int progress, boolean indeterminate) {
        if (Build.VERSION.SDK_INT >= 26) {
            return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("BUJURA PLUS 2026")
                .setContentText(message)
                .setOngoing(true)
                .setProgress(100, progress, indeterminate)
                .build();
        }
        return new Notification.Builder(this)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("BUJURA PLUS 2026")
            .setContentText(message)
            .setOngoing(true)
            .build();
    }

    private void updateNotification(long downloaded, long total) {
        int percent = total > 0 ? (int)Math.min(100, downloaded * 100L / total) : 0;
        String msg = total > 0
            ? String.format(Locale.US, "%d%% • %.1f / %.1f MB", percent,
                downloaded / 1048576d, total / 1048576d)
            : String.format(Locale.US, "%.1f MB", downloaded / 1048576d);
        getSystemService(NotificationManager.class).notify(
            NOTIFICATION_ID, notification(msg, percent, total <= 0));
    }

    @Override public void onDestroy() {
        HttpURLConnection c = activeConnection;
        if (c != null) c.disconnect();
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
