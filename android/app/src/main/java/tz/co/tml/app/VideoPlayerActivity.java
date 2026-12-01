package tz.co.tml.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.net.Uri;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.graphics.Color;
import android.graphics.Typeface;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.ui.PlayerView;

@UnstableApi
public class VideoPlayerActivity extends Activity {

    private static final String PREF = "bujura_native";

    private ExoPlayer player;
    private DefaultTrackSelector trackSelector;
    private PlayerView playerView;
    private TextView qualityButton;

    private String videoUrl = "";
    private boolean isHls = false;

    private final String[] qualityLabels = {
        "Auto Adaptive",
        "Data Saver (max 360p)",
        "144p",
        "240p",
        "360p",
        "480p",
        "720p",
        "1080p"
    };

    private final String[] qualityValues = {
        "AUTO",
        "DATA_SAVER",
        "144",
        "240",
        "360",
        "480",
        "720",
        "1080"
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        getWindow().addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        );

        videoUrl = getIntent().getStringExtra("video_url");

        if (videoUrl == null || videoUrl.trim().isEmpty()) {
            Toast.makeText(this, "Video URL haipatikani", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        Uri uri = Uri.parse(videoUrl);
        String path = uri.getPath();

        isHls = (path != null && path.toLowerCase().endsWith(".m3u8"))
            || videoUrl.toLowerCase().contains(".m3u8");

        buildPlayerUI();
    }

    private void buildPlayerUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        toolbar.setPadding(12, 8, 12, 8);
        toolbar.setBackgroundColor(Color.rgb(15, 35, 75));

        TextView title = new TextView(this);
        title.setText("BUJURA PLUS 2026");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        title.setTypeface(null, Typeface.BOLD);
        toolbar.addView(title, new LinearLayout.LayoutParams(
            0, -2, 1
        ));

        qualityButton = new TextView(this);
        qualityButton.setText("Quality");
        qualityButton.setTextColor(Color.WHITE);
        qualityButton.setTextSize(15);
        qualityButton.setPadding(14, 10, 14, 10);
        qualityButton.setOnClickListener(v -> showQualityMenu());
        toolbar.addView(qualityButton);

        root.addView(toolbar);

        playerView = new PlayerView(this);
        playerView.setUseController(true);
        playerView.setShowBuffering(
            PlayerView.SHOW_BUFFERING_WHEN_PLAYING
        );
        playerView.setKeepScreenOn(true);

        root.addView(playerView, new LinearLayout.LayoutParams(
            -1, 0, 1
        ));

        setContentView(root);

        updateQualityLabel();
    }

    @Override
    protected void onStart() {
        super.onStart();
        initializePlayer();
    }

    private void initializePlayer() {
        if (player != null) return;

        trackSelector = new DefaultTrackSelector(this);

        player = new ExoPlayer.Builder(this)
            .setTrackSelector(trackSelector)
            .build();

        playerView.setPlayer(player);

        MediaItem.Builder item = new MediaItem.Builder()
            .setUri(Uri.parse(videoUrl));

        if (isHls) {
            item.setMimeType(MimeTypes.APPLICATION_M3U8);
        }

        player.setMediaItem(item.build());

        applySavedQuality();

        player.prepare();
        player.play();
    }

    private void applySavedQuality() {
        if (trackSelector == null) return;

        String saved = getSharedPreferences(PREF, MODE_PRIVATE)
            .getString("video_quality", "DATA_SAVER");

        applyQuality(saved, false);
    }

    private void showQualityMenu() {
        if (!isHls) {
            new AlertDialog.Builder(this)
                .setTitle("Video Quality")
                .setMessage(
                    "Hii ni video ya MP4 yenye quality moja. " +
                    "Quality switching inahitaji HLS yenye variants."
                )
                .setPositiveButton("OK", null)
                .show();
            return;
        }

        String saved = getSharedPreferences(PREF, MODE_PRIVATE)
            .getString("video_quality", "DATA_SAVER");

        int selected = 1;

        for (int i = 0; i < qualityValues.length; i++) {
            if (qualityValues[i].equals(saved)) {
                selected = i;
                break;
            }
        }

        new AlertDialog.Builder(this)
            .setTitle("Choose Video Quality")
            .setSingleChoiceItems(
                qualityLabels,
                selected,
                (dialog, which) -> {
                    applyQuality(qualityValues[which], true);
                    dialog.dismiss();
                }
            )
            .setNegativeButton("Close", null)
            .show();
    }

    private void applyQuality(String quality, boolean save) {
        if (trackSelector == null) return;

        DefaultTrackSelector.Parameters.Builder builder =
            trackSelector.buildUponParameters();

        switch (quality) {
            case "144":
                builder.setMaxVideoSize(256, 144);
                break;

            case "240":
                builder.setMaxVideoSize(426, 240);
                break;

            case "360":
            case "DATA_SAVER":
                builder.setMaxVideoSize(640, 360);
                break;

            case "480":
                builder.setMaxVideoSize(854, 480);
                break;

            case "720":
                builder.setMaxVideoSize(1280, 720);
                break;

            case "1080":
                builder.setMaxVideoSize(1920, 1080);
                break;

            case "AUTO":
            default:
                builder.clearVideoSizeConstraints();
                break;
        }

        trackSelector.setParameters(builder.build());

        if (save) {
            getSharedPreferences(PREF, MODE_PRIVATE)
                .edit()
                .putString("video_quality", quality)
                .apply();
        }

        updateQualityLabel();

        if (player != null) {
            player.setPlayWhenReady(true);
        }
    }

    private void updateQualityLabel() {
        if (qualityButton == null) return;

        String saved = getSharedPreferences(PREF, MODE_PRIVATE)
            .getString("video_quality", "DATA_SAVER");

        String label = "Data Saver";

        for (int i = 0; i < qualityValues.length; i++) {
            if (qualityValues[i].equals(saved)) {
                label = qualityLabels[i];
                break;
            }
        }

        qualityButton.setText(label);
    }

    private void releasePlayer() {
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
            trackSelector = null;
        }
    }

    @Override
    protected void onStop() {
        releasePlayer();
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        releasePlayer();
        super.onBackPressed();
    }
}
