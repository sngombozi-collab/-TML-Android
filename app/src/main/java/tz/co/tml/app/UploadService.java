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
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.OpenableColumns;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.InputStream;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONArray;
import org.json.JSONObject;

public class UploadService extends Service {

    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_URI = "video_uri";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_DESCRIPTION = "description";
    public static final String EXTRA_CATEGORY = "category";
    public static final String EXTRA_PREMIUM = "premium";

    private static final String API = "https://web-production-9d565a68.up.railway.app";
    private static final String CHANNEL = "bujura_uploads";
    private static final int NOTIFICATION_ID = 2027;
    private static final String TASK_PREFS = "bujura_background_upload";
    private static final String K_TOKEN = "token";
    private static final String K_URI = "uri";
    private static final String K_TITLE = "title";
    private static final String K_DESCRIPTION = "description";
    private static final String K_CATEGORY = "category";
    private static final String K_PREMIUM = "premium";
    private volatile boolean running = false;
    private PowerManager.WakeLock wakeLock;

    public static boolean hasPendingUpload(Context context) {
        return context.getSharedPreferences(TASK_PREFS, Context.MODE_PRIVATE)
            .contains(K_URI);
    }

    public static void resumePendingUpload(Context context) {
        if (!hasPendingUpload(context)) return;
        Intent service = new Intent(context, UploadService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(service);
        else context.startService(service);
    }

    private void saveTask(String token, String uri, String title, String description,
                          String category, boolean premium) {
        getSharedPreferences(TASK_PREFS, MODE_PRIVATE).edit()
            .putString(K_TOKEN, token).putString(K_URI, uri).putString(K_TITLE, title)
            .putString(K_DESCRIPTION, description).putString(K_CATEGORY, category)
            .putBoolean(K_PREMIUM, premium).commit();
    }

    private void clearTask() {
        getSharedPreferences(TASK_PREFS, MODE_PRIVATE).edit().clear().commit();
    }

    private void acquireUploadWakeLock() {
        PowerManager manager = (PowerManager) getSystemService(POWER_SERVICE);
        if (manager != null) {
            wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "BUJURA:VideoUpload");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(6L * 60L * 60L * 1000L);
        }
    }

    private void releaseUploadWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_STICKY;

        SharedPreferences saved = getSharedPreferences(TASK_PREFS, MODE_PRIVATE);
        String token = intent != null ? intent.getStringExtra(EXTRA_TOKEN) : null;
        String uri = intent != null ? intent.getStringExtra(EXTRA_URI) : null;
        String title = intent != null ? intent.getStringExtra(EXTRA_TITLE) : null;
        String description = intent != null ? intent.getStringExtra(EXTRA_DESCRIPTION) : null;
        String category = intent != null ? intent.getStringExtra(EXTRA_CATEGORY) : null;
        boolean premium = intent != null && intent.getBooleanExtra(EXTRA_PREMIUM, false);

        // Android may recreate a sticky service with a null Intent after reclaiming
        // the app process. Restore the upload task from durable app preferences.
        if (intent == null || uri == null) {
            token = saved.getString(K_TOKEN, "");
            uri = saved.getString(K_URI, "");
            title = saved.getString(K_TITLE, "");
            description = saved.getString(K_DESCRIPTION, "");
            category = saved.getString(K_CATEGORY, "");
            premium = saved.getBoolean(K_PREMIUM, false);
        } else {
            saveTask(token == null ? "" : token, uri, title,
                description == null ? "" : description,
                category == null ? "" : category, premium);
        }

        if (token == null || uri == null || title == null ||
                token.isEmpty() || uri.isEmpty() || title.trim().isEmpty()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        final String taskToken = token;
        final Uri taskUri = Uri.parse(uri);
        final String taskTitle = title;
        final String taskDescription = description == null ? "" : description;
        final String taskCategory = category == null ? "" : category;
        final boolean taskPremium = premium;

        running = true;
        startForeground(NOTIFICATION_ID, notification("Preparing background video upload...", 0, true));
        acquireUploadWakeLock();

        new Thread(() -> {
            try {
                int attempt = 0;
                while (true) {
                    try {
                        upload(taskToken, taskUri, taskTitle, taskDescription,
                            taskCategory, taskPremium);
                        clearTask();
                        break;
                    } catch (Exception e) {
                        attempt++;
                        if (attempt >= 4) throw e;
                        updateNotification("Network/upload interrupted. Retrying (" +
                            attempt + "/3)...", 0, true);
                        Thread.sleep(3000L * attempt);
                    }
                }
            } catch (Exception e) {
                // Keep the task saved so it can be resumed when BUJURA is opened again.
                updateNotification("Upload failed — open BUJURA to retry: " +
                    safeMessage(e), 0, false);
            } finally {
                releaseUploadWakeLock();
                running = false;
                stopForeground(false);
                stopSelf(startId);
            }
        }, "bujura-r2-upload").start();

        return START_STICKY;
    }

