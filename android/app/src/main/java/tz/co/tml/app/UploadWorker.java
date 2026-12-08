package tz.co.tml.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class UploadWorker extends Worker {
    public static final String KEY_URI = "video_uri";
    public static final String KEY_TITLE = "title";
    public static final String KEY_DESCRIPTION = "description";
    public static final String KEY_CATEGORY = "category";
    public static final String KEY_PREMIUM = "premium";

    private static final String PREF = "bujura_native";
    private static final String CHANNEL = "bujura_uploads";
    private static final int NOTIFICATION_ID = 2027;

    public UploadWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        String uriText = getInputData().getString(KEY_URI);
        String title = getInputData().getString(KEY_TITLE);
        if (uriText == null || title == null || title.trim().isEmpty()) {
            return completedWithError("Upload data is incomplete");
        }

        // Double guard: never send upload bytes over mobile data, even if a
        // device reports an unusual unmetered cellular connection to WorkManager.
        if (!isWifiConnected()) return Result.retry();

        String token = getApplicationContext()
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("token", "");
        if (token.isEmpty()) return completedWithError("Admin login expired; log in again and re-add this video");

        try {
            setForegroundAsync(createForegroundInfo("Preparing " + title, 0, true)).get();
            upload(
                token,
                Uri.parse(uriText),
                title,
                getInputData().getString(KEY_DESCRIPTION),
                getInputData().getString(KEY_CATEGORY),
                getInputData().getBoolean(KEY_PREMIUM, false)
            );
            return Result.success();
        } catch (IOException e) {
            return Result.retry();
        } catch (Exception e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            if (message.contains("HTTP 408") || message.contains("HTTP 429") ||
                    message.matches("(?s).*HTTP 5[0-9]{2}.*")) {
                return Result.retry();
            }
            updateNotification("Upload failed: " + safeMessage(e), 0, false);
            // Mark this item as handled so one bad file does not block later queued uploads.
            return completedWithError(safeMessage(e));
        }
    }

    private Result completedWithError(String message) {
        return Result.success(new Data.Builder()
            .putBoolean("upload_success", false)
            .putString("upload_error", message)
            .build());
    }

    private boolean isWifiConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network network = cm.getActiveNetwork();
            if (network == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            return caps != null &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception ignored) {
            return false;
        }
    }

    private void upload(String token, Uri uri, String title,
                        String description, String category, boolean premium)
            throws Exception {
        String boundary = "----BUJURA" + java.util.UUID.randomUUID().toString().replace("-", "");
        String fileName = getFileName(uri);
        String mime = getApplicationContext().getContentResolver().getType(uri);
        if (mime == null) mime = "application/octet-stream";

        String fields =
            field(boundary, "title", title) +
            field(boundary, "description", description == null ? "" : description) +
            field(boundary, "category", category == null ? "" : category) +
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
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

        if (fileSize >= 0) {
            connection.setFixedLengthStreamingMode(first.length + fileSize + last.length);
        } else {
            connection.setChunkedStreamingMode(256 * 1024);
        }

        try {
            OutputStream output = new BufferedOutputStream(connection.getOutputStream());
            output.write(first);
            InputStream input = new BufferedInputStream(
                getApplicationContext().getContentResolver().openInputStream(uri)
            );
            if (input == null) throw new IOException("Cannot open selected video");

            byte[] buffer = new byte[256 * 1024];
            long sent = 0;
            int count;
            int lastPercent = -1;
            while ((count = input.read(buffer)) != -1) {
                if (isStopped()) throw new IOException("Upload stopped");
                if (!isWifiConnected()) throw new IOException("Wi-Fi disconnected; waiting to retry");
                output.write(buffer, 0, count);
                sent += count;
                if (fileSize > 0) {
                    int percent = (int) Math.min(99, sent * 100 / fileSize);
                    if (percent != lastPercent) {
                        updateNotification("Uploading " + title + " — " + percent + "%", percent, true);
                        lastPercent = percent;
                    }
                }
            }
            input.close();
            output.write(last);
            output.flush();
            output.close();

            int code = connection.getResponseCode();
            InputStream response = code >= 200 && code < 400
                ? connection.getInputStream() : connection.getErrorStream();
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
                throw new Exception(result.optString("error", "Server did not confirm upload success"));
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
        try (Cursor cursor = getApplicationContext().getContentResolver()
                .query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) return cursor.getLong(index);
            }
        } catch (Exception ignored) {}
        return -1;
    }

    private String getFileName(Uri uri) {
        try (Cursor cursor = getApplicationContext().getContentResolver()
                .query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (Exception ignored) {}
        return "bujura_video";
    }

    private Notification createNotification(String text, int progress, boolean ongoing) {
        Context context = getApplicationContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL, "BUJURA Video Uploads", NotificationManager.IMPORTANCE_LOW
            );
            context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
        Intent open = new Intent(context, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(
            context, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(context, CHANNEL)
            : new Notification.Builder(context);
        builder.setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("BUJURA PLUS 2026")
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true);
        if (ongoing && progress > 0) builder.setProgress(100, progress, false);
        else if (ongoing) builder.setProgress(0, 0, true);
        return builder.build();
    }

    private ForegroundInfo createForegroundInfo(String text, int progress, boolean ongoing) {
        Notification notification = createNotification(text, progress, ongoing);
        if (Build.VERSION.SDK_INT >= 29) {
            return new ForegroundInfo(
                NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            );
        }
        return new ForegroundInfo(NOTIFICATION_ID, notification);
    }

    private void updateNotification(String text, int progress, boolean ongoing) {
        NotificationManager manager = (NotificationManager)
            getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) manager.notify(
            NOTIFICATION_ID, createNotification(text, progress, ongoing)
        );
    }

    private String safeMessage(Exception e) {
        return e.getMessage() == null ? "Unknown error" : e.getMessage();
    }
}
