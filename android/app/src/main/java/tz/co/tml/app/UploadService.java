package tz.co.tml.app;

import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.OpenableColumns;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.json.JSONObject;

public class UploadService extends Service {

    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_URI = "video_uri";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_DESCRIPTION = "description";
    public static final String EXTRA_CATEGORY = "category";
    public static final String EXTRA_PREMIUM = "premium";

    private static final String CHANNEL = "bujura_uploads";
    private static final int NOTIFICATION_ID = 2027;
    private volatile boolean running = false;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || running) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        String token = intent.getStringExtra(EXTRA_TOKEN);
        String uri = intent.getStringExtra(EXTRA_URI);
        String title = intent.getStringExtra(EXTRA_TITLE);
        String description = intent.getStringExtra(EXTRA_DESCRIPTION);
        String category = intent.getStringExtra(EXTRA_CATEGORY);
        boolean premium = intent.getBooleanExtra(EXTRA_PREMIUM, false);

        if (token == null || uri == null || title == null ||
                token.isEmpty() || title.trim().isEmpty()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        running = true;
        startForeground(NOTIFICATION_ID, notification("Preparing video upload...", 0, true));

        new Thread(() -> {
            try {
                upload(
                    token,
                    Uri.parse(uri),
                    title,
                    description == null ? "" : description,
                    category == null ? "" : category,
                    premium
                );
            } catch (Exception e) {
                updateNotification("Upload failed: " + safeMessage(e), 0, false);
            } finally {
                running = false;
                stopForeground(false);
                stopSelf(startId);
            }
        }).start();

        return START_NOT_STICKY;
    }

    private void upload(String token, Uri uri, String title,
                        String description, String category, boolean premium)
            throws Exception {

        String boundary = "----BUJURA" + UUID.randomUUID().toString().replace("-", "");
        String fileName = getFileName(uri);
        String mime = getContentResolver().getType(uri);
        if (mime == null) mime = "application/octet-stream";

        String fields =
            field(boundary, "title", title) +
            field(boundary, "description", description) +
            field(boundary, "category", category) +
            field(boundary, "premium", premium ? "1" : "0");

        String fileHeader =
            "--" + boundary + "\r\n" +
            "Content-Disposition: form-data; name=\"video\"; filename=\"" +
            fileName.replace("\"", "") + "\"\r\n" +
            "Content-Type: " + mime + "\r\n\r\n";

        byte[] first = (fields + fileHeader).getBytes(StandardCharsets.UTF_8);
        byte[] last = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        long fileSize = getFileSize(uri);

        HttpURLConnection connection = (HttpURLConnection)
            new URL("https://web-production-9d565a68.up.railway.app/api/admin/add-movie")
                .openConnection();

        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(300000);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty(
            "Content-Type", "multipart/form-data; boundary=" + boundary
        );

        if (fileSize >= 0) {
            connection.setFixedLengthStreamingMode(
                first.length + fileSize + last.length
            );
        } else {
            connection.setChunkedStreamingMode(256 * 1024);
        }

        try {
            OutputStream output = new BufferedOutputStream(connection.getOutputStream());
            output.write(first);

            InputStream input = new BufferedInputStream(
                getContentResolver().openInputStream(uri)
            );

            if (input == null) throw new Exception("Cannot open selected video");

            byte[] buffer = new byte[256 * 1024];
            long sent = 0;
            int count;
            int lastPercent = -1;

            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
                sent += count;

                if (fileSize > 0) {
                    int percent = (int) Math.min(99, sent * 100 / fileSize);
                    if (percent != lastPercent) {
                        updateNotification("Uploading " + title + " — " + percent + "%", percent, true);
                        lastPercent = percent;
                    }
                } else if (sent % (5 * 1024 * 1024) < buffer.length) {
                    updateNotification("Uploading " + title + "...", 0, true);
                }
            }

            input.close();
            output.write(last);
            output.flush();
            output.close();

            int code = connection.getResponseCode();
            InputStream response = code >= 200 && code < 400
                ? connection.getInputStream()
                : connection.getErrorStream();

            StringBuilder body = new StringBuilder();
            if (response != null) {
                byte[] resultBuffer = new byte[4096];
                int n;
                while ((n = response.read(resultBuffer)) != -1) {
                    body.append(new String(resultBuffer, 0, n, StandardCharsets.UTF_8));
                }
                response.close();
            }

            if (code < 200 || code >= 300) {
                throw new Exception("Server HTTP " + code + ": " + body);
            }

            JSONObject result = new JSONObject(body.toString());
            if (!result.optBoolean("success", false)) {
                throw new Exception(
                    result.optString("error", "Server did not confirm upload success")
                );
            }

            updateNotification("Upload completed: " + title, 100, false);

        } finally {
            connection.disconnect();
        }
    }

    private String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\n" +
            "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" +
            value + "\r\n";
    }

    private long getFileSize(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
                uri, null, null, null, null)) {
            if (cursor != null &&
                    cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) {
                    return cursor.getLong(index);
                }
            }
        } catch (Exception ignored) {}
        return -1;
    }

    private String getFileName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
                uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (Exception ignored) {}
        return "bujura_video";
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL, "BUJURA Video Uploads",
                NotificationManager.IMPORTANCE_LOW
            );
            getSystemService(NotificationManager.class)
                .createNotificationChannel(channel);
        }
    }

    private Notification notification(String text, int progress, boolean ongoing) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(
            this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(this, CHANNEL)
            : new Notification.Builder(this);

        builder.setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("BUJURA PLUS 2026")
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true);

        if (ongoing && progress > 0) {
            builder.setProgress(100, progress, false);
        } else if (ongoing) {
            builder.setProgress(0, 0, true);
        }

        return builder.build();
    }

    private void updateNotification(String text, int progress, boolean ongoing) {
        NotificationManager manager =
            (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.notify(NOTIFICATION_ID, notification(text, progress, ongoing));
    }

    private String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null ? "Unknown error" : message;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
