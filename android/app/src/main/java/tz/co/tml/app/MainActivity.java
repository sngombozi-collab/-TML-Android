package tz.co.tml.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.database.Cursor;
import android.net.Uri;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.URLUtil;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Locale;

public class MainActivity extends Activity {

    private WebView webView;
    private DownloadManager manager;
    private Handler handler = new Handler(Looper.getMainLooper());

    private EditText addressBar;
    private ProgressBar pageProgress;
    private Button backButton;
    private Button forwardButton;

    private SharedPreferences preferences;

    private static final String HOME_URL = "https://bujura-stream-test.onrender.com/";
    private static final String PREFS = "bujura_browser_data";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        manager = (DownloadManager)
                getSystemService(Context.DOWNLOAD_SERVICE);

        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);

        buildBrowser();
        configureWebView();

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        }

        if (webView.getUrl() == null) {
            webView.loadUrl(HOME_URL);
        }
    }

    private void buildBrowser() {

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        TextView title = new TextView(this);
        title.setText("BUJURA PLUS 2026");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(19);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(16, 12, 12, 12);
        title.setBackgroundColor(0xFF172554);
        title.setTypeface(null, 1);

        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                54));

        LinearLayout addressRow = new LinearLayout(this);
        addressRow.setOrientation(LinearLayout.HORIZONTAL);
        addressRow.setPadding(8, 8, 8, 6);
        addressRow.setGravity(Gravity.CENTER_VERTICAL);

        addressBar = new EditText(this);
        addressBar.setSingleLine(true);
        addressBar.setTextSize(14);
        addressBar.setHint("Search Google or enter website");
        addressBar.setInputType(1);
        addressBar.setImeOptions(EditorInfo.IME_ACTION_GO);
        addressBar.setSelectAllOnFocus(false);

        addressRow.addView(addressBar, new LinearLayout.LayoutParams(
                0, 48, 1));

        Button goButton = makeButton("GO");
        addressRow.addView(goButton, new LinearLayout.LayoutParams(
                58, 48));

        root.addView(addressRow);

        goButton.setOnClickListener(v -> openAddress());

        addressBar.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event != null &&
                    event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                openAddress();
                return true;
            }
            return false;
        });

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(3, 3, 3, 5);

        backButton = addControl(controls, "‹", () -> {
            if (webView.canGoBack()) webView.goBack();
        });

        forwardButton = addControl(controls, "›", () -> {
            if (webView.canGoForward()) webView.goForward();
        });

        addControl(controls, "⌂", () -> webView.loadUrl(HOME_URL));
        addControl(controls, "↻", () -> webView.reload());
        Button bookmarkButton = addControl(controls, "★", this::addBookmark);
        bookmarkButton.setOnLongClickListener(v -> {
            showBookmarks();
            return true;
        });
        addControl(controls, "◷", this::showHistory);
        addControl(controls, "↓", this::showDownloads);

        root.addView(controls);

        pageProgress = new ProgressBar(
                this, null,
                android.R.attr.progressBarStyleHorizontal);

        pageProgress.setMax(100);
        pageProgress.setProgress(0);

        root.addView(pageProgress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 4));

        webView = new WebView(this);

        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
    }

    private Button makeButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(13);
        button.setPadding(2, 0, 2, 0);
        return button;
    }

    private Button addControl(
            LinearLayout parent,
            String label,
            Runnable action) {

        Button button = makeButton(label);

        parent.addView(button, new LinearLayout.LayoutParams(
                0, 46, 1));

        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void configureWebView() {

        WebSettings settings = webView.getSettings();

        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance()
                .setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {

            @Override
            public boolean shouldOverrideUrlLoading(
                    WebView view,
                    WebResourceRequest request) {

                return handleUrl(request.getUrl().toString());
            }

            @Override
            public boolean shouldOverrideUrlLoading(
                    WebView view,
                    String url) {

                return handleUrl(url);
            }

            @Override
            public void onPageStarted(
                    WebView view,
                    String url,
                    android.graphics.Bitmap favicon) {

                addressBar.setText(url);
                pageProgress.setVisibility(View.VISIBLE);
                pageProgress.setProgress(0);
                updateNavigation();
            }

            @Override
            public void onPageFinished(WebView view, String url) {

                addressBar.setText(url);
                saveHistory(url);
                updateNavigation();
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {

            @Override
            public void onProgressChanged(
                    WebView view,
                    int progress) {

                pageProgress.setProgress(progress);

                pageProgress.setVisibility(
                        progress >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.trim().isEmpty()) {
                    setTitle("BUJURA PLUS 2026");
                }
            }
        });

        webView.setDownloadListener((url, userAgent,
                contentDisposition, mimeType, contentLength) -> {

            startDownload(url, userAgent,
                    contentDisposition, mimeType);
        });
    }

    private boolean handleUrl(String url) {

        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();

        if ("http".equalsIgnoreCase(scheme) ||
                "https".equalsIgnoreCase(scheme)) {
            return false;
        }

        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this,
                    "Link hii haiwezi kufunguliwa.",
                    Toast.LENGTH_SHORT).show();
        }

        return true;
    }

    private void openAddress() {

        String input = addressBar.getText().toString().trim();

        if (input.isEmpty()) return;

        String url;

        if (input.matches("(?i)^https?://.*")) {
            url = input;
        } else if (input.contains(" ") ||
                (!input.contains(".") &&
                !input.equalsIgnoreCase("localhost"))) {

            try {
                url = "https://www.google.com/search?q=" +
                        URLEncoder.encode(input, "UTF-8");
            } catch (Exception e) {
                url = HOME_URL;
            }

        } else {
            url = "https://" + input;
        }

        webView.loadUrl(url);
        addressBar.clearFocus();

        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                getSystemService(INPUT_METHOD_SERVICE);

        if (imm != null) {
            imm.hideSoftInputFromWindow(
                    addressBar.getWindowToken(), 0);
        }
    }

    private void updateNavigation() {
        if (backButton != null) {
            backButton.setEnabled(webView.canGoBack());
        }

        if (forwardButton != null) {
            forwardButton.setEnabled(webView.canGoForward());
        }
    }

    private ArrayList<String> readList(String key) {

        ArrayList<String> items = new ArrayList<>();

        try {
            JSONArray array = new JSONArray(
                    preferences.getString(key, "[]"));

            for (int i = 0; i < array.length(); i++) {
                items.add(array.getString(i));
            }
        } catch (Exception ignored) {
        }

        return items;
    }

    private void saveList(String key, ArrayList<String> items) {

        JSONArray array = new JSONArray();

        for (String item : items) {
            array.put(item);
        }

        preferences.edit()
                .putString(key, array.toString())
                .apply();
    }

    private void saveHistory(String url) {

        if (url == null || url.isEmpty()) return;

        ArrayList<String> history = readList("history");

        history.remove(url);
        history.add(0, url);

        while (history.size() > 100) {
            history.remove(history.size() - 1);
        }

        saveList("history", history);
    }

    private void addBookmark() {

        String url = webView.getUrl();

        if (url == null) return;

        ArrayList<String> bookmarks = readList("bookmarks");

        if (bookmarks.contains(url)) {
            Toast.makeText(this,
                    "Website tayari ipo kwenye Bookmarks.",
                    Toast.LENGTH_SHORT).show();
            return;
        }

        bookmarks.add(0, url);
        saveList("bookmarks", bookmarks);

        Toast.makeText(this,
                "Bookmark imehifadhiwa.",
                Toast.LENGTH_SHORT).show();
    }

    private void showSavedList(String key, String title) {

        ArrayList<String> items = readList(key);

        if (items.isEmpty()) {
            Toast.makeText(this,
                    "Hakuna taarifa zilizohifadhiwa.",
                    Toast.LENGTH_SHORT).show();
            return;
        }

        String[] entries = items.toArray(new String[0]);

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(entries, (dialog, which) -> {
                    webView.loadUrl(entries[which]);
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void showHistory() {
        showSavedList("history", "BUJURA History");
    }

    private void showBookmarks() {
        showSavedList("bookmarks", "BUJURA Bookmarks");
    }

    private void showDownloads() {

        try {
            Intent intent = new Intent(
                    DownloadManager.ACTION_VIEW_DOWNLOADS);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this,
                    "Downloads hazipatikani.",
                    Toast.LENGTH_SHORT).show();
        }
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
            request.setDescription("BUJURA PLUS 2026 Download");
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
                this, null,
                android.R.attr.progressBarStyleHorizontal);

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
                        new DownloadManager.Query()
                        .setFilterById(downloadId);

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
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);

        if (webView != null) {
            webView.saveState(outState);
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
            webView = null;
        }

        super.onDestroy();
    }
}
