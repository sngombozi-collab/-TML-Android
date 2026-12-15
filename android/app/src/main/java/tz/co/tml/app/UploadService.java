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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class UploadService extends Service {

    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_URI = "video_uri";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_DESCRIPTION = "description";
    public static final String EXTRA_CATEGORY = "category";
    public static final String EXTRA_PREMIUM = "premium";

    private static final String API = "https://web-production-9d565a68.up.railway.app/api";
    private static final int PART_SIZE = 32 * 1024 * 1024;
    private static final int MAX_PARTS = 10000;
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
        startForeground(NOTIFICATION_ID, notification("Preparing direct R2 upload...", 0, true));

        new Thread(() -> {
            try {
                upload(token, Uri.parse(uri), title,
                    description == null ? "" : description,
                    category == null ? "" : category, premium);
            } catch (Exception e) {
                updateNotification("Upload failed: " + safeMessage(e), 0, false);
            } finally {
                running = false;
                stopForeground(false);
                stopSelf(startId);
            }
        }, "bujura-r2-upload").start();

        return START_NOT_STICKY;
    }

    private void upload(String token, Uri uri, String title,
                        String description, String category, boolean premium)
            throws Exception {
        long fileSize = getFileSize(uri);
        if (fileSize <= 0 || fileSize > 5_000_000_000L) {
            throw new Exception("Video size haijulikani au imezidi kikomo cha 5 GB.");
        }

        String fileName = getFileName(uri);
        String mime = getContentResolver().getType(uri);
        if (mime == null || mime.trim().isEmpty()) mime = "application/octet-stream";

        JSONObject init = new JSONObject();
        init.put("filename", fileName);
        init.put("content_type", mime);
        init.put("content_length", fileSize);

        String sessionToken = null;
        boolean completed = false;
        try {
            JSONObject started = apiPost("/admin/storage/video-upload/init", token, init);
            sessionToken = started.getString("session_token");
            int partSize = started.optInt("part_size", PART_SIZE);
            if (partSize < 5 * 1024 * 1024) partSize = PART_SIZE;

            int totalParts = (int) ((fileSize + partSize - 1) / partSize);
            if (totalParts < 1 || totalParts > MAX_PARTS) {
                throw new Exception("Idadi ya video parts si sahihi.");
            }

            JSONArray parts = new JSONArray();
            long uploaded = 0;
            long startedAt = System.currentTimeMillis();

            // Upload one part at a time to keep memory use low on Android phones.
            // The API allows up to four concurrent parts if a future device client
            // has sufficient memory and network capacity.
            for (int partNumber = 1; partNumber <= totalParts; partNumber++) {
                long offset = (long) (partNumber - 1) * partSize;
                int length = (int) Math.min((long) partSize, fileSize - offset);
                String etag = putPartWithRetry(token, sessionToken, uri, offset, length, partNumber);
                JSONObject part = new JSONObject();
                part.put("PartNumber", partNumber);
                part.put("ETag", etag);
                parts.put(part);
                uploaded += length;

                int percent = (int) Math.min(99, uploaded * 100 / fileSize);
                long elapsed = Math.max(1, System.currentTimeMillis() - startedAt);
                double mbps = (uploaded / 1048576.0) / (elapsed / 1000.0);
                updateNotification(
                    "R2 upload " + percent + "% • " + String.format(java.util.Locale.US, "%.1f MB/s", mbps),
                    percent, true
                );
            }

            JSONObject finish = new JSONObject();
            finish.put("session_token", sessionToken);
            finish.put("parts", parts);
            JSONObject completedResult = apiPost(
                "/admin/storage/video-upload/complete", token, finish
            );
            String uploadToken = completedResult.getString("upload_token");
            completed = true;

            addMovie(token, uploadToken, title, description, category, premium);
            updateNotification("Video imeongezwa BUJURA: " + title, 100, false);

        } catch (Exception e) {
            if (sessionToken != null && !completed) {
                try {
                    JSONObject abort = new JSONObject();
                    abort.put("session_token", sessionToken);
                    apiPost("/admin/storage/video-upload/abort", token, abort);
                } catch (Exception ignored) {}
            }
            throw e;
        }
    }

    private String requestPartUrl(String token, String sessionToken, int partNumber)
            throws Exception {
        JSONObject body = new JSONObject();
        body.put("session_token", sessionToken);
        body.put("part_number", partNumber);
        return apiPost("/admin/storage/video-upload/part-url", token, body).getString("url");
    }

    private String putPartWithRetry(String token, String sessionToken, Uri uri,
                                    long offset, int length, int partNumber) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            HttpURLConnection connection = null;
            try {
                // Refresh the short-lived signed URL on every retry.
                String signedUrl = requestPartUrl(token, sessionToken, partNumber);
                connection = (HttpURLConnection) new URL(signedUrl).openConnection();
                connection.setRequestMethod("PUT");
                connection.setDoOutput(true);
                connection.setConnectTimeout(30000);
                connection.setReadTimeout(300000);
                connection.setFixedLengthStreamingMode(length);
                connection.setRequestProperty("Content-Type", "application/octet-stream");

                try (InputStream input = openRange(uri, offset);
                     OutputStream output = new BufferedOutputStream(connection.getOutputStream())) {
                    byte[] buffer = new byte[256 * 1024];
                    int remaining = length;
                    while (remaining > 0) {
                        int n = input.read(buffer, 0, Math.min(buffer.length, remaining));
                        if (n == -1) throw new Exception("Video source ilisoma bytes pungufu.");
                        output.write(buffer, 0, n);
                        remaining -= n;
                    }
                    output.flush();
                }

                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new Exception("R2 part " + partNumber + " HTTP " + code + ": " + readResponse(connection));
                }
                String etag = connection.getHeaderField("ETag");
                if (etag == null || etag.trim().isEmpty()) {
                    throw new Exception("R2 haikurudisha ETag kwa part " + partNumber);
                }
                return etag.trim();
            } catch (Exception e) {
                last = e;
                if (attempt < 3) {
                    try { Thread.sleep(1000L * attempt); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new Exception("Upload imekatishwa.");
                    }
                }
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        throw new Exception("Part " + partNumber + " imeshindwa baada ya majaribio 3: " +
            (last == null ? "unknown error" : safeMessage(last)));
    }

    private InputStream openRange(Uri uri, long offset) throws Exception {
        InputStream input = new BufferedInputStream(getContentResolver().openInputStream(uri));
        if (input == null) throw new Exception("Haiwezi kufungua video.");
        long skipped = 0;
        try {
            while (skipped < offset) {
                long n = input.skip(offset - skipped);
                if (n <= 0) {
                    if (input.read() == -1) throw new Exception("Video imekatika kabla ya part.");
                    n = 1;
                }
                skipped += n;
            }
            return input;
        } catch (Exception e) {
            input.close();
            throw e;
        }
    }

    private void addMovie(String token, String uploadToken, String title,
                          String description, String category, boolean premium)
            throws Exception {
        String boundary = "----BUJURA" + UUID.randomUUID().toString().replace("-", "");
        HttpURLConnection connection = (HttpURLConnection)
            new URL(API + "/admin/add-movie").openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(120000);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

        try {
            try (OutputStream output = new BufferedOutputStream(connection.getOutputStream())) {
                writeField(output, boundary, "title", title);
                writeField(output, boundary, "description", description);
                writeField(output, boundary, "category", category);
                writeField(output, boundary, "premium", premium ? "1" : "0");
                writeField(output, boundary, "storage_video_token", uploadToken);
                output.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                output.flush();
            }
            int code = connection.getResponseCode();
            String body = readResponse(connection);
            if (code < 200 || code >= 300) {
                throw new Exception("Movie save HTTP " + code + ": " + body);
            }
            JSONObject result = new JSONObject(body);
            if (!result.optBoolean("success", false)) {
                throw new Exception(result.optString("message", "Movie haijahifadhiwa."));
            }
        } finally {
            connection.disconnect();
        }
    }

    private void writeField(OutputStream output, String boundary,
                            String name, String value) throws Exception {
        String field = "--" + boundary + "\r\n" +
            "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" +
            (value == null ? "" : value) + "\r\n";
        output.write(field.getBytes(StandardCharsets.UTF_8));
    }

    private JSONObject apiPost(String path, String token, JSONObject body)
            throws Exception {
        HttpURLConnection connection = (HttpURLConnection)
            new URL(API + path).openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(120000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setRequestProperty("Authorization", "Bearer " + token);

        try {
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(bytes);
            }
            int code = connection.getResponseCode();
            String response = readResponse(connection);
            if (code < 200 || code >= 300) {
                throw new Exception("API HTTP " + code + ": " + response);
            }
            JSONObject json = new JSONObject(response);
            if (!json.optBoolean("success", false)) {
                throw new Exception(json.optString("message",
                    json.optString("error", "Upload API request failed")));
            }
            return json;
        } finally {
            connection.disconnect();
        }
    }

    private String readResponse(HttpURLConnection connection) throws Exception {
        InputStream input = connection.getResponseCode() >= 200 &&
            connection.getResponseCode() < 400
            ? connection.getInputStream() : connection.getErrorStream();
        if (input == null) return "";
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = stream.read(buffer)) != -1) output.write(buffer, 0, n);
            return output.toString("UTF-8");
        }
    }

    private long getFileSize(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) return cursor.getLong(index);
            }
        } catch (Exception ignored) {}
        return -1;
    }

    private String getFileName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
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
                CHANNEL, "BUJURA Video Uploads", NotificationManager.IMPORTANCE_LOW
            );
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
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
        if (ongoing && progress > 0) builder.setProgress(100, progress, false);
        else if (ongoing) builder.setProgress(0, 0, true);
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

    @Override public IBinder onBind(Intent intent) { return null; }
}
