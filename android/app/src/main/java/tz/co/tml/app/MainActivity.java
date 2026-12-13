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
    private AlertDialog movieDownloadDialog;
    private AlertDialog downloadLoadingDialog;
    // Preserve the requested movie while the user purchases download credits.
    private int pendingDownloadMovieId = 0;
    private int pendingStakabaPackageId = 0;
    private boolean stakabaCheckInFlight = false;
    private final Runnable stakabaPollRunnable = new Runnable() {
        @Override public void run() {
            SharedPreferences prefs = getSharedPreferences(PREF, MODE_PRIVATE);
            String reference = prefs.getString("pending_stakaba_reference", "");
            if (!reference.isEmpty()) {
                // A valid WebView session cookie can authorize payment status
                // checks even when the user signed in through the website.
                checkStakabaPayment(reference);
            }
        }
    };
    private String pendingDownloadMovieTitle = "";
    private TextView movieDownloadStatus, movieDownloadSpeed;
    private ProgressBar movieDownloadProgress;
    private Button moviePauseButton, movieResumeButton, movieCancelButton;
    private boolean downloadReceiverRegistered = false;
    private final android.content.BroadcastReceiver downloadReceiver =
        new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context context, Intent intent) {
                if (DownloadService.ACTION_PROGRESS.equals(intent.getAction())) {
                    updateDownloadProgress(intent);
                }
            }
        };
    private final ExecutorService executor =
        Executors.newSingleThreadExecutor();

    private final int BLUE = Color.rgb(15, 35, 75);
    private final int BG = Color.rgb(8, 17, 35);
    private final int WHITE = Color.WHITE;
    private final int GOLD = Color.rgb(255, 193, 7);
    private final int CYAN = Color.rgb(0, 200, 220);
    private final int PANEL = Color.rgb(17, 29, 52);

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
        pendingDownloadMovieId = p.getInt("pending_download_movie_id", 0);
        pendingDownloadMovieTitle = p.getString("pending_download_movie_title", "");
        pendingStakabaPackageId = p.getInt("pending_stakaba_package_id", 0);
        registerDownloadReceiver();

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
            body.put("app_version", getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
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

        // Keep only a compact utility bar; the Railway website already provides
        // its own BUJURA branding and page navigation.
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setBackgroundColor(BG);
        controls.setPadding(6, 2, 6, 2);
        backButton = button("← Back", this::goBack);
        backButton.setTextSize(12);
        Button reloadButton = button("↻ Reload", () -> {
            if (webView != null && "home".equals(currentPage)) webView.reload();
            else renderCurrentPage();
        });
        reloadButton.setTextSize(12);
        controls.addView(backButton, new LinearLayout.LayoutParams(0, 40, 1));
        controls.addView(reloadButton, new LinearLayout.LayoutParams(0, 40, 1));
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
        if (webView != null && homeLoadFailed) {
            showOfflineHome();
            return;
        }
        if (splashLayer != null && splashRetryPanel != null) {
            splashRetryPanel.setVisibility(View.VISIBLE);
        }
    }

    private void showOfflineHome() {
        if (webView != null && webView.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) webView.getParent()).removeView(webView);
        }
        ensureNativeContent();
        currentPage = "home";
        heading("BUJURA PLUS 2026");
        TextView status = text("HAUNA INTERNET — UPO OFFLINE", 16, GOLD);
        status.setTypeface(null, Typeface.BOLD);
        content.addView(status);
        message("App imefunguka bila internet. Unaweza kuangalia maudhui uliyopakua na yaliyohifadhiwa kwenye simu. Huduma za Live TV, streaming na taarifa mpya zinahitaji internet.");
        card("Pakua ulizohifadhi", "Fungua sehemu ya mafaili yaliyopakuliwa kwenye simu.", () -> {
            Intent intent = new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS);
            try { startActivity(intent); } catch (Exception e) { toast("Imeshindwa kufungua Downloads."); }
        });
        card("Jaribu kuunganisha tena", "Internet ikirudi, fungua ukurasa wa BUJURA kutoka Railway.", () -> {
            homeLoadFailed = false;
            loadHome();
        });
        hideSplash();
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

                // Set authentication headers BEFORE opening the request body.
                // HttpURLConnection may commit headers when getOutputStream() is called.
                if (authenticated) {
                    if (token != null && !token.isEmpty()) {
                        conn.setRequestProperty("Authorization", "Bearer " + token);
                    }
                    // Also send the WebView session so Browser Login and Native Login
                    // can both authorize the same download-options/download API.
                    String webCookie = CookieManager.getInstance().getCookie(
                        "https://web-production-9d565a68.up.railway.app");
                    if (webCookie != null && !webCookie.isEmpty()) {
                        conn.setRequestProperty("Cookie", webCookie);
                    }
                }

                if (body != null) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json");
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body.toString().getBytes("UTF-8"));
                    }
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
            // Prefer a previously cached page when the device is offline.
            settings.setCacheMode(android.webkit.WebSettings.LOAD_CACHE_ELSE_NETWORK);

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
                // Never allow a raw video/storage URL to fall through to DownloadManager.
                // Movie files must be issued by the authenticated /movies/{id}/download API,
                // which enforces credits/subscription on the server before returning a URL.
                try {
                    String candidateName = URLUtil.guessFileName(url, contentDisposition, mimeType);
                    String lowerName = candidateName == null ? "" : candidateName.toLowerCase(java.util.Locale.ROOT);
                    String lowerPath = android.net.Uri.parse(url).getPath();
                    lowerPath = lowerPath == null ? "" : lowerPath.toLowerCase(java.util.Locale.ROOT);
                    String lowerMime = mimeType == null ? "" : mimeType.toLowerCase(java.util.Locale.ROOT);
                    boolean isVideoFile = lowerMime.startsWith("video/")
                        || lowerName.matches(".*\\\\.(mp4|m4v|mkv|webm|avi|mov|mpeg|mpg|3gp)$")
                        || lowerPath.matches(".*\\\\.(mp4|m4v|mkv|webm|avi|mov|mpeg|mpg|3gp)$");
                    if (isVideoFile) {
                        toast("Download ya movie lazima ipitie kitufe cha BUJURA ili credits zikaguliwe.");
                        return;
                    }
                } catch (Exception ignored) {
                    toast("Download ya moja kwa moja imezuiwa. Tumia kitufe cha Download cha movie.");
                    return;
                }
                try {
                    String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
                    startControlledDownload(url, fileName,
                        CookieManager.getInstance().getCookie(url), userAgent);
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
                        showOfflineHome();
                    }
                }

                @Override public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    if (!homeLoadFailed) hideSplash();
                    String css = "(function(){var s=document.createElement('style');s.innerHTML='html,body{width:100%!important;max-width:100%!important;min-height:100%!important;overflow-x:hidden!important;overflow-y:auto!important}body{box-sizing:border-box!important}*{box-sizing:border-box}.bujura-apk-priority,.bujura-global-apk{display:none!important;visibility:hidden!important;height:0!important;overflow:hidden!important}';if(location.pathname.indexOf('/admin')===0){s.innerHTML+=' .container,.container-fluid,.admin-container,.main-content,.content,.page-container{width:100%!important;max-width:none!important;margin-left:0!important;margin-right:0!important}';}document.head.appendChild(s);document.querySelectorAll('.bujura-apk-priority,.bujura-global-apk').forEach(function(e){e.remove();});if(location.pathname==='/'||location.pathname===''){document.querySelectorAll('a[href]').forEach(function(a){var label=(a.innerText||a.textContent||'').toLowerCase();var href=(a.getAttribute('href')||'').toLowerCase();if(label.indexOf('download bujura plus 2026')!==-1||label.indexOf('pakua native android app rasmi hapa')!==-1||/\\.apk(?:$|[?#])/.test(href)){var box=a.closest('section,article,.card,.alert,.download-card,[class*=download]')||a;box.remove();}});}var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);var n;var remove=[];while(n=w.nextNode()){var t=(n.nodeValue||'').trim();if(t.indexOf('{% if')===0||t==='{% endif %}'||t.indexOf('{% endif %}')===0){remove.push(n);}}remove.forEach(function(n){n.parentNode&&n.parentNode.removeChild(n);});})();";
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

    private boolean hasNativeOrWebSession() {
        if (token != null && !token.trim().isEmpty()) return true;
        try {
            String cookies = CookieManager.getInstance().getCookie(
                "https://web-production-9d565a68.up.railway.app");
            if (cookies == null) return false;
            for (String cookie : cookies.split(";")) {
                if (cookie.trim().startsWith("session=")
                        && cookie.trim().length() > "session=".length()) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private boolean interceptMovieDownload(String address) {
        try {
            Uri parsed = Uri.parse(address);
            String path = parsed.getPath() == null ? "" : parsed.getPath();
            java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("^/download/(\\d+)/?$").matcher(path);
            if (!matcher.matches()) return false;

            // Use the native quality picker for either Native Login or an active
            // website session inside this WebView. The API request sends both credentials.
            if (!hasNativeOrWebSession()) return false;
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
        if (!hasNativeOrWebSession()) {
            toast("Ingia kwanza ili kuchagua download quality.");
            return;
        }
        if (movieId <= 0) {
            toast("Movie ID haijapatikana.");
            return;
        }
        showDownloadLoading("Inatafuta ubora wa video...");
        request("/movies/" + movieId + "/download-options", "GET", null, true, data -> {
            dismissDownloadLoading();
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
            boolean subscriptionActive = data.optBoolean("subscription_active", false);
            if ("credit".equalsIgnoreCase(mode) && credits < 1 && !subscriptionActive) {
                pendingDownloadMovieId = movieId;
                pendingDownloadMovieTitle = title;
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                    .putInt("pending_download_movie_id", movieId)
                    .putString("pending_download_movie_title", title).apply();
                showPackages();
                return;
            }

            // The requested flow starts downloading immediately when a credit is available.
            // Prefer the original quality; otherwise use the first server-provided option.
            String selectedQuality = "original";
            boolean originalAvailable = false;
            for (String quality : values) {
                if ("original".equalsIgnoreCase(quality)) {
                    originalAvailable = true;
                    break;
                }
            }
            if (!originalAvailable) {
                for (String quality : values) {
                    if (quality != null && !quality.trim().isEmpty()) {
                        selectedQuality = quality;
                        break;
                    }
                }
            }
            requestMovieDownload(movieId, title, selectedQuality);
        });
    }

    private void requestMovieDownload(int movieId, String title, String quality) {
        JSONObject body = new JSONObject();
        try { body.put("quality", quality); } catch (Exception ignored) {}
        showDownloadLoading("Inaandaa download ya " + quality.toUpperCase() + "...");
        request("/movies/" + movieId + "/download", "POST", body, true, data -> {
            dismissDownloadLoading();
            if (!data.optBoolean("success")) {
                String failure = data.optString("message", "Download imeshindikana.");
                String normalizedFailure = failure.toLowerCase(java.util.Locale.ROOT);
                if (normalizedFailure.contains("huna download credits")
                        || normalizedFailure.contains("nunua kifurushi kwanza")
                        || normalizedFailure.contains("no download credits")) {
                    pendingDownloadMovieId = movieId;
                    pendingDownloadMovieTitle = title;
                    getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .putInt("pending_download_movie_id", movieId)
                        .putString("pending_download_movie_title", title).apply();
                    new AlertDialog.Builder(this)
                        .setTitle("Download credits zimeisha")
                        .setMessage("Ili kupakua movie hii, chagua kifurushi na ukamilishe malipo kwanza.")
                        .setPositiveButton("Nunua Kifurushi", (d, w) -> showPackages())
                        .setNegativeButton("Ghairi", null)
                        .show();
                } else {
                    toast(failure);
                }
                return;
            }
            String url = data.optString("download_url", "");
            String filename = data.optString("filename", title + ".mp4");
            if (url.isEmpty()) {
                toast("Download link haijapatikana.");
                return;
            }
            try {
                startControlledDownload(url, filename, null, null);
                toast("Download imeanza: " + quality.toUpperCase());
            } catch (Exception e) {
                toast("Download imeshindwa: " + e.getMessage());
            }
        });
    }

    private void registerDownloadReceiver() {
        if (downloadReceiverRegistered) return;
        android.content.IntentFilter filter =
            new android.content.IntentFilter(DownloadService.ACTION_PROGRESS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(downloadReceiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(downloadReceiver, filter);
        }
        downloadReceiverRegistered = true;
    }

    private void startControlledDownload(String url, String filename, String cookie, String userAgent) {
        Intent service = new Intent(this, DownloadService.class);
        service.setAction(DownloadService.ACTION_START);
        service.putExtra(DownloadService.EXTRA_URL, url);
        service.putExtra(DownloadService.EXTRA_FILENAME, filename);
        service.putExtra(DownloadService.EXTRA_COOKIE, cookie);
        service.putExtra(DownloadService.EXTRA_USER_AGENT, userAgent);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
        else startService(service);
        dismissDownloadLoading();
        showMovieDownloadProgress(filename);
    }

    private void sendDownloadAction(String action) {
        Intent service = new Intent(this, DownloadService.class);
        service.setAction(action);
        startService(service);
    }

    private void showDownloadLoading(String message) {
        dismissDownloadLoading();
        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setPadding(24, 22, 24, 22);
        box.setBackgroundColor(PANEL);
        ProgressBar spinner = new ProgressBar(this);
        if (Build.VERSION.SDK_INT >= 21) spinner.setIndeterminateTintList(
            android.content.res.ColorStateList.valueOf(GOLD));
        box.addView(spinner, new LinearLayout.LayoutParams(42, 42));
        TextView label = text(message, 15, WHITE);
        box.addView(label);
        downloadLoadingDialog = new AlertDialog.Builder(this).setView(box)
            .setCancelable(false).create();
        downloadLoadingDialog.show();
        if (downloadLoadingDialog.getWindow() != null)
            downloadLoadingDialog.getWindow().setBackgroundDrawable(new ColorDrawable(PANEL));
    }

    private void dismissDownloadLoading() {
        if (downloadLoadingDialog != null) {
            if (downloadLoadingDialog.isShowing()) downloadLoadingDialog.dismiss();
            downloadLoadingDialog = null;
        }
    }

    private void styleDownloadDialog(AlertDialog dialog) {
        if (dialog == null) return;
        if (dialog.getWindow() != null)
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(PANEL));
        TextView titleView = dialog.findViewById(getResources().getIdentifier(
            "alertTitle", "id", "android"));
        TextView messageView = dialog.findViewById(android.R.id.message);
        if (titleView != null) titleView.setTextColor(GOLD);
        if (messageView != null) messageView.setTextColor(WHITE);
        if (dialog.getButton(AlertDialog.BUTTON_POSITIVE) != null)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(GOLD);
        if (dialog.getButton(AlertDialog.BUTTON_NEGATIVE) != null)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(CYAN);
        ListView list = dialog.getListView();
        if (list != null) {
            list.setBackgroundColor(PANEL);
            for (int i = 0; i < list.getChildCount(); i++) {
                View child = list.getChildAt(i);
                if (child instanceof TextView) ((TextView) child).setTextColor(WHITE);
            }
        }
    }

    private void tintDownloadButton(Button target, int color) {
        if (target == null) return;
        target.setTextColor(Color.WHITE);
        if (Build.VERSION.SDK_INT >= 21)
            target.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
    }

    private void showMovieDownloadProgress(String filename) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(20, 8, 20, 12);
        panel.setBackgroundColor(PANEL);
        movieDownloadStatus = text("0.0 MB / Inasubiri...", 14, WHITE);
        movieDownloadStatus.setTypeface(null, Typeface.BOLD);
        panel.addView(movieDownloadStatus);
        movieDownloadProgress = new ProgressBar(this, null,
            android.R.attr.progressBarStyleHorizontal);
        movieDownloadProgress.setMax(100);
        if (Build.VERSION.SDK_INT >= 21) {
            movieDownloadProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(CYAN));
            movieDownloadProgress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(45, 58, 79)));
        }
        panel.addView(movieDownloadProgress,
            new LinearLayout.LayoutParams(-1, 20));
        movieDownloadSpeed = text("KASI: 0 MB/s", 13, GOLD);
        movieDownloadSpeed.setTypeface(null, Typeface.BOLD);
        panel.addView(movieDownloadSpeed);

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        moviePauseButton = button("⏸ Sitisha", () -> sendDownloadAction(DownloadService.ACTION_PAUSE));
        movieResumeButton = button("▶ Endelea", () -> sendDownloadAction(DownloadService.ACTION_RESUME));
        movieCancelButton = button("✕ Ghairi", () -> sendDownloadAction(DownloadService.ACTION_CANCEL));
        tintDownloadButton(moviePauseButton, Color.rgb(32, 110, 180));
        tintDownloadButton(movieResumeButton, Color.rgb(0, 135, 105));
        tintDownloadButton(movieCancelButton, Color.rgb(180, 55, 65));
        controls.addView(moviePauseButton, new LinearLayout.LayoutParams(0, 48, 1));
        controls.addView(movieResumeButton, new LinearLayout.LayoutParams(0, 48, 1));
        controls.addView(movieCancelButton, new LinearLayout.LayoutParams(0, 48, 1));
        panel.addView(controls);

        movieDownloadDialog = new AlertDialog.Builder(this)
            .setTitle("BUJURA • Download")
            .setMessage(filename)
            .setView(panel)
            .setCancelable(false)
            .create();
        movieDownloadDialog.show();
        styleDownloadDialog(movieDownloadDialog);
    }

    private void updateDownloadProgress(Intent event) {
        if (movieDownloadDialog == null || !movieDownloadDialog.isShowing()) return;
        String state = event.getStringExtra(DownloadService.EXTRA_STATE);
        long downloaded = event.getLongExtra(DownloadService.EXTRA_DOWNLOADED, 0);
        long total = event.getLongExtra(DownloadService.EXTRA_TOTAL, -1);
        long speed = event.getLongExtra(DownloadService.EXTRA_SPEED, 0);
        String message = event.getStringExtra(DownloadService.EXTRA_MESSAGE);
        if (movieDownloadStatus != null) {
            if (total > 0) {
                int percent = (int)Math.min(100, downloaded * 100L / total);
                movieDownloadStatus.setText(formatDownloadSize(downloaded) + " / "
                    + formatDownloadSize(total) + "  •  " + percent + "%");
                if (movieDownloadProgress != null) {
                    movieDownloadProgress.setIndeterminate(false);
                    movieDownloadProgress.setProgress(percent);
                }
            } else {
                movieDownloadStatus.setText(formatDownloadSize(downloaded) + " / Inapakuliwa");
                if (movieDownloadProgress != null) movieDownloadProgress.setIndeterminate(true);
            }
        }
        if (movieDownloadSpeed != null) {
            movieDownloadSpeed.setText("Kasi: " + String.format(java.util.Locale.US,
                "%.2f MB/s", speed / 1048576d));
        }
        if ("paused".equals(state)) {
            if (moviePauseButton != null) moviePauseButton.setEnabled(false);
            if (movieResumeButton != null) movieResumeButton.setEnabled(true);
            if (movieDownloadSpeed != null) movieDownloadSpeed.setText("IMESITISHWA • " + message);
        } else if ("running".equals(state)) {
            if (moviePauseButton != null) moviePauseButton.setEnabled(true);
            if (movieResumeButton != null) movieResumeButton.setEnabled(false);
        } else if ("complete".equals(state) || "cancelled".equals(state) || "error".equals(state)) {
            if (moviePauseButton != null) moviePauseButton.setVisibility(View.GONE);
            if (movieResumeButton != null) movieResumeButton.setVisibility(View.GONE);
            if (movieCancelButton != null) {
                movieCancelButton.setText("Funga");
                movieCancelButton.setOnClickListener(v -> {
                    if (movieDownloadDialog != null) movieDownloadDialog.dismiss();
                    movieDownloadDialog = null;
                });
            }
            if (movieDownloadSpeed != null) movieDownloadSpeed.setText(message == null ? state : message);
            if ("complete".equals(state)) {
                if (movieDownloadProgress != null) movieDownloadProgress.setProgress(100);
            }
        }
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
        // Keep the package page available to both native and WebView sessions.
        if (!hasNativeOrWebSession()) {
            toast("Ingia kwanza ili kununua kifurushi.");
            return;
        }
        navigatePage("packages");
        heading("BUJURA stream+ CHECKOUT");
        TextView intro = text("CHAGUA KIFURUSHI KINACHOKUFAA", 13, GOLD);
        intro.setTypeface(null, Typeface.BOLD);
        content.addView(intro);
        message("Inapakia vifurushi vyako...");
        request("/packages", "GET", null, true, data -> {
            heading("BUJURA stream+ CHECKOUT");
            if (!data.optBoolean("success")) {
                message(data.optString("message", "Imeshindikana kupakia vifurushi."));
                content.addView(button("Jaribu tena", this::showPackages));
                return;
            }

            LinearLayout balance = new LinearLayout(this);
            balance.setOrientation(LinearLayout.VERTICAL);
            balance.setPadding(18, 16, 18, 16);
            balance.setBackgroundColor(Color.rgb(255, 193, 7));
            TextView balanceLabel = text("SALIO LA DOWNLOAD CREDITS", 12, Color.rgb(25, 25, 25));
            balanceLabel.setTypeface(null, Typeface.BOLD);
            balance.addView(balanceLabel);
            TextView balanceValue = text(String.valueOf(data.optInt("credits", 0)), 30, Color.BLACK);
            balanceValue.setTypeface(null, Typeface.BOLD);
            balance.addView(balanceValue);
            LinearLayout.LayoutParams balanceLp = new LinearLayout.LayoutParams(-1, -2);
            balanceLp.setMargins(0, 12, 0, 16);
            content.addView(balance, balanceLp);

            if (data.optBoolean("subscription_active")) {
                TextView active = text("⭐ SUBSCRIPTION ACTIVE — Watch na Download bila matangazo", 14, GOLD);
                active.setTypeface(null, Typeface.BOLD);
                content.addView(active);
            }

            TextView section = text("VIFURUSHI VINAVYOPATIKANA", 16, WHITE);
            section.setTypeface(null, Typeface.BOLD);
            content.addView(section);
            message("Bei zote ni TSh. Chagua kifurushi ili kuendelea na malipo salama.");

            JSONArray packages = data.optJSONArray("packages");
            if (packages == null || packages.length() == 0) {
                message("Hakuna vifurushi vinavyopatikana kwa sasa.");
                content.addView(button("Rudisha akaunti", this::showAccount));
                return;
            }

            for (int i = 0; i < packages.length(); i++) {
                JSONObject item = packages.optJSONObject(i);
                if (item == null) continue;
                final int packageId = item.optInt("id");
                final String packageName = item.optString("name", "Kifurushi");
                final int price = item.optInt("price");
                final int days = item.optInt("duration_days");
                final String kind = item.optString("package_type", "credits");
                final int downloads = item.optInt("download_limit");

                LinearLayout tile = new LinearLayout(this);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setPadding(16, 14, 16, 14);
                tile.setBackgroundColor(Color.rgb(23, 39, 65));

                TextView name = text(packageName.toUpperCase(), 17, WHITE);
                name.setTypeface(null, Typeface.BOLD);
                tile.addView(name);

                TextView priceView = text("TSh " + String.format(java.util.Locale.US, "%,d", price), 23, GOLD);
                priceView.setTypeface(null, Typeface.BOLD);
                tile.addView(priceView);

                String details = downloads < 0
                    ? "Downloads: Unlimited"
                    : "Downloads: " + downloads;
                tile.addView(text(details, 13, Color.LTGRAY));

                Button choose = button("CHAGUA KIFURUSHI", () ->
                    showPackagePaymentDialog(packageId, packageName, price));
                choose.setTextColor(Color.BLACK);
                choose.setTypeface(null, Typeface.BOLD);
                choose.setBackgroundTintList(android.content.res.ColorStateList.valueOf(GOLD));
                LinearLayout.LayoutParams chooseLp = new LinearLayout.LayoutParams(-1, -2);
                chooseLp.setMargins(0, 10, 0, 0);
                tile.addView(choose, chooseLp);

                LinearLayout.LayoutParams tileLp = new LinearLayout.LayoutParams(-1, -2);
                tileLp.setMargins(0, 8, 0, 8);
                content.addView(tile, tileLp);
            }

            TextView note = text("Credits hazina mwisho wa matumizi. Malipo yatahakikiwa kabla ya kifurushi kuwezeshwa.", 12, Color.LTGRAY);
            content.addView(note);
            content.addView(button("Rudi kwenye Akaunti", this::showAccount));
        });
    }

    private void showPackagePaymentDialog(int packageId, String packageName, int price) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(18, 8, 18, 8);

        TextView networkHeading = text("CHAGUA MTANDAO WA MALIPO", 14, WHITE);
        networkHeading.setTypeface(null, Typeface.BOLD);
        form.addView(networkHeading);

        final String[] networkNames = {
            "M-Pesa", "Airtel Money", "Mixx by Yas", "HaloPesa"
        };
        // Load each provider's real website brand mark; no emoji or letter badges.
        final String[] networkLogoDomains = {
            "vodacom.co.tz", "airtel.co.tz", "mixx.co.tz", "halotel.co.tz"
        };
        final int[] selectedNetwork = {0};
        final LinearLayout[] networkCards = new LinearLayout[4];

        LinearLayout firstRow = new LinearLayout(this);
        firstRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout secondRow = new LinearLayout(this);
        secondRow.setOrientation(LinearLayout.HORIZONTAL);

        for (int i = 0; i < networkNames.length; i++) {
            final int index = i;
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setPadding(8, 12, 8, 12);

            ImageView icon = new ImageView(this);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setPadding(5, 5, 5, 5);
            android.graphics.drawable.GradientDrawable logoBg =
                new android.graphics.drawable.GradientDrawable();
            logoBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            logoBg.setColor(Color.WHITE);
            icon.setBackground(logoBg);
            card.addView(icon, new LinearLayout.LayoutParams(58, 58));
            loadNetworkLogo(icon, networkLogoDomains[i]);

            TextView name = text(networkNames[i], 13, WHITE);
            name.setGravity(Gravity.CENTER);
            name.setTypeface(null, Typeface.BOLD);
            card.addView(name);

            LinearLayout.LayoutParams cardLp =
                new LinearLayout.LayoutParams(0, -2, 1);
            cardLp.setMargins(4, 5, 4, 5);
            card.setBackground(makeNetworkCardBackground(i == 0));
            card.setOnClickListener(v -> {
                selectedNetwork[0] = index;
                for (int j = 0; j < networkCards.length; j++) {
                    networkCards[j].setBackground(
                        makeNetworkCardBackground(j == selectedNetwork[0]));
                }
            });
            networkCards[i] = card;
            if (i < 2) firstRow.addView(card, cardLp);
            else secondRow.addView(card, cardLp);
        }
        form.addView(firstRow);
        form.addView(secondRow);

        EditText phone = new EditText(this);
        phone.setHint("Namba ya simu (07XXXXXXXX)");
        phone.setInputType(3);
        form.addView(phone);

        new AlertDialog.Builder(this)
            .setTitle(packageName + " • TSh " + price)
            .setMessage("Chagua logo ya mtandao, kisha weka namba ya simu.")
            .setView(form)
            .setPositiveButton("Endelea", (dialog, which) -> {
                try {
                    String phoneNumber = phone.getText().toString().trim();
                    if (phoneNumber.isEmpty()) {
                        toast("Weka namba ya simu kwanza.");
                        return;
                    }
                    pendingStakabaPackageId = packageId;
                    SharedPreferences.Editor pending = getSharedPreferences(PREF, MODE_PRIVATE).edit();
                    pending.putInt("pending_stakaba_package_id", packageId);
                    pending.putString("pending_stakaba_phone", phoneNumber);
                    pending.putString("pending_stakaba_network", networkNames[selectedNetwork[0]]);
                    pending.apply();
                    toast("Inaandaa ombi la malipo kupitia Stakaba...");
                    submitPendingStakabaCollection();
                } catch (Exception e) {
                    toast("Imeshindikana kuanzisha malipo.");
                }
            })
            .setNegativeButton("Ghairi", null)
            .show();
    }

    private void clearPendingStakabaCheckout() {
        pendingStakabaPackageId = 0;
        getSharedPreferences(PREF, MODE_PRIVATE).edit()
            .remove("pending_stakaba_package_id")
            .remove("pending_stakaba_phone")
            .remove("pending_stakaba_network")
            .apply();
    }

    private boolean isLoginRequired(JSONObject result) {
        String message = result.optString("message", "").toLowerCase(java.util.Locale.ROOT);
        return message.contains("login required")
            || message.contains("ingia kwanza")
            || message.contains("unauthorized")
            || message.contains("session expired");
    }

    private void submitPendingStakabaCollection() {
        SharedPreferences prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        int packageId = prefs.getInt("pending_stakaba_package_id", 0);
        String phoneNumber = prefs.getString("pending_stakaba_phone", "");
        String network = prefs.getString("pending_stakaba_network", "");
        if (packageId <= 0 || phoneNumber.isEmpty() || network.isEmpty()) {
            toast("Taarifa za ombi la malipo hazijakamilika. Chagua kifurushi tena.");
            return;
        }

        JSONObject body = new JSONObject();
        try {
            body.put("package_id", packageId);
            body.put("phone_number", phoneNumber);
            body.put("network", network);
        } catch (Exception error) {
            toast("Imeshindikana kuandaa ombi la malipo.");
            return;
        }

        request("/stakaba/collection", "POST", body, true, result -> {
            if (!result.optBoolean("success")) {
                if (isLoginRequired(result)) {
                    toast("Ingia kwenye akaunti ili kuanzisha malipo. Taarifa za kifurushi zimehifadhiwa.");
                    loginDialog(false);
                    return;
                }
                clearPendingStakabaCheckout();
                toast(result.optString("message", "Malipo hayajaanzishwa."));
                return;
            }

            String localReference = result.optString("reference", "");
            if (localReference.isEmpty()) {
                clearPendingStakabaCheckout();
                toast("Stakaba haikurudisha kumbukumbu ya malipo. Wasiliana na Admin kabla ya kujaribu tena.");
                return;
            }

            getSharedPreferences(PREF, MODE_PRIVATE).edit()
                .putString("pending_stakaba_reference", localReference).apply();
            clearPendingStakabaCheckout();
            updateHandler.removeCallbacks(stakabaPollRunnable);
            updateHandler.postDelayed(stakabaPollRunnable, 5000);

            String details = "TSh " + result.optInt("amount")
                + " • " + result.optString("network")
                + "\nNamba: " + result.optString("phone_number")
                + "\nStakaba Reference: " + result.optString("provider_reference")
                + "\n\nOmbi limetumwa. Angalia simu yako upokee USSD/popup, kisha weka PIN kwenye menyu rasmi ya mtandao wako. Usishiriki PIN yako na mtu yeyote.";
            new AlertDialog.Builder(this)
                .setTitle("Thibitisha Malipo")
                .setMessage(details)
                .setPositiveButton("Angalia malipo", (d, w) -> checkStakabaPayment(localReference))
                .setNegativeButton("Baadaye", (d, w) -> showPackages())
                .show();
        });
    }

    private void loadNetworkLogo(ImageView target, String domain) {
        executor.execute(() -> {
            HttpURLConnection connection = null;
            try {
                URL url = new URL("https://www.google.com/s2/favicons?domain=" +
                    java.net.URLEncoder.encode(domain, "UTF-8") + "&sz=128");
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(10000);
                connection.setRequestProperty("User-Agent", "BUJURA-Android");
                try (InputStream input = connection.getInputStream()) {
                    android.graphics.Bitmap bitmap =
                        android.graphics.BitmapFactory.decodeStream(input);
                    if (bitmap != null) {
                        runOnUiThread(() -> target.setImageBitmap(bitmap));
                    }
                }
            } catch (Exception ignored) {
                // Keep the clean logo placeholder if the provider logo cannot load.
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private android.graphics.drawable.GradientDrawable makeNetworkCardBackground(boolean selected) {
        android.graphics.drawable.GradientDrawable background =
            new android.graphics.drawable.GradientDrawable();
        background.setColor(Color.rgb(23, 39, 65));
        background.setCornerRadius(18);
        background.setStroke(selected ? 3 : 1,
            selected ? GOLD : Color.rgb(70, 88, 115));
        return background;
    }

    private void checkStakabaPayment(String reference) {
        if (reference == null || reference.trim().isEmpty() || stakabaCheckInFlight) return;
        stakabaCheckInFlight = true;
        JSONObject body = new JSONObject();
        try { body.put("reference", reference); } catch (Exception ignored) {}
        request("/stakaba/status", "POST", body, true, result -> {
            stakabaCheckInFlight = false;
            String status = result.optString("status", "pending");
            String message = result.optString("message", "Hali ya malipo haijapatikana.");
            if (result.optBoolean("success") && "verified".equalsIgnoreCase(status)) {
                updateHandler.removeCallbacks(stakabaPollRunnable);
                getSharedPreferences(PREF, MODE_PRIVATE).edit()
                    .remove("pending_stakaba_reference").apply();
                dismissDownloadLoading();
                toast("Malipo yamethibitishwa. Kifurushi kimewezeshwa.");
                if (pendingDownloadMovieId > 0) {
                    int movieId = pendingDownloadMovieId;
                    String movieTitle = pendingDownloadMovieTitle;
                    pendingDownloadMovieId = 0;
                    pendingDownloadMovieTitle = "";
                    getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .remove("pending_download_movie_id")
                        .remove("pending_download_movie_title").apply();
                    // Continue straight to the requested movie download.
                    showMovieDownloadQualities(movieId, movieTitle);
                } else {
                    showPackages();
                }
            } else {
                String normalizedMessage = message.toLowerCase(java.util.Locale.ROOT);
                if (normalizedMessage.contains("login required")
                        || normalizedMessage.contains("ingia kwanza")
                        || normalizedMessage.contains("unauthorized")) {
                    updateHandler.removeCallbacks(stakabaPollRunnable);
                    toast("Session ya akaunti imeisha. Ingia tena ili tukamilishe malipo yako.");
                    loginDialog(false);
                    return;
                }
                if ("failed".equalsIgnoreCase(status) || "rejected".equalsIgnoreCase(status)) {
                    updateHandler.removeCallbacks(stakabaPollRunnable);
                    getSharedPreferences(PREF, MODE_PRIVATE).edit()
                        .remove("pending_stakaba_reference").apply();
                    toast(message);
                    showPackages();
                    return;
                }
                // Keep checking pending transactions; never treat them as paid.
                updateHandler.removeCallbacks(stakabaPollRunnable);
                updateHandler.postDelayed(stakabaPollRunnable, 7000);
            }
        });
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
                            SharedPreferences savedPayment = getSharedPreferences(PREF, MODE_PRIVATE);
                            int pendingPackage = savedPayment.getInt("pending_stakaba_package_id", 0);
                            if (pendingPackage > 0) {
                                updateHandler.postDelayed(this::submitPendingStakabaCollection, 800);
                            } else {
                                String pendingPayment = savedPayment.getString("pending_stakaba_reference", "");
                                if (!pendingPayment.isEmpty()) {
                                    updateHandler.removeCallbacks(stakabaPollRunnable);
                                    updateHandler.postDelayed(() -> checkStakabaPayment(pendingPayment), 1200);
                                }
                            }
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
        updateHandler.removeCallbacks(stakabaPollRunnable);
        String pendingPayment = getSharedPreferences(PREF, MODE_PRIVATE)
            .getString("pending_stakaba_reference", "");
        if (!pendingPayment.isEmpty()) {
            updateHandler.postDelayed(stakabaPollRunnable, 1200);
        }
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
        updateHandler.removeCallbacks(stakabaPollRunnable);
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
            case "packages": showPackages(); break;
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
        if (downloadReceiverRegistered) {
            try { unregisterReceiver(downloadReceiver); } catch (Exception ignored) {}
            downloadReceiverRegistered = false;
        }
        dismissDownloadLoading();
        if (movieDownloadDialog != null && movieDownloadDialog.isShowing()) {
            movieDownloadDialog.dismiss();
        }
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
        executor.shutdown();
    }
}
