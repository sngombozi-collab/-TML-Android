package tz.co.tml.app;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.os.Environment;
import android.webkit.URLUtil;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Build;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import android.widget.FrameLayout;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.CookieManager;
import android.content.SharedPreferences;
import android.content.Intent;
import android.net.Uri;
import android.webkit.ValueCallback;
import org.json.*;
import java.net.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.ArrayDeque;
import java.util.Deque;

public class MainActivity extends Activity {

    private interface ApiCallback {
        void onResult(JSONObject result);
    }

    private static final String API =
        "https://web-production-9d565a68.up.railway.app/api";

    private static final String PREF = "bujura_native";
    private String token = "";
    private String username = "";
    private String role = "guest";

    private LinearLayout root, content, nav;
    private FrameLayout appFrame, splashLayer;
    private boolean homeLoadFailed = false;
    private LinearLayout splashRetryPanel;
    private final Handler splashHandler = new Handler(Looper.getMainLooper());
    private final Runnable splashTimeout = () -> showSplashRetry();
    private ScrollView pageScroll;
    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private static final int FILE_CHOOSER_REQUEST = 2026;
    private static final int MOVIE_PICKER_REQUEST = 2027;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 2028;
    private Uri selectedMovieUri;
    private EditText uploadTitle, uploadDescription, uploadCategory;
    private CheckBox uploadPremium;
    private String currentPage = "home";
    private final Deque<String> pageBackStack = new ArrayDeque<>();
    private final Deque<String> pageForwardStack = new ArrayDeque<>();
    private Button backButton, forwardButton;
    private long pendingUpdateDownloadId = -1;
    private Uri pendingInstallUri;
    private final Handler updateHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor =
        Executors.newSingleThreadExecutor();