    private void upload(String token, Uri uri, String title,
                        String description, String category, boolean premium)
            throws Exception {
        long fileSize = getFileSize(uri);
        if (fileSize <= 0) throw new Exception("Cannot determine selected video size");

        String fileName = getFileName(uri);
        String mime = getContentResolver().getType(uri);
        if (mime == null) mime = "application/octet-stream";

        JSONObject init = new JSONObject();
        init.put("filename", fileName);
        init.put("content_type", mime);
        init.put("content_length", fileSize);

        updateNotification("Requesting secure R2 upload links...", 0, true);
        JSONObject session = postJson(API + "/api/admin/storage/video-upload-url", token, init);
        if (!session.optBoolean("success", false)) {
            throw new Exception(session.optString("message", "Could not initialize R2 upload"));
        }

        String sessionToken = session.getString("session_token");
        int partSize = session.optInt("part_size", 32 * 1024 * 1024);
        int concurrency = Math.max(1, Math.min(4, session.optInt("concurrency", 4)));
        JSONArray urls = session.getJSONArray("part_urls");
        int totalParts = urls.length();
        if (totalParts <= 0) throw new Exception("R2 returned no upload parts");

        AtomicLong sentBytes = new AtomicLong(0);
        AtomicInteger shownPercent = new AtomicInteger(-1);
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        List<Future<JSONObject>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < totalParts; i++) {
                JSONObject part = urls.getJSONObject(i);
                final int partNumber = part.getInt("part_number");
                final String partUrl = part.getString("url");
                final long offset = (long) (partNumber - 1) * partSize;
                final long length = Math.min((long) partSize, fileSize - offset);
                if (length <= 0) throw new Exception("Invalid R2 part size");

                futures.add(pool.submit(new Callable<JSONObject>() {
                    @Override
                    public JSONObject call() throws Exception {
                        String etag = putPart(partUrl, uri, offset, length, sentBytes,
                            fileSize, title, shownPercent);
                        JSONObject result = new JSONObject();
                        result.put("PartNumber", partNumber);
                        result.put("ETag", etag);
                        return result;
                    }
                }));
            }

            JSONArray completedParts = new JSONArray();
            for (Future<JSONObject> future : futures) {
                completedParts.put(future.get());
            }

            List<JSONObject> sorted = new ArrayList<>();
            for (int i = 0; i < completedParts.length(); i++) {
                sorted.add(completedParts.getJSONObject(i));
            }
            Collections.sort(sorted, Comparator.comparingInt(o -> o.optInt("PartNumber")));
            JSONArray orderedParts = new JSONArray();
            for (JSONObject part : sorted) orderedParts.put(part);

            updateNotification("Finalizing R2 video...", 99, true);
            JSONObject complete = new JSONObject();
            complete.put("session_token", sessionToken);
            complete.put("parts", orderedParts);
            JSONObject completed = postJson(API + "/api/admin/storage/video-upload-complete", token, complete);
            if (!completed.optBoolean("success", false)) {
                throw new Exception(completed.optString("message", "R2 multipart completion failed"));
            }

            JSONObject metadata = new JSONObject();
            metadata.put("upload_token", completed.getString("upload_token"));
            metadata.put("title", title);
            metadata.put("description", description);
            metadata.put("category", category);
            metadata.put("premium", premium ? "1" : "0");

            JSONObject saved = postJson(API + "/api/admin/add-movie-from-r2", token, metadata);
            if (!saved.optBoolean("success", false)) {
                throw new Exception(saved.optString("message", "Could not save movie details"));
            }

