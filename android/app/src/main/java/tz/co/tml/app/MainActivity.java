package tz.co.tml.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.database.Cursor;
import android.net.Uri;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.URLUtil;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public class MainActivity extends Activity {

    private WebView webView;
    private DownloadManager manager;
    private Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        manager = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);

        webView = new WebView(this);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(
                    String url,
                    String userAgent,
                    String contentDisposition,
                    String mimeType,
                    long contentLength) {

                startDownload(url, userAgent, contentDisposition, mimeType);
            }
        });

        webView.loadUrl("https://bujura-stream-test.onrender.com");
        setContentView(webView);
    }

    private void startDownload(
            String url,
            String userAgent,
            String contentDisposition,
            String mimeType) {

        try {
            String fileName = URLUtil.guessFileName(
                    url, contentDisposition, mimeType);

            DownloadManager.Request request =
                    new DownloadManager.Request(Uri.parse(url));

            String cookies = CookieManager.getInstance().getCookie(url);

            if (cookies != null) {
                request.addRequestHeader("Cookie", cookies);
            }

            request.addRequestHeader("User-Agent", userAgent);

            request.setTitle(fileName);
            request.setDescription("BUJURA stream+ Download");
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);

            request.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, fileName);

            long downloadId = manager.enqueue(request);

            showProgress(downloadId, fileName);

        } catch (Exception e) {
            Toast.makeText(this,
                    "Download imeshindikana: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void showProgress(long downloadId, String fileName) {

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(35, 25, 35, 20);

        TextView name = new TextView(this);
        name.setText(fileName);

        ProgressBar progress = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);

        progress.setMax(100);

        TextView details = new TextView(this);
        details.setPadding(0, 20, 0, 0);

        layout.addView(name);
        layout.addView(progress);
        layout.addView(details);

        final Runnable[] pollTask = new Runnable[1];

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("BUJURA DOWNLOAD")
                .setView(layout)
                .setNegativeButton("Cancel", (d, w) -> {
                    manager.remove(downloadId);
                    handler.removeCallbacks(pollTask[0]);
                })
                .create();

        dialog.setCancelable(false);
        dialog.show();

        final long[] lastBytes = {0};
        final long[] lastTime = {System.currentTimeMillis()};

        pollTask[0] = new Runnable() {
            @Override
            public void run() {

                DownloadManager.Query query =
                        new DownloadManager.Query().setFilterById(downloadId);

                Cursor cursor = manager.query(query);

                if (cursor != null && cursor.moveToFirst()) {

                    long downloaded = cursor.getLong(
                            cursor.getColumnIndexOrThrow(
                                    DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));

                    long total = cursor.getLong(
                            cursor.getColumnIndexOrThrow(
                                    DownloadManager.COLUMN_TOTAL_SIZE_BYTES));

                    int status = cursor.getInt(
                            cursor.getColumnIndexOrThrow(
                                    DownloadManager.COLUMN_STATUS));

                    int percent = total > 0
                            ? (int) (downloaded * 100 / total) : 0;

                    long now = System.currentTimeMillis();

                    double speed = Math.max(0,
                            (downloaded - lastBytes[0]) * 1000.0 /
                            Math.max(1, now - lastTime[0]));

                    lastBytes[0] = downloaded;
                    lastTime[0] = now;

                    String speedText = speed >= 1024 * 1024
                            ? String.format(Locale.US, "%.2f MB/s",
                                    speed / (1024 * 1024))
                            : String.format(Locale.US, "%.1f KB/s",
                                    speed / 1024);

                    progress.setProgress(percent);

                    details.setText(
                            percent + "% completed\n" +
                            String.format(Locale.US, "%.1f MB / %.1f MB",
                                    downloaded / (1024.0 * 1024),
                                    total > 0 ? total / (1024.0 * 1024) : 0)
                            + "\nSpeed: " + speedText);

                    cursor.close();

                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        handler.removeCallbacks(this);
                        progress.setProgress(100);
                        dialog.dismiss();

                        Toast.makeText(MainActivity.this,
                                "Download imekamilika!",
                                Toast.LENGTH_LONG).show();
                        return;
                    }

                    if (status == DownloadManager.STATUS_FAILED) {
                        handler.removeCallbacks(this);
                        dialog.dismiss();

                        Toast.makeText(MainActivity.this,
                                "Download imeshindwa.",
                                Toast.LENGTH_LONG).show();
                        return;
                    }

                    handler.postDelayed(this, 1000);

                } else {
                    if (cursor != null) cursor.close();
                    handler.removeCallbacks(this);
                }
            }
        };

        handler.post(pollTask[0]);
    }

    @Override
    public void onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