    private final int BLUE = Color.rgb(15, 35, 75);
    private final int BG = Color.rgb(8, 17, 35);
    private final int WHITE = Color.WHITE;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        // Prevent Android from showing a white launch window before the splash is drawn.
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.rgb(4, 5, 10)));
        getWindow().getDecorView().setBackgroundColor(Color.rgb(4, 5, 10));

        SharedPreferences p = getSharedPreferences(PREF, MODE_PRIVATE);
        token = p.getString("token", "");
        username = p.getString("username", "");
        role = p.getString("role", "guest");

        buildHome();
        loadHome();
        if (!token.isEmpty()) syncWebSession();
        sendInstallHeartbeat();
        checkForAppUpdate();
    }

    private String getInstallId() {
        SharedPreferences prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        String id = prefs.getString("install_id", "");
        if (id.isEmpty()) {
            id = java.util.UUID.randomUUID().toString();
            prefs.edit().putString("install_id", id).apply();
        }
        return id;
    }

    private void sendInstallHeartbeat() {
        try {
            JSONObject body = new JSONObject();
            body.put("install_id", getInstallId());
            body.put("app_version", "1.0.0.4");
            request("/app/heartbeat", "POST", body, false, result -> {});
        } catch (Exception ignored) {}
    }

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override public void run() {
            sendInstallHeartbeat();
            updateHandler.postDelayed(this, 120000);
        }
    };

    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(12, 10, 12, 10);
        return t;
    }

    private Button button(String value, Runnable action) {
        Button b = new Button(this);
        b.setText(value);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void buildHome() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        TextView header = text("BUJURA PLUS 2026", 23, WHITE);
        header.setTypeface(null, Typeface.BOLD);
        header.setGravity(Gravity.CENTER);
        header.setBackgroundColor(BLUE);
        root.addView(header);

        TextView subtitle = text(
            "Movies • Series • Live TV", 13, Color.LTGRAY
        );
        subtitle.setGravity(Gravity.CENTER);
        root.addView(subtitle);

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        controls.setBackgroundColor(BLUE);
        backButton = button("← Back", this::goBack);
        forwardButton = button("Forward →", this::goForward);
        controls.addView(backButton, new LinearLayout.LayoutParams(0, 48, 1));
        controls.addView(forwardButton, new LinearLayout.LayoutParams(0, 48, 1));
        controls.addView(button("Reload", () -> { if (webView != null && "home".equals(currentPage)) webView.reload(); else renderCurrentPage(); }), new LinearLayout.LayoutParams(0, 48, 1));
        root.addView(controls);

        pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(true);
        pageScroll.setVerticalScrollBarEnabled(true);
        pageScroll.setSmoothScrollingEnabled(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(10, 10, 10, 20);
        pageScroll.addView(content);
        root.addView(pageScroll, new LinearLayout.LayoutParams(
            -1, 0, 1
        ));

        nav = new LinearLayout(this);
        nav.setBackgroundColor(BLUE);
        nav.setGravity(Gravity.CENTER);
        root.addView(nav);

        // Hide native bottom navigation; keep the full screen for page content.
        nav.setVisibility(View.GONE);

        appFrame = new FrameLayout(this);
        appFrame.setBackgroundColor(Color.rgb(4, 5, 10));
        appFrame.addView(root, new FrameLayout.LayoutParams(-1, -1));
        splashLayer = new FrameLayout(this);
        splashLayer.setBackgroundColor(Color.BLACK);
        splashLayer.addView(new SplashView(this), new FrameLayout.LayoutParams(-1, -1));

        splashRetryPanel = new LinearLayout(this);
        splashRetryPanel.setOrientation(LinearLayout.VERTICAL);
        splashRetryPanel.setGravity(Gravity.CENTER);
        splashRetryPanel.setPadding(24, 12, 24, 24);
        TextView retryMessage = text("Bado tunaunganisha na BUJURA. Hakikisha intaneti kisha jaribu tena.", 14, Color.WHITE);
        retryMessage.setGravity(Gravity.CENTER);
        Button retryButton = button("JARIBU TENA", () -> {
            splashRetryPanel.setVisibility(View.GONE);
            if (webView != null) webView.reload();
            else loadHome();
            splashHandler.removeCallbacks(splashTimeout);
            splashHandler.postDelayed(splashTimeout, 25000);
        });
        retryButton.setTextColor(Color.BLACK);
        retryButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(225, 177, 65)));
        splashRetryPanel.addView(retryMessage);
        splashRetryPanel.addView(retryButton);
        splashRetryPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams retryParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        splashLayer.addView(splashRetryPanel, retryParams);
        appFrame.addView(splashLayer, new FrameLayout.LayoutParams(-1, -1));
        setContentView(appFrame);
        splashHandler.postDelayed(splashTimeout, 25000);

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BLUE);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(
                insets.getSystemWindowInsetLeft(),
                insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(),
                insets.getSystemWindowInsetBottom()
            );
            return insets;
        });
        root.requestApplyInsets();
    }

    private void hideSplash() {
        splashHandler.removeCallbacks(splashTimeout);
        if (splashLayer != null) {
            splashLayer.animate().alpha(0f).setDuration(450).withEndAction(() -> {
                if (appFrame != null && splashLayer != null) appFrame.removeView(splashLayer);
                splashLayer = null;
            }).start();
        }
    }

    private void showSplashRetry() {
        if (splashLayer != null && splashRetryPanel != null) {
            splashRetryPanel.setVisibility(View.VISIBLE);
        }
    }

    private void ensureNativeContent() {
        if (webView != null && webView.getParent() == root) {
            root.removeView(webView);
        } else if (webView != null && webView.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) webView.getParent()).removeView(webView);
        }
        if (pageScroll.getParent() != root) {
            int navIndex = root.indexOfChild(nav);
            root.addView(pageScroll, navIndex, new LinearLayout.LayoutParams(-1, 0, 1));
        }
    }

    private void addNav(String name, Runnable action) {
        Button b = new Button(this);
        b.setText(name);
        b.setTextSize(10);
        b.setAllCaps(false);
        nav.addView(b, new LinearLayout.LayoutParams(0, 55, 1));
        b.setOnClickListener(v -> action.run());
    }

    private void heading(String title) {
        if (!"home".equals(currentPage)) ensureNativeContent();
        content.removeAllViews();
        TextView h = text(title, 21, WHITE);
        h.setTypeface(null, Typeface.BOLD);
        content.addView(h);
    }

    private void message(String value) {
        content.addView(text(value, 15, Color.LTGRAY));
    }

    private void card(String title, String description, Runnable action) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(8, 8, 8, 8);
        box.setBackgroundColor(Color.rgb(23, 39, 65));

        TextView name = text(title, 17, WHITE);
        name.setTypeface(null, Typeface.BOLD);
        box.addView(name);

        box.addView(text(description, 13, Color.LTGRAY));
        Button open = button("Open", action);
        box.addView(open);

        LinearLayout.LayoutParams lp =
            new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 5, 0, 10);
        content.addView(box, lp);
    }

    private void request(String path, String method, JSONObject body,
                         boolean authenticated,
                         ApiCallback callback) {

        executor.execute(() -> {
            JSONObject result = new JSONObject();
            HttpURLConnection conn = null;

            try {
                String normalizedPath = path.startsWith("/api/") ? path.substring(4) : path;
                URL url = new URL(API + normalizedPath);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod(method);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("Accept", "application/json");

                if (body != null) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty(
                        "Content-Type", "application/json"
                    );
                    OutputStream os = conn.getOutputStream();
                    os.write(body.toString().getBytes("UTF-8"));
                    os.close();
                }

                if (authenticated && !token.isEmpty()) {
                    conn.setRequestProperty(
                        "Authorization", "Bearer " + token
                    );
                }

                int status = conn.getResponseCode();
                InputStream is = status >= 400
                    ? conn.getErrorStream() : conn.getInputStream();

                if (is != null) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int n;
                    while ((n = is.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                    }
                    result = new JSONObject(
                        out.toString("UTF-8")
                    );
                    is.close();
                }

                if (status >= 400) {
                    result.put("success", false);
                }

            } catch (Exception e) {
                try {
                    result.put("success", false);
                    result.put("message", "Connection error: " + e.getMessage());
                } catch (Exception ignored) {}
            } finally {
                if (conn != null) conn.disconnect();
            }

            JSONObject finalResult = result;
            runOnUiThread(() -> callback.onResult(finalResult));
        });
    }


    private void syncWebSession() {
        if (token == null || token.isEmpty()) return;
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(API + "/web-session");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Authorization", "Bearer " + token);
                int status = conn.getResponseCode();
                if (status == 200) {
                    String setCookie = conn.getHeaderField("Set-Cookie");
                    if (setCookie != null && setCookie.contains("=")) {
                        String cookie = setCookie.split(";", 2)[0];
                        CookieManager manager = CookieManager.getInstance();
                        manager.setAcceptCookie(true);
                        manager.setCookie("https://web-production-9d565a68.up.railway.app", cookie);
                        manager.flush();
                        runOnUiThread(() -> {
                            if (webView != null && "home".equals(currentPage)) {
                                webView.reload();
                            }
                        });
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    // Exchange the WebView's existing website session for a Native API token.
    // This covers users who sign in on the website inside the app instead of
    // using the separate native login dialog.
    private void exchangeWebSessionToken(Runnable onSuccess) {
        String webCookie = CookieManager.getInstance().getCookie(
            "https://web-production-9d565a68.up.railway.app"
        );
        if (webCookie == null || webCookie.trim().isEmpty()) {
            toast("Ingia kwanza ili kupakua movie.");
            return;
        }
        executor.execute(() -> {
            HttpURLConnection conn = null;
            JSONObject result = new JSONObject();
            int status = 0;
            try {
                URL url = new URL(API + "/session-token");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Cookie", webCookie);
                status = conn.getResponseCode();
                InputStream stream = status >= 400
                    ? conn.getErrorStream() : conn.getInputStream();
                if (stream != null) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = stream.read(buffer)) != -1) out.write(buffer, 0, count);
                    stream.close();
                    result = new JSONObject(out.toString("UTF-8"));
                }
            } catch (Exception e) {
                try { result.put("message", "Session check failed: " + e.getMessage()); }
                catch (Exception ignored) {}
            } finally {
                if (conn != null) conn.disconnect();
            }
            JSONObject response = result;
            final int responseStatus = status;
            runOnUiThread(() -> {
                String newToken = response.optString("token", "");
                if (responseStatus == 200 && response.optBoolean("success") && !newToken.isEmpty()) {
                    token = newToken;
                    JSONObject account = response.optJSONObject("user");
                    if (account != null) {
                        username = account.optString("username", username);
                        role = account.optString("role", role);
                    }
                    getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putString("token", token)
                        .putString("username", username)
                        .putString("role", role)
                        .apply();
                    onSuccess.run();
                } else {
                    toast("Ingia kwanza ili kupakua movie.");
                }
            });
        });
    }

    private void clearWebSessionCookie() {
        try {
            CookieManager manager = CookieManager.getInstance();
            manager.setCookie("https://web-production-9d565a68.up.railway.app",
                "session=; Max-Age=0; Path=/; Secure; HttpOnly");
            manager.flush();
        } catch (Exception ignored) {}
    }

    private void loadHome() {
        navigatePage("home");
        heading("BUJURA stream+");

        if (webView == null) {
            webView = new WebView(this);
            // Avoid the default white WebView flash behind the welcome screen.
            webView.setBackgroundColor(BG);
            webView.setBackground(new ColorDrawable(BG));

            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setAllowFileAccess(true);
            settings.setAllowContentAccess(true);
            settings.setDomStorageEnabled(true);
            settings.setMediaPlaybackRequiresUserGesture(false);
            settings.setLoadWithOverviewMode(true);
            settings.setUseWideViewPort(true);

            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

            webView.setVerticalScrollBarEnabled(true);
            webView.setHorizontalScrollBarEnabled(false);
            webView.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, size) -> {
                // Route movie-page downloads through the manual quality picker.
                // The website link is /download/<movie_id>; direct DownloadManager
                // handling here would otherwise skip the quality selection dialog.
                try {
                    android.net.Uri parsedDownloadUri = android.net.Uri.parse(url);
                    java.util.regex.Matcher movieDownloadMatcher =
                        java.util.regex.Pattern.compile("^/download/(\\d+)/?$")
                            .matcher(parsedDownloadUri.getPath() == null ? "" : parsedDownloadUri.getPath());
                    if (movieDownloadMatcher.matches()) {
                        int movieId = Integer.parseInt(movieDownloadMatcher.group(1));
                        String movieTitle = URLUtil.guessFileName(url, contentDisposition, mimeType);
                        if (movieTitle != null && movieTitle.toLowerCase(java.util.Locale.ROOT).endsWith(".mp4")) {
                            movieTitle = movieTitle.substring(0, movieTitle.length() - 4);
                        }
                        showMovieDownloadQualities(movieId, movieTitle == null ? "Movie" : movieTitle);
                        return;
                    }
                } catch (Exception ignored) {
                    // Preserve the existing direct-download fallback for other links.
                }
                try {
                    DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                    String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
                    DownloadManager.Request download = new DownloadManager.Request(Uri.parse(url));
                    download.setTitle(fileName);
                    download.setDescription("Inapakua kutoka BUJURA stream+");
                    download.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    download.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                    download.setAllowedOverMetered(true);
                    download.setAllowedOverRoaming(true);
                    String cookie = CookieManager.getInstance().getCookie(url);
                    if (cookie != null) download.addRequestHeader("Cookie", cookie);
                    if (userAgent != null) download.addRequestHeader("User-Agent", userAgent);
                    manager.enqueue(download);
                    toast("Download imeanza: " + fileName);
                } catch (Exception e) { toast("Download imeshindwa: " + e.getMessage()); }
            });
            webView.setWebViewClient(new WebViewClient() {
                // Intercept the website's movie download route before WebView follows
                // its redirect to a storage URL. Otherwise DownloadListener may only
                // see the final file URL and start DownloadManager without the picker.
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                    if (request != null && request.isForMainFrame()
                            && interceptMovieDownload(request.getUrl().toString())) {
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    return interceptMovieDownload(url);
                }

                @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                    super.onPageStarted(view, url, favicon);
                    homeLoadFailed = false;
                }

                @Override public void onReceivedError(WebView view, android.webkit.WebResourceRequest request, android.webkit.WebResourceError error) {
                    super.onReceivedError(view, request, error);
                    if (request.isForMainFrame()) {
                        homeLoadFailed = true;
                        showSplashRetry();
                    }
                }

                @Override public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    if (!homeLoadFailed) hideSplash();
                    String css = "(function(){var s=document.createElement('style');s.innerHTML='html,body{width:100%!important;max-width:100%!important;min-height:100%!important;overflow-x:hidden!important;overflow-y:auto!important}body{box-sizing:border-box!important}*{box-sizing:border-box}';if(location.pathname.indexOf('/admin')===0){s.innerHTML+=' .container,.container-fluid,.admin-container,.main-content,.content,.page-container{width:100%!important;max-width:none!important;margin-left:0!important;margin-right:0!important}';}document.head.appendChild(s);})();";
                    view.evaluateJavascript(css, null);
                    updateNavigationButtons();
                }
            });
            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onShowFileChooser(
                    WebView view,
                    ValueCallback<Uri[]> callback,
                    WebChromeClient.FileChooserParams params
                ) {
                    if (filePathCallback != null) {
                        filePathCallback.onReceiveValue(null);
                    }

                    filePathCallback = callback;

                    try {
                        Intent intent = params.createIntent();
                        startActivityForResult(intent, FILE_CHOOSER_REQUEST);
                        return true;
                    } catch (Exception firstError) {
                        try {
                            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                            intent.addCategory(Intent.CATEGORY_OPENABLE);
                            intent.setType("*/*");
                            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,
                                params.getMode() ==
                                WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);

                            startActivityForResult(
                                Intent.createChooser(intent, "Chagua faili"),
                                FILE_CHOOSER_REQUEST
                            );
                            return true;
                        } catch (Exception secondError) {
                            filePathCallback = null;
                            callback.onReceiveValue(null);
                            runOnUiThread(() ->
                                Toast.makeText(MainActivity.this,
                                    "Imeshindwa kufungua mafaili: " +
                                    secondError.getMessage(),
                                    Toast.LENGTH_LONG).show()
                            );
                            return false;
                        }
                    }
                }
            });

            webView.loadUrl("https://web-production-9d565a68.up.railway.app");
        }

        if (webView.getParent() != null) {
            ((android.view.ViewGroup) webView.getParent()).removeView(webView);
        }
        if (pageScroll.getParent() == root) root.removeView(pageScroll);
        content.setPadding(0, 0, 0, 0);
        int navIndex = root.indexOfChild(nav);
        root.addView(webView, navIndex, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == MOVIE_PICKER_REQUEST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                selectedMovieUri = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(
                        selectedMovieUri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    );
                } catch (Exception ignored) {}

                if (uploadTitle != null) {
                    toast("Video imechaguliwa: " + selectedMovieUri.getLastPathSegment());
                }
            }
            return;
        }

        if (requestCode == FILE_CHOOSER_REQUEST) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    private void loadMovies() {
        navigatePage("movies");
        heading("Latest Movies");
        message("Loading movies...");
        request("/movies", "GET", null, false, data -> {
            heading("Latest Movies");
            if (!data.optBoolean("success")) {
                message(data.optString("message", "Unable to load movies"));
                return;
            }

            JSONArray movies = data.optJSONArray("movies");
            if (movies == null || movies.length() == 0) {
                message("No movies available yet.");
                return;
            }

            for (int i = 0; i < movies.length(); i++) {
                JSONObject movie = movies.optJSONObject(i);
                if (movie == null) continue;

                String title = movie.optString("title", "Movie");
                String description =
                    movie.optString("description", "BUJURA Movie");

                String video = movie.optString("video_url", "");
                int movieId = movie.optInt("id");

                card(title, description, () -> {
                    new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setMessage(description)
                        .setPositiveButton("Play", (d, w) -> {
                            if (!video.isEmpty()) openVideo(video);
                            else toast("Video haipatikani");
                        })
                        .setNeutralButton("Download", (d, w) ->
                            showMovieDownloadQualities(movieId, title))
                        .setNegativeButton("Close", null)
                        .show();
                });
            }
        });
    }

    private String formatDownloadSize(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(java.util.Locale.US, "%.2f GB", bytes / (1024d * 1024d * 1024d));
        }
        return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024d * 1024d));
    }

    private boolean interceptMovieDownload(String address) {
        try {
            Uri parsed = Uri.parse(address);
            String path = parsed.getPath() == null ? "" : parsed.getPath();
            java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("^/download/(\\d+)/?$").matcher(path);
            if (!matcher.matches()) return false;
            int movieId = Integer.parseInt(matcher.group(1));
            String title = parsed.getQueryParameter("title");
            if (title == null || title.trim().isEmpty()) {
                title = "Movie " + movieId;
            }
            showMovieDownloadQualities(movieId, title);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void showMovieDownloadQualities(int movieId, String title) {
        if (token.isEmpty()) {
            exchangeWebSessionToken(() -> showMovieDownloadQualities(movieId, title));
            return;
        }
        if (movieId <= 0) {
            toast("Movie ID haijapatikana.");
            return;
        }
        toast("Inatafuta download qualities...");
        request("/movies/" + movieId + "/download-options", "GET", null, true, data -> {
            if (!data.optBoolean("success")) {
                toast(data.optString("message", "Imeshindikana kupata qualities."));
                return;
            }
            JSONArray qualities = data.optJSONArray("qualities");
            if (qualities == null || qualities.length() == 0) {
                toast("Hakuna download quality iliyopo kwa sasa.");
                return;
            }
            String[] labels = new String[qualities.length()];
            String[] values = new String[qualities.length()];
            for (int i = 0; i < qualities.length(); i++) {
                JSONObject item = qualities.optJSONObject(i);
                if (item == null) continue;
                String quality = item.optString("quality", "original");
                values[i] = quality;
                labels[i] = item.optString("label", quality.toUpperCase())
                    + "  •  " + formatDownloadSize(item.optLong("size_bytes", 0));
            }
            String mode = data.optString("download_mode", "credit");
            int credits = data.optInt("credits", 0);
            new AlertDialog.Builder(this)
                .setTitle("Chagua Download Quality")
                .setMessage(title + "\nCredits zilizopo: " + credits
                    + ( "free".equals(mode) ? "\nDownload ni bure." : "\nKila download hutumia credit 1."))
                .setItems(labels, (dialog, which) ->
                    requestMovieDownload(movieId, title, values[which]))
                .setNegativeButton("Ghairi", null)
                .show();
        });
    }

    private void requestMovieDownload(int movieId, String title, String quality) {
        JSONObject body = new JSONObject();
        try { body.put("quality", quality); } catch (Exception ignored) {}
        toast("Inaandaa download ya " + quality.toUpperCase() + "...");
        request("/movies/" + movieId + "/download", "POST", body, true, data -> {
            if (!data.optBoolean("success")) {
                toast(data.optString("message", "Download imeshindikana."));
                return;
            }
            String url = data.optString("download_url", "");
            String filename = data.optString("filename", title + ".mp4");
            if (url.isEmpty()) {
                toast("Download link haijapatikana.");
                return;
            }
            try {
                DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                DownloadManager.Request download = new DownloadManager.Request(Uri.parse(url));
                download.setTitle(filename);
                download.setDescription("BUJURA PLUS 2026 • " + quality.toUpperCase()
                    + " • " + formatDownloadSize(data.optLong("size_bytes", 0)));
                download.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                download.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, filename);
                download.setAllowedOverMetered(true);
                download.setAllowedOverRoaming(true);
                long downloadId = manager.enqueue(download);
                showInAppDownloadProgress(downloadId, filename, data.optLong("size_bytes", -1));
            } catch (Exception e) {
                toast("Download imeshindwa: " + e.getMessage());
            }
        });
    }

    private void showInAppDownloadProgress(long downloadId, String filename, long expectedBytes) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(24, 18, 24, 8);

        TextView statusText = text("Inaandaa download...", 14, WHITE);
        TextView sizeText = text("0 MB / " +
            (expectedBytes > 0 ? formatDownloadSize(expectedBytes) : "Inahesabu..."), 12, WHITE);
        TextView speedText = text("Kasi: inasubiri...", 12, Color.LTGRAY);
        ProgressBar progressBar = new ProgressBar(this, null,
            android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        panel.addView(statusText);
        panel.addView(progressBar, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 18));
        panel.addView(sizeText);
        panel.addView(speedText);

        final long[] previousBytes = {0};
        final long[] previousTime = {android.os.SystemClock.elapsedRealtime()};
        final boolean[] finished = {false};
        final Runnable[] poll = new Runnable[1];
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("BUJURA • Download")
            .setView(panel)
            .setNegativeButton("Sitisha download", (d, which) -> {
                finished[0] = true;
                updateHandler.removeCallbacks(poll[0]);
                DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                manager.remove(downloadId);
                Toast.makeText(this, "Download imesitishwa.", Toast.LENGTH_SHORT).show();
            })
            .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> {
            if (!finished[0]) {
                finished[0] = true;
                updateHandler.removeCallbacks(poll[0]);
            }
        });
        dialog.show();
        poll[0] = () -> {
            if (isFinishing() || isDestroyed() || finished[0]) return;
            DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            DownloadManager.Query query = new DownloadManager.Query().setFilterById(downloadId);
            try (Cursor cursor = manager.query(query)) {
                if (cursor == null || !cursor.moveToFirst()) {
                    statusText.setText("Download haipatikani.");
                    finished[0] = true;
                    return;
                }
                int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                long downloaded = cursor.getLong(cursor.getColumnIndexOrThrow(
                    DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                long total = cursor.getLong(cursor.getColumnIndexOrThrow(
                    DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                if (total <= 0) total = expectedBytes;

                int percent = total > 0
                    ? (int) Math.min(100, downloaded * 100 / total) : 0;
                progressBar.setIndeterminate(total <= 0 && status == DownloadManager.STATUS_RUNNING);
                if (total > 0) progressBar.setProgress(percent);

                sizeText.setText(formatDownloadSize(Math.max(0, downloaded)) + " / " +
                    (total > 0 ? formatDownloadSize(total) : "Inahesabu..."));

                long now = android.os.SystemClock.elapsedRealtime();
                long elapsed = Math.max(1, now - previousTime[0]);
                long delta = Math.max(0, downloaded - previousBytes[0]);
                double bytesPerSecond = delta * 1000d / elapsed;
                if (bytesPerSecond > 0) {
                    String speed = formatDownloadSize((long) bytesPerSecond) + "/s";
                    if (total > downloaded) {
                        long seconds = (long) ((total - downloaded) / bytesPerSecond);
                        speedText.setText("Kasi: " + speed + " • Zimebaki takriban " +
                            (seconds / 60) + " dk " + (seconds % 60) + " sek");
                    } else {
                        speedText.setText("Kasi: " + speed);
                    }
                } else {
                    speedText.setText("Kasi: inasubiri mtandao...");
                }
                previousBytes[0] = downloaded;
                previousTime[0] = now;

                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    finished[0] = true;
                    progressBar.setIndeterminate(false);
                    progressBar.setProgress(100);
                    statusText.setText("Download imekamilika!");
                    sizeText.setText(formatDownloadSize(Math.max(0, downloaded)) +
                        " • Imehifadhiwa kwenye Downloads");
                    speedText.setText("BUJURA PLUS 2026");
                    dialog.setButton(AlertDialog.BUTTON_NEGATIVE, "Funga",
                        (d, which) -> dialog.dismiss());
                    return;
                } else if (status == DownloadManager.STATUS_FAILED) {
                    finished[0] = true;
                    int reason = cursor.getInt(cursor.getColumnIndexOrThrow(
                        DownloadManager.COLUMN_REASON));
                    statusText.setText("Download imeshindwa. Tafadhali jaribu tena.");
                    speedText.setText("Hitilafu: " + reason);
                    dialog.setButton(AlertDialog.BUTTON_NEGATIVE, "Funga",
                        (d, which) -> dialog.dismiss());
                    return;
                } else if (status == DownloadManager.STATUS_PAUSED) {
                    statusText.setText("Download imesimama kwa muda...");
                } else {
                    statusText.setText("Inapakua... " + (total > 0 ? percent + "%" : ""));
                }
            } catch (Exception e) {
                statusText.setText("Imeshindwa kufuatilia download.");
            }
            updateHandler.postDelayed(poll[0], 700);
        };
        updateHandler.post(poll[0]);
    }

    private void loadSeries() {
        navigatePage("series");
        heading("TV Series");
        message("Loading series...");
        request("/series", "GET", null, false, data -> {
            heading("TV Series");
            JSONArray list = data.optJSONArray("series");

            if (list == null || list.length() == 0) {
                message("No series available.");
                return;
            }

            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                card(
                    item.optString("title", "Series"),
                    item.optInt("episode_count") + " Episodes",
                    () -> toast("Series detail API itaongezwa")
                );
            }
        });
    }

    private void loadLive() {
        navigatePage("live");
        heading("Live TV");
        message("Loading channels...");
        request("/live", "GET", null, false, data -> {
            heading("Live TV");
            JSONArray list = data.optJSONArray("live");

            if (list == null || list.length() == 0) {
                message("No live channels available.");
                return;
            }

            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                String url = item.optString("stream_url", "");
                card(
                    item.optString("title", "Live Channel"),
                    "Live Channel",
                    () -> openVideo(url)
                );
            }
        });
    }

    private void openVideo(String address) {
        try {
            if (address == null || address.trim().isEmpty()) {
                toast("Video haipatikani");
                return;
            }

            android.content.Intent intent =
                new android.content.Intent(this, VideoPlayerActivity.class);

            intent.putExtra("video_url", address);
            startActivity(intent);

        } catch (Exception e) {
            toast("Cannot open video: " + e.getMessage());
        }
    }

    private void showPackages() {
        if (token.isEmpty()) {
            toast("Ingia kwanza ili kununua kifurushi.");
            return;
        }
        navigatePage("packages");
        heading("Vifurushi vya BUJURA");
        message("Inapakia vifurushi...");
        request("/packages", "GET", null, true, data -> {
            heading("Vifurushi vya BUJURA");
            if (!data.optBoolean("success")) {
                message(data.optString("message", "Imeshindikana kupakia vifurushi."));
                return;
            }
            message("Download credits: " + data.optInt("credits", 0));
            if (data.optBoolean("subscription_active")) {
                message("⭐ Subscription yako iko active. Unaangalia na kudownload bila matangazo.");
            }
            JSONArray packages = data.optJSONArray("packages");
            if (packages == null || packages.length() == 0) {
                message("Hakuna vifurushi vinavyopatikana kwa sasa.");
                return;
            }
            for (int i = 0; i < packages.length(); i++) {
                JSONObject item = packages.optJSONObject(i);
                if (item == null) continue;
                final int packageId = item.optInt("id");
                final String packageName = item.optString("name", "Package");
                final int price = item.optInt("price");
                final int days = item.optInt("duration_days");
                final String kind = item.optString("package_type", "credits");
                String detail = "TSh " + price;
                if ("subscription".equals(kind)) {
                    detail += " • " + days + " siku • Bila matangazo • Watch + Download unlimited";
                } else {
                    detail += " • " + item.optInt("download_limit") + " downloads";
                }
                card(packageName, detail, () ->
                    showPackagePaymentDialog(packageId, packageName, price));
            }
            content.addView(button("Back to Account", this::showAccount));
        });
    }

    private void showPackagePaymentDialog(int packageId, String packageName, int price) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(18, 8, 18, 8);

        EditText phone = new EditText(this);
        phone.setHint("Namba ya simu (07XXXXXXXX)");
        phone.setInputType(3);
        form.addView(phone);

        Spinner provider = new Spinner(this);
        String[] providers = {"M-Pesa", "HaloPesa"};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, providers);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        provider.setAdapter(adapter);
        form.addView(provider);

        new AlertDialog.Builder(this)
            .setTitle(packageName + " • TSh " + price)
            .setMessage("Chagua mtandao na weka namba utakayotumia kulipia.")
            .setView(form)
            .setPositiveButton("Endelea", (dialog, which) -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("package_id", packageId);
                    body.put("phone_number", phone.getText().toString().trim());
                    body.put("provider", provider.getSelectedItem().toString());
                    toast("Inaandaa ombi la malipo...");
                    request("/packages/purchase", "POST", body, true, result -> {
                        if (!result.optBoolean("success")) {
                            toast(result.optString("message", "Malipo hayajaanzishwa."));
                            return;
                        }
                        String reference = result.optString("reference", "");
                        String details = "Tuma TSh " + result.optInt("amount")
                            + " kupitia " + result.optString("provider")
                            + "\nNamba ya kutuma: " + result.optString("recipient_number")
                            + "\nJina: " + result.optString("recipient_name")
                            + "\nReference: " + reference
                            + "\n\nBaada ya kutuma pesa, weka Transaction ID uliyopokea.";
                        new AlertDialog.Builder(this)
                            .setTitle("Maelekezo ya Malipo")
                            .setMessage(details)
                            .setPositiveButton("Weka Transaction ID",
                                (d, w) -> showPackageTransactionDialog(reference))
                            .setNegativeButton("Baadaye", null)
                            .show();
                    });
                } catch (Exception e) {
                    toast("Imeshindikana kuanzisha malipo.");
                }
            })
            .setNegativeButton("Ghairi", null)
            .show();
    }

    private void showPackageTransactionDialog(String reference) {
        EditText transactionId = new EditText(this);
        transactionId.setHint("Provider Transaction ID");
        transactionId.setSingleLine(true);
        new AlertDialog.Builder(this)
            .setTitle("Wasilisha Transaction ID")
            .setMessage("Admin atathibitisha malipo kabla ya kuwasha kifurushi.")
            .setView(transactionId)
            .setPositiveButton("Wasilisha", (dialog, which) -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("reference", reference);
                    body.put("provider_transaction_id",
                        transactionId.getText().toString().trim());
                    request("/packages/submit-transaction-id", "POST", body, true, result -> {
                        if (result.optBoolean("success")) {
                            new AlertDialog.Builder(this)
                                .setTitle("Imepokelewa")
                                .setMessage(result.optString("message"))
                                .setPositiveButton("Sawa", (d, w) -> showPackages())
                                .show();
                        } else {
                            toast(result.optString("message", "Imeshindikana kuwasilisha ID."));
                        }
                    });
                } catch (Exception e) {
                    toast("Transaction ID si sahihi.");
                }
            })
            .setNegativeButton("Ghairi", null)
            .show();
    }

    private void showAccount() {
        navigatePage("account");
        heading("My Account");

        if (!token.isEmpty()) {
            message("Logged in as: " + username);
            message("Role: " + role);
            content.addView(button("💳 Nunua Kifurushi", this::showPackages));

            if ("admin".equals(role)) {
                content.addView(button(
                    "Admin Dashboard", this::loadAdmin
                ));
                content.addView(button(
                    "Movie Upload", this::showMovieUpload
                ));
            }

            content.addView(button("Logout", () -> {
                token = "";
                username = "";
                role = "guest";
                getSharedPreferences(PREF, MODE_PRIVATE)
                    .edit().clear().apply();
                clearWebSessionCookie();
                showAccount();
            }));
        } else {
            message("Login to your BUJURA account.");
            content.addView(button(
                "User Login", () -> loginDialog(false)
            ));
            content.addView(button(
                "Admin Login", () -> loginDialog(true)
            ));
        }
    }


    private void showMovieUpload() {
        if (!"admin".equals(role) || token.isEmpty()) {
            toast("Admin access required.");
            return;
        }

        navigatePage("movie-upload");
        selectedMovieUri = null;
        heading("Upload New Movie");
        message("Video itapakiwa moja kwa moja kwenye BUJURA server.");

        uploadTitle = new EditText(this);
        uploadTitle.setHint("Movie title");
        content.addView(uploadTitle);

        uploadDescription = new EditText(this);
        uploadDescription.setHint("Description");
        uploadDescription.setMinLines(2);
        content.addView(uploadDescription);

        uploadCategory = new EditText(this);
        uploadCategory.setHint("Category (mfano Action, Drama)");
        uploadCategory.setText("Movies");
        content.addView(uploadCategory);

        uploadPremium = new CheckBox(this);
        uploadPremium.setText("Premium Movie");
        uploadPremium.setTextColor(WHITE);
        content.addView(uploadPremium);

        TextView selected = text("Hakuna video iliyochaguliwa.", 14, WHITE);
        content.addView(selected);

        content.addView(button("Choose Video", () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("video/*");
            pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                          Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(pick, MOVIE_PICKER_REQUEST);
        }));

        content.addView(button("Start Upload", () -> {
            if (!"admin".equals(role) || token.isEmpty()) {
                toast("Admin access required.");
                return;
            }

            String title = uploadTitle.getText().toString().trim();
            if (title.isEmpty()) {
                toast("Ingiza movie title.");
                return;
            }
            if (selectedMovieUri == null) {
                toast("Chagua video kwanza.");
                return;
            }

            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST
                );
                toast("Ruhusu notifications kisha bonyeza Start Upload tena.");
                return;
            }

            Intent service = new Intent(this, UploadService.class);
            service.putExtra(UploadService.EXTRA_TOKEN, token);
            service.putExtra(UploadService.EXTRA_URI, selectedMovieUri.toString());
            service.putExtra(UploadService.EXTRA_TITLE, title);
            service.putExtra(UploadService.EXTRA_DESCRIPTION,
                uploadDescription.getText().toString().trim());
            service.putExtra(UploadService.EXTRA_CATEGORY,
                uploadCategory.getText().toString().trim());
            service.putExtra(UploadService.EXTRA_PREMIUM,
                uploadPremium.isChecked());

            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(service);
                } else {
                    startService(service);
                }
                toast("Upload imeanzishwa. Angalia notification.");
            } catch (Exception e) {
                toast("Imeshindwa kuanza upload: " + e.getMessage());
            }
        }));

        content.addView(button("Back to Account", this::showAccount));
    }

    private void loginDialog(boolean admin) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(20, 5, 20, 5);

        EditText user = new EditText(this);
        user.setHint("Username");
        form.addView(user);

        EditText pass = new EditText(this);
        pass.setHint("Password");
        pass.setInputType(129);
        form.addView(pass);

        new AlertDialog.Builder(this)
            .setTitle(admin ? "Admin Login" : "User Login")
            .setView(form)
            .setPositiveButton("Login", (d, w) -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("username", user.getText().toString().trim());
                    body.put("password", pass.getText().toString());

                    request(
                        admin ? "/api/admin/login" : "/api/login",
                        "POST", body, false, result -> {
                            if (!result.optBoolean("success")) {
                                toast(result.optString(
                                    "message", "Login failed"
                                ));
                                return;
                            }

                            token = result.optString("token", "");
                            JSONObject account = result.optJSONObject("user");
                            if (account != null) {
                                username = account.optString("username", "");
                                role = account.optString("role", "user");
                            }

                            getSharedPreferences(PREF, MODE_PRIVATE)
                                .edit()
                                .putString("token", token)
                                .putString("username", username)
                                .putString("role", role)
                                .apply();

                            syncWebSession();
                            showAccount();
                            toast("Login successful");
                        }
                    );
                } catch (Exception e) {
                    toast("Invalid login details");
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void loadAdmin() {
        navigatePage("admin");
        heading("Admin Dashboard");
        message("Loading dashboard...");
        request("/api/admin/dashboard", "GET", null, true, data -> {
            heading("Admin Dashboard");
            if (!data.optBoolean("success")) {
                message(data.optString("message", "Access denied"));
                return;
            }

            JSONObject counts = data.optJSONObject("counts");
            if (counts != null) {
                message("Movies: " + counts.optInt("movies"));
                message("Users: " + counts.optInt("users"));
                message("Live channels: " + counts.optInt("live"));
                message("Series: " + counts.optInt("series"));
            }
        });
    }


    // Checks the latest signed APK release without interrupting normal app startup.
    private void checkForAppUpdate() {
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("https://api.github.com/repos/sngombozi-collab/-TML-Android/releases/tags/native-apk-latest");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                if (conn.getResponseCode() != 200) return;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream in = conn.getInputStream()) {
                    byte[] buffer = new byte[4096]; int n;
                    while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                }
                JSONObject release = new JSONObject(out.toString("UTF-8"));
                JSONArray assets = release.optJSONArray("assets");
                if (assets == null) return;
                String versionUrl = null;
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset != null && "version.json".equals(asset.optString("name"))) {
                        versionUrl = asset.optString("browser_download_url", null);
                        break;
                    }
                }
                if (versionUrl == null) return;
                JSONObject version = fetchUpdateJson(versionUrl);
                if (version == null) return;
                int latestCode = version.optInt("versionCode", 0);
                String latestName = version.optString("versionName", "");
                String apkUrl = version.optString("apkUrl", "");
                int installedCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
                if (latestCode > installedCode && !apkUrl.isEmpty()) {
                    final String name = latestName;
                    final String downloadUrl = apkUrl;
                    runOnUiThread(() -> showUpdateDialog(name, downloadUrl));
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private JSONObject fetchUpdateJson(String address) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(address).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buffer = new byte[2048]; int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            return new JSONObject(out.toString("UTF-8"));
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void showUpdateDialog(String versionName, String apkUrl) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
            .setTitle("BUJURA PLUS 2026 – Update mpya")
            .setMessage("Toleo jipya " + versionName + " linapatikana. Ungependa kusasisha sasa?")
            .setPositiveButton("Ruhusu", (dialog, which) -> downloadUpdate(apkUrl, versionName))
            .setNegativeButton("Baadaye", null)
            .setCancelable(true)
            .show();
    }

    private void downloadUpdate(String apkUrl, String versionName) {
        try {
            DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(apkUrl));
            request.setTitle("BUJURA PLUS 2026 " + versionName);
            request.setDescription("Inapakua update rasmi...");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "BUJURA-PLUS-2026-update.apk");
            pendingUpdateDownloadId = manager.enqueue(request);
            toast("Update inapakuliwa. Utaombwa kuruhusu usakinishaji ikikamilika.");
            watchUpdateDownload();
        } catch (Exception e) {
            toast("Imeshindwa kuanza update: " + e.getMessage());
        }
    }

    private void watchUpdateDownload() {
        updateHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (pendingUpdateDownloadId < 0) return;
                DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                DownloadManager.Query query = new DownloadManager.Query().setFilterById(pendingUpdateDownloadId);
                try (Cursor cursor = manager.query(query)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        if (status == DownloadManager.STATUS_SUCCESSFUL) {
                            pendingInstallUri = manager.getUriForDownloadedFile(pendingUpdateDownloadId);
                            pendingUpdateDownloadId = -1;
                            installDownloadedUpdate();
                            return;
                        } else if (status == DownloadManager.STATUS_FAILED) {
                            int reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                            pendingUpdateDownloadId = -1;
                            toast("Upakuaji wa update umeshindwa. Jaribu tena. (" + reason + ")");
                            return;
                        }
                    }
                } catch (Exception e) {
                    pendingUpdateDownloadId = -1;
                    toast("Imeshindwa kuthibitisha APK iliyopakuliwa.");
                    return;
                }
                updateHandler.postDelayed(this, 1000);
            }
        }, 1000);
    }

    private void installDownloadedUpdate() {
        if (pendingInstallUri == null) {
            toast("APK ya update haijapatikana.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            toast("Ruhusu Install unknown apps kwa BUJURA, kisha rudi hapa.");
            Intent settings = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + getPackageName()));
            startActivity(settings);
            return;
        }
        try {
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(pendingInstallUri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(install);
        } catch (Exception e) {
            toast("Imeshindwa kufungua kisakinishi cha Android: " + e.getMessage());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        sendInstallHeartbeat();
        updateHandler.removeCallbacks(heartbeatRunnable);
        updateHandler.postDelayed(heartbeatRunnable, 120000);
        if (pendingInstallUri != null &&
            (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls())) {
            installDownloadedUpdate();
        }
    }

    @Override
    protected void onPause() {
        updateHandler.removeCallbacks(heartbeatRunnable);
        super.onPause();
    }

    private void toast(String value) {
        Toast.makeText(this, value, Toast.LENGTH_LONG).show();
    }


    private void navigatePage(String page) {
        if (!page.equals(currentPage)) {
            pageBackStack.push(currentPage);
            pageForwardStack.clear();
            currentPage = page;
        }
        updateNavigationButtons();
    }

    private void updateNavigationButtons() {
        if (backButton != null) backButton.setEnabled(!pageBackStack.isEmpty() || (webView != null && webView.canGoBack()));
        if (forwardButton != null) forwardButton.setEnabled(!pageForwardStack.isEmpty() || (webView != null && webView.canGoForward()));
    }

    private void renderCurrentPage() {
        switch (currentPage) {
            case "movies": loadMovies(); break;
            case "series": loadSeries(); break;
            case "live": loadLive(); break;
            case "account": showAccount(); break;
            case "admin": loadAdmin(); break;
            case "movie-upload": showMovieUpload(); break;
            default: loadHome(); break;
        }
    }

    private void goBack() {
        if (!pageBackStack.isEmpty()) {
            pageForwardStack.push(currentPage);
            currentPage = pageBackStack.pop();
            renderCurrentPage();
        } else if (webView != null && webView.canGoBack()) webView.goBack();
        updateNavigationButtons();
    }

    private void goForward() {
        if (!pageForwardStack.isEmpty()) {
            pageBackStack.push(currentPage);
            currentPage = pageForwardStack.pop();
            renderCurrentPage();
        } else if (webView != null && webView.canGoForward()) webView.goForward();
        updateNavigationButtons();
    }

    @Override
    public void onBackPressed() {
        if (!pageBackStack.isEmpty()) goBack();
        else if (webView != null && webView.canGoBack()) webView.goBack();
        else if (!"home".equals(currentPage)) {
            currentPage = "home";
            renderCurrentPage();
        } else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
        executor.shutdown();
    }
}