            updateNotification("Direct R2 upload completed: " + title, 100, false);
        } finally {
            pool.shutdownNow();
        }
    }

    private String putPart(String signedUrl, Uri uri, long offset, long length,
                           AtomicLong sentBytes, long totalBytes, String title,
                           AtomicInteger shownPercent) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(signedUrl).openConnection();
        connection.setRequestMethod("PUT");
        connection.setDoOutput(true);
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(300000);
        connection.setFixedLengthStreamingMode((int) length);

        try {
            try (InputStream input = new BufferedInputStream(openAtOffset(uri, offset));
                 OutputStream output = new BufferedOutputStream(connection.getOutputStream())) {
                    byte[] buffer = new byte[1024 * 1024];
                    long remaining = length;
                    while (remaining > 0) {
                        int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (count < 0) throw new Exception("Video source ended before part completed");
                        output.write(buffer, 0, count);
                        remaining -= count;
                        long sent = sentBytes.addAndGet(count);
                        int percent = (int) Math.min(99, sent * 100 / totalBytes);
                        int previous = shownPercent.get();
                        if (percent > previous && shownPercent.compareAndSet(previous, percent)) {
                            updateNotification("Uploading directly to R2: " + title + " — " + percent + "%", percent, true);
                        }
                    }
                    output.flush();
            }

            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                InputStream error = connection.getErrorStream();
                String detail = readText(error);
                throw new Exception("R2 part HTTP " + code + (detail.isEmpty() ? "" : ": " + detail));
            }
            String etag = connection.getHeaderField("ETag");
            if (etag == null || etag.trim().isEmpty()) {
                throw new Exception("R2 did not return ETag for part " + connection.getHeaderField("x-amz-request-id"));
            }
            return etag.trim();
        } finally {
            connection.disconnect();
        }
    }

    private InputStream openAtOffset(Uri uri, long offset) throws Exception {
        ParcelFileDescriptor descriptor = null;
        FileInputStream file = null;
        try {
            descriptor = getContentResolver().openFileDescriptor(uri, "r");
            if (descriptor != null) {
                file = new FileInputStream(descriptor.getFileDescriptor());
                file.getChannel().position(offset);
                final ParcelFileDescriptor ownedDescriptor = descriptor;
                final FileInputStream ownedFile = file;
                return new FilterInputStream(ownedFile) {
                    @Override
                    public void close() throws java.io.IOException {
                        try {
                            super.close();
                        } finally {
                            ownedDescriptor.close();
                        }
                    }
                };
            }
        } catch (Exception notSeekable) {
            if (file != null) try { file.close(); } catch (Exception ignored) {}
            if (descriptor != null) try { descriptor.close(); } catch (Exception ignored) {}
        }

        InputStream fallback = getContentResolver().openInputStream(uri);
        if (fallback == null) throw new Exception("Cannot read selected video");
        skipFully(fallback, offset);
        return fallback;
    }

    private void skipFully(InputStream input, long amount) throws Exception {
        long remaining = amount;
        while (remaining > 0) {
            long skipped = input.skip(remaining);
            if (skipped <= 0) {
                if (input.read() == -1) throw new Exception("Could not seek to video part");
                skipped = 1;
            }
            remaining -= skipped;
        }
    }

    private JSONObject postJson(String endpoint, String token, JSONObject payload) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(300000);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        try {
            byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(bytes);
                output.flush();
            }
            int code = connection.getResponseCode();
            InputStream response = code >= 200 && code < 300
                ? connection.getInputStream() : connection.getErrorStream();
            String body = readText(response);
            if (code < 200 || code >= 300) {
                throw new Exception("Backend HTTP " + code + (body.isEmpty() ? "" : ": " + body));
            }
            return new JSONObject(body);
        } finally {
            connection.disconnect();
        }
    }

    private String readText(InputStream input) throws Exception {
        if (input == null) return "";
        try (InputStream stream = input) {
            byte[] buffer = new byte[4096];
            StringBuilder result = new StringBuilder();
            int count;
            while ((count = stream.read(buffer)) != -1) {
                result.append(new String(buffer, 0, count, StandardCharsets.UTF_8));
            }
            return result.toString();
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
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.trim().isEmpty()) return name;
                }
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
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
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
