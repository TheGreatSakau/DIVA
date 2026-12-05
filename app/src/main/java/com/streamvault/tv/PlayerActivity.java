package com.streamvault.tv;

import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import com.bumptech.glide.Glide;

import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.TimeBar;

import com.streamvault.tv.models.Movie;
import com.streamvault.tv.storage.MovieDatabaseHelper;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends AppCompatActivity {

    private ExoPlayer player;
    private PlayerView playerView;
    private Movie movie;
    private MovieDatabaseHelper dbHelper;
    private long startPositionMs = 0;
    private boolean isEpisode = false;
    private long episodeId = 0;
    private boolean initialSeekDone = false;
    private boolean playerReleasedInStop = false;
    private boolean disableMatroskaCuesSeek = false;
    private final java.util.Set<String> failedCodecNames = new java.util.HashSet<>();
    private int decoderRetryCount = 0;
    private static final int MAX_DECODER_RETRIES = 3;
    private final Runnable decoderRetryRunnable = () -> {
        if (!isFinishing() && !isDestroyed()) {
            releasePlayer(false);
            initPlayer();
        }
    };

    private TextView txtEndTime;
    private TextView txtPosition;
    private DefaultTimeBar timeBar;
    private TextView seekFeedbackToast;
    private View seekPreviewCard;
    private ImageView imgSeekPreview;
    private TextView txtSeekPreviewTime;
    private com.streamvault.tv.player.SeekThumbnailManager.SeekPreviewLoader seekPreviewLoader;
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("h:mm a", Locale.getDefault());
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable hideSeekPreviewRunnable = this::hideSeekPreview;

    // Smooth 60 FPS VSync 4-Gear Hold-Duration Scrubbing (150ms virtual tick = 6.67 ticks/sec)
    // - Quick tap (< 0.35s): ±10s crisp jump
    // - Gear 1 (0.35s – 1.5s, Scene Scan):   10s / tick (~66.7s video / real sec)
    // - Gear 2 (1.5s  – 3.5s, Act Scan):     30s / tick (~3.33m video / real sec)
    // - Gear 3 (3.5s  – 6.0s, Chapter Scan): 60s / tick (~6.67m video / real sec)
    // - Gear 4 (6.0s+,        Movie Warp):   1.5% of duration / tick (2m–5m / tick on movies)
    private static final long HOLD_SCRUB_THRESHOLD_MS = 350L;
    private static final double SCRUB_TICK_INTERVAL_SEC = 0.150; // 150ms per tick (~6.67 ticks/sec)

    private boolean isDpadScrubbing = false;
    private boolean isTouchScrubbing = false;
    private boolean touchScrubWasPlaying = false;
    private boolean isHoldingScrubKey = false;
    private long scrubTargetMs = 0;
    private long holdKeyDownWallMs = 0;
    private int activeScrubTier = 1; // 1..4 (Gear 1..Gear 4)
    private long scrubStartWallMs = 0;
    private long lastFrameWallMs = 0;
    private int scrubDirection = 0;
    private boolean scrubWasPlaying = false;
    private static final SeekParameters FAST_SEEK_PARAMS = new SeekParameters(1_000_000L, 1_000_000L);

    // Container-level MKV metadata probed in <3ms (FlagOriginal + exact audio track channels)
    private volatile com.streamvault.tv.player.MkvTrackProbe.ProbeResult mkvProbeResult = null;

    // Tap (10s skip) vs Hold (60 FPS progressive scrub) — works both when hidden and on seek bar
    private int pendingDpadDir = 0;
    private boolean pendingDpadFromSeekBar = false;
    private boolean pendingDpadConvertedToHold = false;
    private int consumedWakeKeyCode = 0;
    private boolean consumedBackKey = false;

    private final Runnable enterHoldScrubRunnable = () -> {
        if (pendingDpadDir != 0 && !pendingDpadConvertedToHold) {
            pendingDpadConvertedToHold = true;
            if (playerView != null) {
                playerView.setControllerShowTimeoutMs(0);
                playerView.showController();
            }
            if (timeBar != null) {
                timeBar.requestFocus();
                timeBar.post(() -> timeBar.requestFocus());
            }
            startProgressiveDpadScrub(pendingDpadDir, false);
        }
    };

    private final android.view.Choreographer.FrameCallback scrubFrameCallback = new android.view.Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!isDpadScrubbing || player == null || timeBar == null) return;

            long now = android.os.SystemClock.elapsedRealtime();
            long duration = player.getDuration();
            if (duration <= 0 || duration == C.TIME_UNSET) {
                commitDpadScrub();
                return;
            }

            if (isHoldingScrubKey) {
                long heldMs = Math.max(HOLD_SCRUB_THRESHOLD_MS, now - scrubStartWallMs);
                long dtMs = Math.min(50, Math.max(1, now - lastFrameWallMs));

                int gear;
                double tickAdvanceMs;
                if (heldMs < 1_500L) {
                    // Gear 1 (0.35s – 1.5s — Scene Scan): 10s per 150ms tick (~66.7s video/sec)
                    gear = 1;
                    tickAdvanceMs = 10_000.0;
                } else if (heldMs < 3_500L) {
                    // Gear 2 (1.5s – 3.5s — Act Scan): 30s per 150ms tick (~3.33m video/sec)
                    gear = 2;
                    tickAdvanceMs = 30_000.0;
                } else if (heldMs < 6_000L) {
                    // Gear 3 (3.5s – 6.0s — Chapter Scan): 60s per 150ms tick (~6.67m video/sec)
                    gear = 3;
                    tickAdvanceMs = 60_000.0;
                } else {
                    // Gear 4 (6.0s+ — Movie Warp): 1.5% of total duration per tick (2m–5m/tick on movies)
                    gear = 4;
                    double pctTick = duration * 0.015;
                    if (duration >= 75L * 60_000L) {
                        tickAdvanceMs = Math.max(120_000.0, Math.min(300_000.0, pctTick));
                    } else {
                        tickAdvanceMs = Math.max(90_000.0, Math.min(300_000.0, pctTick));
                    }
                }
                activeScrubTier = gear;

                // Keep very short videos (< 5 min) smooth & controllable while preserving exact gears for all movies/episodes
                if (duration < 5L * 60_000L) {
                    double shortScale = Math.max(0.03, duration / (5.0 * 60_000.0));
                    tickAdvanceMs *= shortScale;
                }

                double speedMsPerSec = tickAdvanceMs / SCRUB_TICK_INTERVAL_SEC;
                long delta = Math.round(scrubDirection * speedMsPerSec * (dtMs / 1000.0));
                if (delta == 0) delta = scrubDirection * 150L;
                scrubTargetMs = Math.max(0, Math.min(duration, scrubTargetMs + delta));
            }
            lastFrameWallMs = now;

            timeBar.setPosition(scrubTargetMs);
            if (txtPosition != null) {
                txtPosition.setText(formatTime(scrubTargetMs));
            }
            updateEndTime(scrubTargetMs);
            updateSeekPreview(scrubTargetMs, duration, false);

            if (isDpadScrubbing) {
                android.view.Choreographer.getInstance().postFrameCallback(this);
            }
        }
    };

    private final Runnable hideToastRunnable = () -> {
        if (seekFeedbackToast != null) {
            seekFeedbackToast.animate().alpha(0f).setDuration(250).withEndAction(() -> {
                seekFeedbackToast.setVisibility(View.GONE);
                seekFeedbackToast.setAlpha(1f);
            }).start();
        }
    };

    private final Runnable timeTickerRunnable = new Runnable() {
        @Override
        public void run() {
            if (player != null && !isDpadScrubbing) {
                updateEndTime(player.getCurrentPosition());
            }
            uiHandler.postDelayed(this, 1000);
        }
    };

    private final Runnable periodicSaveRunnable = new Runnable() {
        @Override
        public void run() {
            if (player != null && player.isPlaying()) {
                saveProgress(player.getCurrentPosition());
            }
            uiHandler.postDelayed(this, 5000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);

        movie = (Movie) getIntent().getSerializableExtra("movie");
        startPositionMs = getIntent().getLongExtra("start_position", 0);
        isEpisode = getIntent().getBooleanExtra("is_episode", false);
        episodeId = getIntent().getLongExtra("episode_id", 0);
        dbHelper = MovieDatabaseHelper.getInstance(this);

        seekFeedbackToast = findViewById(R.id.seekFeedbackToast);

        if (movie == null || ((movie.getStreamUrl() == null || movie.getStreamUrl().isEmpty()) && (movie.getFilePath() == null || movie.getFilePath().isEmpty()))) {
            Toast.makeText(this, "Invalid video stream URL", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        initPlayer();
    }

    private void initPlayer() {
        uiHandler.removeCallbacks(decoderRetryRunnable);
        com.streamvault.tv.player.SeekThumbnailManager.setPlaybackActive(true);
        // Free Home/Details Glide bitmap cache to maximize RAM/ION headroom on 1.9 GB Sony TVs
        try {
            Glide.get(this).clearMemory();
        } catch (Throwable ignored) {}

        playerView = findViewById(R.id.playerView);

        ImageView imgMovieLogo = playerView.findViewById(R.id.playerMovieLogo);
        TextView txtMovieTitle = playerView.findViewById(R.id.playerMovieTitle);
        if (txtMovieTitle != null) {
            txtMovieTitle.setText(movie.getTitle());
        }
        String logoUrl = movie.getLogoUrl();
        if (imgMovieLogo != null && logoUrl != null && !logoUrl.isEmpty() && !isFinishing() && !isDestroyed()) {
            if (txtMovieTitle != null) txtMovieTitle.setVisibility(View.GONE);
            imgMovieLogo.setVisibility(View.VISIBLE);
            Glide.with(this)
                    .load(logoUrl)
                    .override(480, 112)
                    .fitCenter()
                    .listener(new com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>() {
                        @Override
                        public boolean onLoadFailed(com.bumptech.glide.load.engine.GlideException e, Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, boolean isFirstResource) {
                            imgMovieLogo.setVisibility(View.GONE);
                            if (txtMovieTitle != null) txtMovieTitle.setVisibility(View.VISIBLE);
                            return false;
                        }

                        @Override
                        public boolean onResourceReady(android.graphics.drawable.Drawable resource, Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, com.bumptech.glide.load.DataSource dataSource, boolean isFirstResource) {
                            imgMovieLogo.setVisibility(View.VISIBLE);
                            if (txtMovieTitle != null) txtMovieTitle.setVisibility(View.GONE);
                            return false;
                        }
                    })
                    .into(imgMovieLogo);
        } else {
            if (imgMovieLogo != null) imgMovieLogo.setVisibility(View.GONE);
            if (txtMovieTitle != null) txtMovieTitle.setVisibility(View.VISIBLE);
        }

        txtEndTime = playerView.findViewById(R.id.playerEndTime);

        String url = movie.getStreamUrl();
        if (url == null || url.isEmpty()) {
            url = movie.getFilePath();
        }

        // Active Mount Path Resolver: Check if local file is missing or on remounted volume
        if (url != null && !url.startsWith("http://") && !url.startsWith("https://") && !url.startsWith("content://")) {
            String checkPath = url.startsWith("file://") ? url.substring(7) : url;
            java.io.File target = new java.io.File(checkPath);
            if (!target.exists() || !target.canRead()) {
                android.util.Log.w("PlayerActivity", "Local video not accessible at: " + checkPath + ". Resolving active storage drive...");
                String resolved = resolveValidVideoPath(this, checkPath, movie.getOriginalFileName());
                if (resolved != null) {
                    if (resolved.startsWith("http://") || resolved.startsWith("https://") || new java.io.File(resolved).canRead()) {
                        android.util.Log.i("PlayerActivity", "Resolved active video path: " + resolved);
                        url = resolved;
                        movie.setStreamUrl(url);
                        movie.setFilePath(url);
                        final String fixedUrl = url;
                        new Thread(() -> dbHelper.updateMovieStreamUrl(movie.getId(), fixedUrl, fixedUrl)).start();
                    }
                }
            }
        }

        androidx.media3.exoplayer.DefaultRenderersFactory renderersFactory =
                new androidx.media3.exoplayer.DefaultRenderersFactory(this)
                        .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                        .setEnableDecoderFallback(true)
                        .setMediaCodecSelector((mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
                            List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> list =
                                    androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT
                                            .getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
                            if (failedCodecNames.isEmpty() || list == null || list.size() <= 1) {
                                return list;
                            }
                            List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> filtered = new ArrayList<>();
                            for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo info : list) {
                                if (info != null && !failedCodecNames.contains(info.name)) {
                                    filtered.add(info);
                                }
                            }
                            return filtered.isEmpty() ? list : filtered;
                        });

        // 256 KB buffered local file reader eliminates 2M+ unbuffered 1-byte JNI syscalls on large 4K MKV Cues
        androidx.media3.datasource.DataSource.Factory dataSourceFactory =
                new com.streamvault.tv.player.BufferedFileDataSource.HybridFactory(this);

        // Avoid up-front transcoding of 40+ embedded subtitle tracks in MKV; decode selected track on demand.
        // Skip Matroska Cues seek on partial downloads (.fdmdownload/.crdownload/.part) or when Cues at EOF are zeroed/corrupt.
        String lowerProbeUrl = url != null ? url.toLowerCase(Locale.ROOT) : "";
        boolean isPartialDownloadFile = lowerProbeUrl.endsWith(".fdmdownload")
                || lowerProbeUrl.endsWith(".crdownload")
                || lowerProbeUrl.endsWith(".part");
        androidx.media3.extractor.DefaultExtractorsFactory extractorsFactory =
                new androidx.media3.extractor.DefaultExtractorsFactory()
                        .experimentalSetTextTrackTranscodingEnabled(false);
        if (disableMatroskaCuesSeek || isPartialDownloadFile) {
            extractorsFactory.setMatroskaExtractorFlags(
                    androidx.media3.extractor.mkv.MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES);
        }

        androidx.media3.exoplayer.source.DefaultMediaSourceFactory mediaSourceFactory =
                new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory);

        // TV-friendly local HDD buffer (12s / 32 MB cap instead of 50s default — fast start & low RAM on 1.9 GB TV)
        androidx.media3.exoplayer.DefaultLoadControl loadControl =
                new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                        .setBufferDurationsMs(2500, 12000, 1000, 2000)
                        .setTargetBufferBytes(32 * 1024 * 1024)
                        .setPrioritizeTimeOverSizeThresholds(false)
                        .build();

        androidx.media3.common.AudioAttributes exoAudioAttributes =
                new androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build();

        player = new ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                .setAudioAttributes(exoAudioAttributes, /* handleAudioFocus= */ true)
                .setSeekBackIncrementMs(10000)
                .setSeekForwardIncrementMs(10000)
                .build();

        // Fast, responsive seeking (snaps cleanly to nearby keyframes to avoid decode stalls on ±10s jumps)
        player.setSeekParameters(new SeekParameters(1_000_000L, 1_000_000L));

        // Keep controls completely hidden on launch — only appear when the user interacts!
        // Disable Media3's built-in multi-stage bar animator (which expects default exo_bottom_bar IDs
        // and otherwise gets stuck in UX_STATE_ONLY_PROGRESS_VISIBLE / ANIMATING_SHOW on custom layouts)
        playerView.setControllerAnimationEnabled(false);
        playerView.setControllerAutoShow(false);
        playerView.setControllerShowTimeoutMs(5000);
        playerView.setPlayer(player);
        playerView.hideController();
        playerView.post(() -> playerView.hideController());

        android.net.Uri uri;
        if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("content://") || url.startsWith("file://")) {
            uri = android.net.Uri.parse(url);
        } else {
            uri = android.net.Uri.fromFile(new java.io.File(url));
        }

        MediaItem.Builder mib = new MediaItem.Builder().setUri(uri);
        String lowerUrl = url.toLowerCase();
        if (lowerUrl.contains(".mkv.fdmdownload") || lowerUrl.contains(".mkv.crdownload") || lowerUrl.contains(".mkv.part") || lowerUrl.contains(".mkv")) {
            mib.setMimeType("video/x-matroska");
        } else if (lowerUrl.contains(".mp4.fdmdownload") || lowerUrl.contains(".mp4.crdownload") || lowerUrl.contains(".mp4.part") || lowerUrl.contains(".mp4")) {
            mib.setMimeType("video/mp4");
        } else if (lowerUrl.contains(".webm")) {
            mib.setMimeType("video/webm");
        }
        MediaItem mediaItem = mib.build();
        player.setMediaItem(mediaItem);

        // Set initial resume position
        if (startPositionMs > 0) {
            player.seekTo(startPositionMs);
        }

        player.prepare();
        player.play();

        // 10-Second Rewind Liquid Glass orb
        View btnRew = playerView.findViewById(androidx.media3.ui.R.id.exo_rew);
        if (btnRew != null) {
            btnRew.setOnClickListener(v -> seekDelta(-10000, "-10s"));
            applyLiquidGlassFocusEffect(btnRew);
        }

        // Play / Pause Liquid Glass centerpiece orb (clean vector icon without circle outline)
        ImageButton btnPlayPause = playerView.findViewById(R.id.btnPlayPause);
        if (btnPlayPause != null) {
            btnPlayPause.setOnClickListener(v -> togglePlayPause());
            applyLiquidGlassFocusEffect(btnPlayPause);
        }

        // 10-Second Fast-Forward Liquid Glass orb
        View btnFfwd = playerView.findViewById(androidx.media3.ui.R.id.exo_ffwd);
        if (btnFfwd != null) {
            btnFfwd.setOnClickListener(v -> seekDelta(10000, "+10s"));
            applyLiquidGlassFocusEffect(btnFfwd);
        }

        // Combined Audio & Subtitles pill button (top-right, pops on D-pad focus)
        Button btnAudioSubtitles = playerView.findViewById(R.id.btnAudioSubtitles);
        if (btnAudioSubtitles != null) {
            btnAudioSubtitles.setOnClickListener(v -> showAudioSubtitlesSheet());
            btnAudioSubtitles.setAlpha(btnAudioSubtitles.hasFocus() ? 1.0f : 0.85f);
            btnAudioSubtitles.setOnFocusChangeListener((v, hasFocus) -> v.animate()
                    .scaleX(hasFocus ? 1.12f : 1.0f)
                    .scaleY(hasFocus ? 1.12f : 1.0f)
                    .translationZ(hasFocus ? 16f : 0f)
                    .alpha(hasFocus ? 1.0f : 0.85f)
                    .setDuration(140)
                    .setInterpolator(hasFocus
                            ? new android.view.animation.OvershootInterpolator(1.3f)
                            : new android.view.animation.DecelerateInterpolator())
                    .start());
        }

        // Initialize Seek-Preview Thumbnail Card & local movie-folder thumbnail loader
        seekPreviewCard = playerView.findViewById(R.id.seekPreviewCard);
        imgSeekPreview = playerView.findViewById(R.id.imgSeekPreview);
        txtSeekPreviewTime = playerView.findViewById(R.id.txtSeekPreviewTime);
        if (seekPreviewLoader != null) {
            seekPreviewLoader.release();
            seekPreviewLoader = null;
        }
        seekPreviewLoader = new com.streamvault.tv.player.SeekThumbnailManager.SeekPreviewLoader(this, url, isEpisode);

        // Probe MKV container FlagOriginal + verify true original language in background (<5ms local / fast TMDB check)
        final String probeUrl = url;
        new Thread(() -> {
            com.streamvault.tv.player.MkvTrackProbe.ProbeResult pr =
                    com.streamvault.tv.player.MkvTrackProbe.probeLocalMkv(probeUrl);
            mkvProbeResult = pr;
            if (pr != null && pr.originalLanguageCode != null && movie != null) {
                String mkvOrigLang = resolveLanguageName(pr.originalLanguageCode);
                if (!"Unknown".equalsIgnoreCase(mkvOrigLang) && !mkvOrigLang.equalsIgnoreCase(movie.getRawLanguage())) {
                    movie.setLanguage(mkvOrigLang);
                    if (!isEpisode && movie.getId() > 0) {
                        dbHelper.updateMovieLanguage(movie.getId(), mkvOrigLang);
                    }
                }
            } else if (movie != null && !isEpisode) {
                // If no v3 metadata.json yet, verify true original language from TMDB (fixes stale DB language like Dhoomakethu)
                java.io.File folder = com.streamvault.tv.storage.LocalMetadataManager.getMovieFolderForMovie(movie);
                if (folder == null || !com.streamvault.tv.storage.LocalMetadataManager.hasCompleteLocalMetadataPack(PlayerActivity.this, folder)) {
                    String liveOrigLang = com.streamvault.tv.tmdb.TmdbScraper.fetchOriginalLanguageForMovie(movie);
                    if (liveOrigLang != null && !liveOrigLang.isEmpty() && !liveOrigLang.equalsIgnoreCase(movie.getRawLanguage())) {
                        movie.setLanguage(liveOrigLang);
                        if (movie.getId() > 0) {
                            dbHelper.updateMovieLanguage(movie.getId(), liveOrigLang);
                        }
                    }
                }
            }
        }).start();

        // Smooth 60 FPS Progressive Scrubbing Timeline (No center popup, zero mid-scrub stutter)
        // D-pad tap (±10s), hold (60 FPS progressive scrub), and OK (play/pause) are handled in dispatchKeyEvent
        txtPosition = playerView.findViewById(androidx.media3.ui.R.id.exo_position);
        timeBar = playerView.findViewById(androidx.media3.ui.R.id.exo_progress);
        if (timeBar != null) {
            timeBar.setKeyTimeIncrement(10000);

            // Silky Smooth Mouse / Touch Drag & Drop (zero mid-drag stutter, live seek preview)
            timeBar.addListener(new TimeBar.OnScrubListener() {
                @Override
                public void onScrubStart(TimeBar tb, long position) {
                    if (player != null) {
                        isTouchScrubbing = true;
                        touchScrubWasPlaying = player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
                        player.pause();
                        updatePlayPauseIcon();
                        updateSeekPreview(position, player.getDuration(), false);
                    }
                }

                @Override
                public void onScrubMove(TimeBar tb, long position) {
                    if (txtPosition != null) {
                        txtPosition.setText(formatTime(position));
                    }
                    updateEndTime(position);
                    if (player != null) {
                        updateSeekPreview(position, player.getDuration(), false);
                    }
                }

                @Override
                public void onScrubStop(TimeBar tb, long position, boolean canceled) {
                    isTouchScrubbing = false;
                    hideSeekPreview();
                    if (player != null) {
                        player.setSeekParameters(FAST_SEEK_PARAMS);
                        if (!canceled) {
                            player.seekTo(position);
                        }
                        if (touchScrubWasPlaying) {
                            player.play();
                        }
                        updateEndTime(canceled ? player.getCurrentPosition() : position);
                        updatePlayPauseIcon();
                    }
                }
            });
        }

        // Always focus the seek bar whenever the controls appear (supports ±10s tap, hold scrub, and OK play/pause)
        playerView.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> {
            if (visibility == View.VISIBLE && timeBar != null) {
                timeBar.requestFocus();
                timeBar.post(() -> timeBar.requestFocus());
            } else if (visibility != View.VISIBLE) {
                hideSeekPreview();
            }
        });

        player.addListener(new Player.Listener() {
            @Override
            public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                updatePlayPauseIcon();
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                // Intentionally reflect playWhenReady (not transient buffering during ±10s seeks)
                updatePlayPauseIcon();
            }

            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_READY) {
                    decoderRetryCount = 0;
                    // Double-check resume positioning once decoder timeline is ready
                    if (!initialSeekDone && startPositionMs > 3000) {
                        player.seekTo(startPositionMs);
                        initialSeekDone = true;
                    }
                    updateEndTime(player.getCurrentPosition());
                } else if (playbackState == Player.STATE_ENDED) {
                    saveProgress(0); // Finished watching: reset saved progress
                }
                updatePlayPauseIcon();
            }

            @Override
            public void onPlayerError(androidx.media3.common.PlaybackException error) {
                android.util.Log.e("PlayerActivity", "ExoPlayer Error (" + error.getErrorCodeName() + "): " + error.getMessage(), error);

                // Detect broken/zeroed Matroska Cues at EOF (common in incomplete downloads/interrupted USB copies)
                boolean isMatroskaVarintOrCueError = false;
                for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                    String msg = cause.getMessage();
                    if (msg != null && (msg.contains("No valid varint length mask found")
                            || msg.contains("Invalid element")
                            || msg.contains("Matroska"))) {
                        isMatroskaVarintOrCueError = true;
                        break;
                    }
                    StackTraceElement[] st = cause.getStackTrace();
                    if (st != null) {
                        for (int i = 0; i < Math.min(st.length, 6); i++) {
                            String cls = st[i].getClassName();
                            if (cls != null && cls.contains("extractor.mkv.")) {
                                isMatroskaVarintOrCueError = true;
                                break;
                            }
                        }
                    }
                    if (isMatroskaVarintOrCueError) break;
                }

                if (isMatroskaVarintOrCueError && !isFinishing() && !isDestroyed()) {
                    if (!disableMatroskaCuesSeek) {
                        disableMatroskaCuesSeek = true;
                        startPositionMs = 0;
                        initialSeekDone = false;
                        android.util.Log.w("PlayerActivity", "Damaged/incomplete MKV Cues detected — retrying with FLAG_DISABLE_SEEK_FOR_CUES");
                        Toast.makeText(PlayerActivity.this, "Incomplete MKV index — playing available video", Toast.LENGTH_SHORT).show();
                        uiHandler.removeCallbacks(decoderRetryRunnable);
                        uiHandler.post(decoderRetryRunnable);
                        return;
                    } else {
                        Toast.makeText(PlayerActivity.this, "Reached end of playable data — file is incomplete on HDD", Toast.LENGTH_LONG).show();
                        return;
                    }
                }

                // Extract failing decoder name (e.g. c2.goldfish.hevc.decoder failing on 10-bit HEVC Main 10)
                // so retry automatically falls back to the next capable decoder (e.g. c2.android.hevc.decoder).
                String failedCodec = null;
                for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                    if (cause instanceof androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException) {
                        androidx.media3.exoplayer.mediacodec.MediaCodecInfo ci =
                                ((androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException) cause).codecInfo;
                        if (ci != null && ci.name != null && !ci.name.isEmpty()) {
                            failedCodec = ci.name;
                            break;
                        }
                    }
                    if (cause instanceof androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException) {
                        androidx.media3.exoplayer.mediacodec.MediaCodecInfo ci =
                                ((androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException) cause).codecInfo;
                        if (ci != null && ci.name != null && !ci.name.isEmpty()) {
                            failedCodec = ci.name;
                            break;
                        }
                    }
                }
                boolean blacklistedNewCodec = false;
                if (failedCodec != null && !failedCodec.startsWith("OMX.MTK.") && failedCodecNames.add(failedCodec)) {
                    blacklistedNewCodec = true;
                    android.util.Log.w("PlayerActivity", "Blacklisting incompatible decoder '" + failedCodec + "' and falling back to next decoder...");
                }

                boolean isDecoderInitError = blacklistedNewCodec
                        || error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                        || error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED
                        || (error.getCause() != null && error.getCause().getClass().getSimpleName().contains("DecoderInitializationException"));
                if (isDecoderInitError && decoderRetryCount < MAX_DECODER_RETRIES && !isFinishing() && !isDestroyed()) {
                    decoderRetryCount++;
                    long delayMs = blacklistedNewCodec ? 50L : 700L;
                    android.util.Log.w("PlayerActivity", "Decoder error — retrying playback (" + decoderRetryCount + "/" + MAX_DECODER_RETRIES + ") in " + delayMs + "ms...");
                    try { Glide.get(PlayerActivity.this).clearMemory(); } catch (Throwable ignored) {}
                    uiHandler.removeCallbacks(decoderRetryRunnable);
                    uiHandler.postDelayed(decoderRetryRunnable, delayMs);
                    return;
                }
                Toast.makeText(PlayerActivity.this, "Playback Error: " + error.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        updatePlayPauseIcon();
    }

    private void applyLiquidGlassFocusEffect(View view) {
        view.setAlpha(view.hasFocus() ? 1.0f : 0.72f);
        view.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                v.animate()
                        .scaleX(1.25f)
                        .scaleY(1.25f)
                        .alpha(1.0f)
                        .setDuration(150)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(1.5f))
                        .start();
            } else {
                v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .alpha(0.72f)
                        .setDuration(130)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator())
                        .start();
            }
        });
    }

    private void startProgressiveDpadScrub(int dir, boolean includeInitialNudge) {
        if (player == null) return;
        long duration = player.getDuration();
        if (duration <= 0 || duration == C.TIME_UNSET) return;

        long now = android.os.SystemClock.elapsedRealtime();
        if (!isDpadScrubbing) {
            isDpadScrubbing = true;
            scrubWasPlaying = player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
            player.pause();
            scrubTargetMs = player.getCurrentPosition();
            updatePlayPauseIcon();
        }

        if (includeInitialNudge) {
            // Crisp 10s tap step when tapping directly on the seek bar
            scrubTargetMs = Math.max(0, Math.min(duration, scrubTargetMs + (dir * 10000L)));
        }

        // Preserve original key-down time so Gear 1 (0.35s–1.5s), Gear 2 (1.5s–3.5s), Gear 3 (3.5s–6s), Gear 4 (6s+) align cleanly
        scrubStartWallMs = (holdKeyDownWallMs > 0 && (now - holdKeyDownWallMs) <= 2000L)
                ? holdKeyDownWallMs
                : (now - HOLD_SCRUB_THRESHOLD_MS);
        activeScrubTier = 1;
        isHoldingScrubKey = true;
        scrubDirection = dir;
        lastFrameWallMs = now;

        if (timeBar != null) {
            timeBar.setPosition(scrubTargetMs);
        }
        if (txtPosition != null) {
            txtPosition.setText(formatTime(scrubTargetMs));
        }
        updateEndTime(scrubTargetMs);
        if (playerView != null) {
            playerView.setControllerShowTimeoutMs(0);
            playerView.showController();
        }
        updateSeekPreview(scrubTargetMs, duration, false);

        android.view.Choreographer.getInstance().removeFrameCallback(scrubFrameCallback);
        android.view.Choreographer.getInstance().postFrameCallback(scrubFrameCallback);
    }

    private boolean isControlsVisible() {
        if (playerView == null) return false;
        View bottom = playerView.findViewById(R.id.playerBottomControls);
        return (bottom != null && bottom.isShown()) || playerView.isControllerFullyVisible();
    }

    private void updatePlayPauseIcon() {
        ImageButton btnPlayPause = playerView != null ? playerView.findViewById(R.id.btnPlayPause) : null;
        if (btnPlayPause == null || player == null) return;
        boolean showAsPlaying;
        if (isDpadScrubbing) {
            showAsPlaying = scrubWasPlaying;
        } else if (isTouchScrubbing) {
            showAsPlaying = touchScrubWasPlaying;
        } else {
            showAsPlaying = player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
        }
        btnPlayPause.setImageResource(showAsPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
    }

    private void togglePlayPause() {
        if (player == null) return;
        boolean currentlyPlayingIntent = player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
        if (currentlyPlayingIntent) {
            player.pause();
        } else {
            if (player.getPlaybackState() == Player.STATE_ENDED) {
                player.seekTo(0);
            }
            player.play();
        }
        updatePlayPauseIcon();
        if (isControlsVisible()) {
            playerView.showController();
        }
    }

    private void commitDpadScrub() {
        uiHandler.removeCallbacks(enterHoldScrubRunnable);
        pendingDpadDir = 0;
        pendingDpadFromSeekBar = false;
        pendingDpadConvertedToHold = false;
        isHoldingScrubKey = false;
        android.view.Choreographer.getInstance().removeFrameCallback(scrubFrameCallback);
        hideSeekPreview();
        if (!isDpadScrubbing) return;
        isDpadScrubbing = false;
        if (playerView != null) {
            playerView.setControllerShowTimeoutMs(5000);
            playerView.showController();
        }
        if (player != null) {
            player.setSeekParameters(FAST_SEEK_PARAMS);
            player.seekTo(scrubTargetMs);
            if (scrubWasPlaying) {
                player.play();
            }
            updateEndTime(scrubTargetMs);
            updatePlayPauseIcon();
        }
    }

    private void seekDelta(long deltaMs, String label) {
        seekDeltaInternal(deltaMs, label, true);
    }

    private void seekDeltaSilent(long deltaMs, String label) {
        seekDeltaInternal(deltaMs, label, false);
    }

    private void seekDeltaInternal(long deltaMs, String label, boolean keepControllerVisible) {
        if (player == null) return;
        long current = player.getCurrentPosition();
        long duration = player.getDuration();
        long target = Math.max(0, current + deltaMs);
        if (duration > 0 && duration != C.TIME_UNSET) {
            target = Math.min(duration, target);
        }
        player.setSeekParameters(FAST_SEEK_PARAMS);
        player.seekTo(target);
        if (timeBar != null) {
            timeBar.setPosition(target);
        }
        if (txtPosition != null) {
            txtPosition.setText(formatTime(target));
        }
        updateEndTime(target);
        if (keepControllerVisible && playerView != null) {
            playerView.showController();
            if (duration > 0 && duration != C.TIME_UNSET) {
                updateSeekPreview(target, duration, true);
            }
        }
    }

    private void updateSeekPreview(long positionMs, long durationMs, boolean autoHideAfterDelay) {
        if (seekPreviewCard == null || seekPreviewLoader == null || !seekPreviewLoader.isAvailable()) return;
        if (durationMs <= 0 || durationMs == C.TIME_UNSET) return;

        uiHandler.removeCallbacks(hideSeekPreviewRunnable);
        boolean hasThumbs = seekPreviewLoader.hasPreGeneratedThumbs();
        // If no pre-generated seek_thumbs exist yet, resize preview card cleanly to a compact time+gear pill
        // instead of an empty black 184x104 box (and never invoke MediaMetadataRetriever during playback!).
        float density = getResources().getDisplayMetrics().density;
        android.view.ViewGroup.LayoutParams lp = seekPreviewCard.getLayoutParams();
        int desiredW = Math.round((hasThumbs ? 184f : 112f) * density);
        int desiredH = Math.round((hasThumbs ? 104f : 32f) * density);
        if (lp != null && (lp.width != desiredW || lp.height != desiredH)) {
            lp.width = desiredW;
            lp.height = desiredH;
            seekPreviewCard.setLayoutParams(lp);
        }
        if (imgSeekPreview != null) {
            imgSeekPreview.setVisibility(hasThumbs ? View.VISIBLE : View.GONE);
        }
        if (txtSeekPreviewTime != null) {
            String timeStr = formatTime(positionMs);
            if (isDpadScrubbing && isHoldingScrubKey) {
                txtSeekPreviewTime.setText(timeStr + "  •  " + activeScrubTier + "x");
            } else {
                txtSeekPreviewTime.setText(timeStr);
            }
            if (txtSeekPreviewTime.getLayoutParams() instanceof android.widget.FrameLayout.LayoutParams) {
                android.widget.FrameLayout.LayoutParams tlp =
                        (android.widget.FrameLayout.LayoutParams) txtSeekPreviewTime.getLayoutParams();
                int targetGravity = hasThumbs
                        ? (android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL)
                        : android.view.Gravity.CENTER;
                int targetBottomMargin = hasThumbs ? Math.round(6f * density) : 0;
                if (tlp.gravity != targetGravity || tlp.bottomMargin != targetBottomMargin) {
                    tlp.gravity = targetGravity;
                    tlp.bottomMargin = targetBottomMargin;
                    txtSeekPreviewTime.setLayoutParams(tlp);
                }
            }
        }

        if (seekPreviewCard.getVisibility() != View.VISIBLE) {
            seekPreviewCard.setAlpha(0f);
            seekPreviewCard.setVisibility(View.VISIBLE);
            seekPreviewCard.animate().alpha(1f).setDuration(110).start();
        } else if (seekPreviewCard.getAlpha() < 0.99f) {
            seekPreviewCard.animate().cancel();
            seekPreviewCard.setAlpha(1f);
        }

        positionSeekPreviewCard(positionMs, durationMs);

        if (hasThumbs) {
            seekPreviewLoader.loadPreviewForPosition(positionMs, durationMs, (bitmap, pos) -> {
                if (imgSeekPreview != null && bitmap != null && !bitmap.isRecycled() && !isFinishing() && !isDestroyed()) {
                    imgSeekPreview.setImageBitmap(bitmap);
                }
            });
        }

        if (autoHideAfterDelay) {
            uiHandler.postDelayed(hideSeekPreviewRunnable, 950);
        }
    }

    private void positionSeekPreviewCard(long positionMs, long durationMs) {
        if (seekPreviewCard == null || timeBar == null || durationMs <= 0) return;
        View parent = (View) seekPreviewCard.getParent();
        if (parent == null) return;

        float density = getResources().getDisplayMetrics().density;
        int parentWidth = parent.getWidth();
        int barWidth = timeBar.getWidth();
        if (parentWidth <= 0 || barWidth <= 0) {
            seekPreviewCard.post(() -> positionSeekPreviewCard(positionMs, durationMs));
            return;
        }

        int[] barLoc = new int[2];
        int[] parentLoc = new int[2];
        timeBar.getLocationInWindow(barLoc);
        parent.getLocationInWindow(parentLoc);
        float barLeft = barLoc[0] - parentLoc[0];

        float fraction = Math.max(0f, Math.min(1f, (float) positionMs / (float) durationMs));
        float thumbCenterX = barLeft + (fraction * barWidth);

        float cardWidth = seekPreviewCard.getWidth() > 0 ? seekPreviewCard.getWidth() : (184f * density);
        float margin = 20f * density;
        float maxX = Math.max(margin, parentWidth - cardWidth - margin);
        float targetX = Math.max(margin, Math.min(maxX, thumbCenterX - (cardWidth / 2f)));
        seekPreviewCard.setTranslationX(targetX);
    }

    private void hideSeekPreview() {
        uiHandler.removeCallbacks(hideSeekPreviewRunnable);
        if (seekPreviewCard != null && seekPreviewCard.getVisibility() == View.VISIBLE) {
            seekPreviewCard.animate().cancel();
            seekPreviewCard.animate()
                    .alpha(0f)
                    .setDuration(130)
                    .withEndAction(() -> {
                        if (seekPreviewCard != null && !isDpadScrubbing && !isTouchScrubbing) {
                            seekPreviewCard.setVisibility(View.GONE);
                            seekPreviewCard.setAlpha(1f);
                        }
                    })
                    .start();
        }
    }

    private void showSeekToast(String text) {
        if (seekFeedbackToast == null) return;
        uiHandler.removeCallbacks(hideToastRunnable);
        seekFeedbackToast.setText(text);
        seekFeedbackToast.setAlpha(1f);
        seekFeedbackToast.setVisibility(View.VISIBLE);
        uiHandler.postDelayed(hideToastRunnable, 1000);
    }

    private void hideSeekToast() {
        if (seekFeedbackToast != null) {
            uiHandler.removeCallbacks(hideToastRunnable);
            uiHandler.postDelayed(hideToastRunnable, 400);
        }
    }

    private void updateEndTime(long currentPos) {
        if (txtEndTime == null || player == null) return;
        long duration = player.getDuration();
        if (duration <= 0 || duration == C.TIME_UNSET) {
            txtEndTime.setText("");
            return;
        }
        long remainingMs = Math.max(0, duration - currentPos);
        long finishWallTime = System.currentTimeMillis() + remainingMs;
        txtEndTime.setText("• Ends at " + timeFormat.format(new Date(finishWallTime)));
    }

    private String formatTime(long ms) {
        long totalSeconds = ms / 1000;
        long seconds = totalSeconds % 60;
        long minutes = (totalSeconds / 60) % 60;
        long hours = totalSeconds / 3600;
        if (hours > 0) {
            return String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds);
        } else {
            return String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds);
        }
    }

    public static String resolveValidVideoPath(android.content.Context context, String savedPath, String originalFileName) {
        if (savedPath != null && (savedPath.startsWith("http://") || savedPath.startsWith("https://"))) {
            return savedPath;
        }

        java.io.File contentDir = com.streamvault.tv.scanner.MediaScanner.findActiveContentDirectory(context);
        if (contentDir != null) {
            if (savedPath != null && savedPath.contains("Content")) {
                int idx = savedPath.indexOf("Content");
                String rel = savedPath.substring(idx + 7);
                if (rel.startsWith("/") || rel.startsWith("\\")) rel = rel.substring(1);
                java.io.File candidate = new java.io.File(contentDir, rel);
                if (candidate.exists() && candidate.canRead()) {
                    return candidate.getAbsolutePath();
                }
            }
            if (originalFileName != null && !originalFileName.isEmpty()) {
                java.io.File found = searchFileByName(contentDir, originalFileName);
                if (found != null && found.canRead()) {
                    return found.getAbsolutePath();
                }
            }
        }

        java.io.File storage = new java.io.File("/storage");
        if (storage.exists() && storage.isDirectory()) {
            java.io.File[] drives = storage.listFiles();
            if (drives != null) {
                for (java.io.File d : drives) {
                    if (d.getName().equalsIgnoreCase("emulated") || d.getName().equalsIgnoreCase("self")) continue;
                    if (originalFileName != null) {
                        java.io.File found = searchFileByName(d, originalFileName);
                        if (found != null && found.canRead()) return found.getAbsolutePath();
                    }
                }
            }
        }

        // Automatic fallback to Windows PC Server when HDD is plugged into PC
        try {
            android.content.SharedPreferences prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(context);
            String serverUrl = prefs.getString("server_url", "http://192.168.0.106:8080");
            if (serverUrl != null && !serverUrl.trim().isEmpty()) {
                serverUrl = serverUrl.trim();
                if (serverUrl.endsWith("/")) serverUrl = serverUrl.substring(0, serverUrl.length() - 1);
                if (savedPath != null && savedPath.contains("Content")) {
                    int idx = savedPath.indexOf("Content");
                    String rel = savedPath.substring(idx + 7).replace('\\', '/');
                    if (rel.startsWith("/")) rel = rel.substring(1);
                    String[] segs = rel.split("/");
                    StringBuilder enc = new StringBuilder();
                    for (int i = 0; i < segs.length; i++) {
                        enc.append(java.net.URLEncoder.encode(segs[i], "UTF-8").replace("+", "%20"));
                        if (i < segs.length - 1) enc.append("/");
                    }
                    android.util.Log.i("PlayerActivity", "Falling back to PC streaming: " + serverUrl + "/stream/" + enc);
                    return serverUrl + "/stream/" + enc.toString();
                } else if (originalFileName != null && !originalFileName.isEmpty()) {
                    String encName = java.net.URLEncoder.encode(originalFileName, "UTF-8").replace("+", "%20");
                    return serverUrl + "/stream/Movies/" + encName;
                }
            }
        } catch (Exception e) {
            android.util.Log.e("PlayerActivity", "Fallback to server error", e);
        }

        return savedPath;
    }

    private static java.io.File searchFileByName(java.io.File dir, String name) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return null;
        java.io.File[] files = dir.listFiles();
        if (files == null) return null;
        for (java.io.File f : files) {
            if (f.isDirectory()) {
                if (f.getName().startsWith(".")) continue;
                java.io.File found = searchFileByName(f, name);
                if (found != null) return found;
            } else if (f.getName().equalsIgnoreCase(name)) {
                return f;
            }
        }
        return null;
    }

    private static final java.util.List<String> PREFERRED_SUBTITLE_LANGUAGES = java.util.Arrays.asList(
            "English", "Kannada"
    );

    private static final java.util.List<String> PREFERRED_AUDIO_LANGUAGES = java.util.Arrays.asList(
            "English", "Hindi", "Kannada", "Telugu", "Tamil", "Malayalam"
    );

    private static class TrackOption {
        final Tracks.Group group;
        final int trackIndex;
        final androidx.media3.common.Format format;
        final String language;
        String displayTitle;
        String channelTag;   // "5.1", "7.1", or null (never 2.0)
        boolean isAtmos;
        boolean isOriginal;
        boolean isSelected;
        boolean isOffOption;

        TrackOption(Tracks.Group group, int trackIndex, androidx.media3.common.Format format, String language, boolean isSelected) {
            this.group = group;
            this.trackIndex = trackIndex;
            this.format = format;
            this.language = language;
            this.displayTitle = language;
            this.isSelected = isSelected;
        }
    }

    private List<TrackOption> buildAudioOptions(Tracks tracks) {
        List<TrackOption> allTracks = new ArrayList<>();
        int audioOrderIdx = 0;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() == C.TRACK_TYPE_AUDIO) {
                for (int i = 0; i < group.length; i++) {
                    androidx.media3.common.Format format = group.getTrackFormat(i);
                    String cleanLang = resolveCleanLanguageName(format);
                    boolean selected = group.isTrackSelected(i);
                    TrackOption opt = new TrackOption(group, i, format, cleanLang, selected);
                    opt.channelTag = resolveAudioChannelTag(format, audioOrderIdx);
                    opt.isAtmos = isDolbyAtmos(format);
                    allTracks.add(opt);
                    audioOrderIdx++;
                }
            }
        }

        // Determine Original audio language across all tracks before filtering
        markOriginalAudioTracks(allTracks);

        // Filter to English, Hindi, Kannada, Telugu, Tamil, Malayalam; fall back to all if none match
        List<TrackOption> preferred = new ArrayList<>();
        for (TrackOption opt : allTracks) {
            if (PREFERRED_AUDIO_LANGUAGES.contains(opt.language)) {
                preferred.add(opt);
            }
        }
        List<TrackOption> chosen = !preferred.isEmpty() ? preferred : allTracks;

        // Sort: Original language first, then preferred language order, then Atmos / 7.1 / 5.1 first
        java.util.Collections.sort(chosen, (a, b) -> {
            if (a.isOriginal != b.isOriginal) return a.isOriginal ? -1 : 1;
            int ia = PREFERRED_AUDIO_LANGUAGES.indexOf(a.language);
            int ib = PREFERRED_AUDIO_LANGUAGES.indexOf(b.language);
            if (ia >= 0 && ib >= 0 && ia != ib) return Integer.compare(ia, ib);
            if (a.isAtmos != b.isAtmos) return a.isAtmos ? -1 : 1;
            int chA = "7.1".equals(a.channelTag) ? 8 : ("5.1".equals(a.channelTag) ? 6 : 2);
            int chB = "7.1".equals(b.channelTag) ? 8 : ("5.1".equals(b.channelTag) ? 6 : 2);
            return Integer.compare(chB, chA);
        });

        int unknownCounter = 1;
        for (TrackOption opt : chosen) {
            opt.displayTitle = "Unknown".equalsIgnoreCase(opt.language) ? ("Audio " + unknownCounter++) : opt.language;
        }
        return chosen;
    }

    private List<TrackOption> buildSubtitleOptions(Tracks tracks) {
        List<TrackOption> allTracks = new ArrayList<>();
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() == C.TRACK_TYPE_TEXT) {
                for (int i = 0; i < group.length; i++) {
                    androidx.media3.common.Format format = group.getTrackFormat(i);
                    String cleanLang = resolveCleanLanguageName(format);
                    boolean selected = group.isTrackSelected(i);
                    allTracks.add(new TrackOption(group, i, format, cleanLang, selected));
                }
            }
        }

        boolean textDisabled = player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
        boolean anySelected = false;
        for (TrackOption opt : allTracks) {
            if (opt.isSelected && !textDisabled) {
                anySelected = true;
            } else if (textDisabled) {
                opt.isSelected = false;
            }
        }

        List<TrackOption> menuOptions = new ArrayList<>();
        TrackOption offOpt = new TrackOption(null, -1, null, "Off", textDisabled || !anySelected);
        offOpt.isOffOption = true;
        offOpt.displayTitle = "Off";
        menuOptions.add(offOpt);

        // Filter to English and Kannada; fall back to all available if none match
        List<TrackOption> preferred = new ArrayList<>();
        for (TrackOption opt : allTracks) {
            if (PREFERRED_SUBTITLE_LANGUAGES.contains(opt.language)) {
                preferred.add(opt);
            }
        }
        List<TrackOption> chosen = !preferred.isEmpty() ? preferred : allTracks;

        if (!preferred.isEmpty()) {
            java.util.Collections.sort(chosen, (a, b) -> {
                int ia = PREFERRED_SUBTITLE_LANGUAGES.indexOf(a.language);
                int ib = PREFERRED_SUBTITLE_LANGUAGES.indexOf(b.language);
                return Integer.compare(ia, ib);
            });
        }

        // Clean language-only titles (strip websites & junk metadata; number only duplicates)
        java.util.Map<String, Integer> langTotals = new java.util.HashMap<>();
        for (TrackOption opt : chosen) {
            String base = "Unknown".equalsIgnoreCase(opt.language) ? "Subtitle" : opt.language;
            langTotals.put(base, langTotals.getOrDefault(base, 0) + 1);
        }
        java.util.Map<String, Integer> langSeen = new java.util.HashMap<>();
        for (TrackOption opt : chosen) {
            String base = "Unknown".equalsIgnoreCase(opt.language) ? "Subtitle" : opt.language;
            int idx = langSeen.getOrDefault(base, 0) + 1;
            langSeen.put(base, idx);
            if (langTotals.getOrDefault(base, 0) > 1) {
                opt.displayTitle = idx == 1 && !"Subtitle".equals(base) ? base : (base + " " + idx);
            } else {
                opt.displayTitle = base;
            }
            menuOptions.add(opt);
        }
        return menuOptions;
    }

    private void showAudioSubtitlesSheet() {
        if (player == null) return;
        Tracks tracks = player.getCurrentTracks();
        List<TrackOption> audioOptions = buildAudioOptions(tracks);
        List<TrackOption> subtitleOptions = buildSubtitleOptions(tracks);

        // Hide player overlay cleanly (also posted so PlayerView.dispatchKeyEvent doesn't re-show it on key-up)
        if (playerView != null) {
            playerView.hideController();
            playerView.post(() -> playerView.hideController());
        }

        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        View contentView = getLayoutInflater().inflate(R.layout.dialog_track_menu, null);
        dialog.setContentView(contentView);

        android.widget.LinearLayout audioContainer = contentView.findViewById(R.id.audioMenuList);
        android.widget.LinearLayout subtitleContainer = contentView.findViewById(R.id.subtitleMenuList);

        List<View> audioRows = new ArrayList<>();
        View initialAudioFocus = null;

        if (audioOptions.isEmpty()) {
            View emptyRow = getLayoutInflater().inflate(R.layout.item_track_option, audioContainer, false);
            emptyRow.setId(View.generateViewId());
            ((TextView) emptyRow.findViewById(R.id.trackName)).setText("Default");
            applyTrackRowSelectedStyle(emptyRow, true);
            audioContainer.addView(emptyRow);
            audioRows.add(emptyRow);
            initialAudioFocus = emptyRow;
        } else {
            for (int i = 0; i < audioOptions.size(); i++) {
                final TrackOption opt = audioOptions.get(i);
                View row = getLayoutInflater().inflate(R.layout.item_track_option, audioContainer, false);
                row.setId(View.generateViewId());

                TextView tvName = row.findViewById(R.id.trackName);
                TextView tvChannel = row.findViewById(R.id.trackChannelTag);
                View ivAtmos = row.findViewById(R.id.trackAtmosTag);
                TextView tvOriginal = row.findViewById(R.id.trackOriginalTag);

                tvName.setText(opt.displayTitle);
                if (opt.channelTag != null) {
                    tvChannel.setText(opt.channelTag);
                    tvChannel.setVisibility(View.VISIBLE);
                } else {
                    tvChannel.setVisibility(View.GONE);
                }
                ivAtmos.setVisibility(opt.isAtmos ? View.VISIBLE : View.GONE);
                tvOriginal.setVisibility(opt.isOriginal ? View.VISIBLE : View.GONE);
                applyTrackRowSelectedStyle(row, opt.isSelected);

                final int rowIdx = i;
                row.setOnClickListener(v -> {
                    if (player != null && opt.group != null) {
                        TrackGroup mediaTrackGroup = opt.group.getMediaTrackGroup();
                        player.setTrackSelectionParameters(
                                player.getTrackSelectionParameters()
                                        .buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                        .setOverrideForType(new TrackSelectionOverride(mediaTrackGroup, opt.trackIndex))
                                        .build()
                        );
                        for (int k = 0; k < audioRows.size(); k++) {
                            applyTrackRowSelectedStyle(audioRows.get(k), k == rowIdx);
                        }
                    }
                });

                audioContainer.addView(row);
                audioRows.add(row);
                if (initialAudioFocus == null || opt.isSelected) {
                    initialAudioFocus = row;
                }
            }
        }

        List<View> subtitleRows = new ArrayList<>();
        View initialSubFocus = null;

        for (int i = 0; i < subtitleOptions.size(); i++) {
            final TrackOption opt = subtitleOptions.get(i);
            View row = getLayoutInflater().inflate(R.layout.item_track_option, subtitleContainer, false);
            row.setId(View.generateViewId());

            TextView tvName = row.findViewById(R.id.trackName);
            tvName.setText(opt.displayTitle);
            row.findViewById(R.id.trackChannelTag).setVisibility(View.GONE);
            row.findViewById(R.id.trackAtmosTag).setVisibility(View.GONE);
            row.findViewById(R.id.trackOriginalTag).setVisibility(View.GONE);
            applyTrackRowSelectedStyle(row, opt.isSelected);

            final int rowIdx = i;
            row.setOnClickListener(v -> {
                if (player != null) {
                    if (opt.isOffOption) {
                        player.setTrackSelectionParameters(
                                player.getTrackSelectionParameters()
                                        .buildUpon()
                                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        .build()
                        );
                    } else if (opt.group != null) {
                        TrackGroup mediaTrackGroup = opt.group.getMediaTrackGroup();
                        player.setTrackSelectionParameters(
                                player.getTrackSelectionParameters()
                                        .buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                        .setOverrideForType(new TrackSelectionOverride(mediaTrackGroup, opt.trackIndex))
                                        .build()
                        );
                    }
                    for (int k = 0; k < subtitleRows.size(); k++) {
                        applyTrackRowSelectedStyle(subtitleRows.get(k), k == rowIdx);
                    }
                }
            });

            subtitleContainer.addView(row);
            subtitleRows.add(row);
            if (initialSubFocus == null || opt.isSelected) {
                initialSubFocus = row;
            }
        }

        // Smooth explicit D-pad navigation: Up/Down within each column, Right/Left across columns
        int targetSubId = initialSubFocus != null ? initialSubFocus.getId() : View.NO_ID;
        int targetAudioId = initialAudioFocus != null ? initialAudioFocus.getId() : View.NO_ID;
        for (int i = 0; i < audioRows.size(); i++) {
            View r = audioRows.get(i);
            if (targetSubId != View.NO_ID) r.setNextFocusRightId(targetSubId);
            r.setNextFocusLeftId(r.getId());
            r.setNextFocusUpId(i > 0 ? audioRows.get(i - 1).getId() : r.getId());
            r.setNextFocusDownId(i < audioRows.size() - 1 ? audioRows.get(i + 1).getId() : r.getId());
            applyTrackRowPopFocus(r);
        }
        for (int i = 0; i < subtitleRows.size(); i++) {
            View r = subtitleRows.get(i);
            if (targetAudioId != View.NO_ID) r.setNextFocusLeftId(targetAudioId);
            r.setNextFocusRightId(r.getId());
            r.setNextFocusUpId(i > 0 ? subtitleRows.get(i - 1).getId() : r.getId());
            r.setNextFocusDownId(i < subtitleRows.size() - 1 ? subtitleRows.get(i + 1).getId() : r.getId());
            applyTrackRowPopFocus(r);
        }

        android.view.Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            window.setDimAmount(0.28f);
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            float density = dm.density;
            int sheetWidthPx = Math.round(470 * density);
            int sheetHeightPx = dm.heightPixels - Math.round(32 * density);
            android.view.WindowManager.LayoutParams lp = window.getAttributes();
            lp.gravity = android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL;
            lp.x = Math.round(16 * density);
            lp.y = 0;
            lp.width = sheetWidthPx;
            lp.height = sheetHeightPx;
            window.setAttributes(lp);
            window.setLayout(sheetWidthPx, sheetHeightPx);
        }

        dialog.show();
        // Hide underlying player controls after PlayerView finishes handling key-up so nothing peeks behind the drawer
        if (playerView != null) {
            playerView.hideController();
            uiHandler.postDelayed(() -> {
                if (playerView != null && dialog.isShowing()) {
                    playerView.hideController();
                }
            }, 60);
        }
        View startFocus = initialAudioFocus != null ? initialAudioFocus : initialSubFocus;
        if (startFocus != null) {
            final View focusTarget = startFocus;
            focusTarget.post(focusTarget::requestFocus);
        }
    }

    private void applyTrackRowPopFocus(View row) {
        row.setOnFocusChangeListener((v, hasFocus) -> v.animate()
                .scaleX(hasFocus ? 1.05f : 1.0f)
                .scaleY(hasFocus ? 1.05f : 1.0f)
                .translationZ(hasFocus ? 10f : 0f)
                .setDuration(130)
                .setInterpolator(hasFocus
                        ? new android.view.animation.OvershootInterpolator(1.2f)
                        : new android.view.animation.DecelerateInterpolator())
                .start());
    }

    private void applyTrackRowSelectedStyle(View row, boolean selected) {
        row.setSelected(selected);
        TextView tvName = row.findViewById(R.id.trackName);
        if (tvName != null) {
            tvName.setTextColor(selected ? 0xFFFFFFFF : 0x8CFFFFFF);
            tvName.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
        TextView tvChannel = row.findViewById(R.id.trackChannelTag);
        if (tvChannel != null) {
            tvChannel.setTextColor(selected ? 0xEBFFFFFF : 0x99FFFFFF);
        }
        View ivAtmos = row.findViewById(R.id.trackAtmosTag);
        if (ivAtmos != null) {
            ivAtmos.setAlpha(selected ? 0.92f : 0.65f);
        }
    }

    private void markOriginalAudioTracks(List<TrackOption> audioTracks) {
        if (audioTracks.isEmpty()) return;

        // 1. Most authoritative: Matroska container FlagOriginal (0x55AE = 1) probed directly from local MKV
        com.streamvault.tv.player.MkvTrackProbe.ProbeResult pr = mkvProbeResult;
        if (pr != null && pr.originalLanguageCode != null && !pr.originalLanguageCode.isEmpty()) {
            String mkvOrigLang = resolveLanguageName(pr.originalLanguageCode);
            if (!"Unknown".equalsIgnoreCase(mkvOrigLang)) {
                boolean matched = false;
                for (TrackOption opt : audioTracks) {
                    if (mkvOrigLang.equalsIgnoreCase(opt.language)) {
                        opt.isOriginal = true;
                        matched = true;
                    }
                }
                if (matched) return;
            }
        }

        // 2. Match TMDB / metadata.json original language saved on Movie (if present in file's audio tracks)
        if (movie != null && movie.getRawLanguage() != null && !movie.getRawLanguage().trim().isEmpty()) {
            String movieOrigLang = resolveLanguageName(movie.getRawLanguage().trim());
            if (!"Unknown".equalsIgnoreCase(movieOrigLang)) {
                boolean matched = false;
                for (TrackOption opt : audioTracks) {
                    if (movieOrigLang.equalsIgnoreCase(opt.language)) {
                        opt.isOriginal = true;
                        matched = true;
                    }
                }
                if (matched) return;
            }
        }

        // 3. Check if any track label explicitly says "original" (fallback when container & TMDB had no match)
        String explicitOriginalLang = null;
        boolean markedExplicit = false;
        for (TrackOption opt : audioTracks) {
            if (opt.format != null && opt.format.label != null) {
                String lower = opt.format.label.toLowerCase(Locale.ROOT);
                if (lower.matches(".*\\boriginal\\b.*")) {
                    opt.isOriginal = true;
                    markedExplicit = true;
                    if (!"Unknown".equalsIgnoreCase(opt.language)) {
                        explicitOriginalLang = opt.language;
                    }
                }
            }
        }
        if (markedExplicit) {
            if (explicitOriginalLang != null) {
                for (TrackOption opt : audioTracks) {
                    if (explicitOriginalLang.equalsIgnoreCase(opt.language)) {
                        opt.isOriginal = true;
                    }
                }
            }
            return;
        }

        // 4. Fallback: container DEFAULT or MAIN track's language
        for (TrackOption opt : audioTracks) {
            if (opt.format != null && ((opt.format.selectionFlags & C.SELECTION_FLAG_DEFAULT) != 0
                    || (opt.format.roleFlags & C.ROLE_FLAG_MAIN) != 0)) {
                String defLang = opt.language;
                if (!"Unknown".equalsIgnoreCase(defLang)) {
                    for (TrackOption other : audioTracks) {
                        if (defLang.equalsIgnoreCase(other.language)) {
                            other.isOriginal = true;
                        }
                    }
                } else {
                    opt.isOriginal = true;
                }
                return;
            }
        }

        // 5. Final fallback: first audio track's language
        TrackOption first = audioTracks.get(0);
        if (!"Unknown".equalsIgnoreCase(first.language)) {
            for (TrackOption opt : audioTracks) {
                if (first.language.equalsIgnoreCase(opt.language)) {
                    opt.isOriginal = true;
                }
            }
        } else {
            first.isOriginal = true;
        }
    }

    private String resolveAudioChannelTag(androidx.media3.common.Format format, int audioOrderIdx) {
        if (format == null) return null;
        int ch = format.channelCount;
        // Fallback to Matroska container header channel count ONLY if ExoPlayer hasn't populated channelCount yet
        if (ch <= 0) {
            com.streamvault.tv.player.MkvTrackProbe.ProbeResult pr = mkvProbeResult;
            if (pr != null && audioOrderIdx >= 0 && audioOrderIdx < pr.audioTracks.size()) {
                ch = pr.audioTracks.get(audioOrderIdx).channels;
            }
        }
        if (ch >= 8) return "7.1";
        if (ch == 7) return "6.1";
        if (ch == 6) return "5.1";
        if (ch > 0 && ch <= 2) return null; // Never show 2.0 / Stereo / Mono badge
        if (ch <= 0 && format.label != null) {
            String lower = format.label.toLowerCase(Locale.ROOT);
            if (lower.matches(".*\\b7\\.1\\b.*")) return "7.1";
            if (lower.matches(".*\\b6\\.1\\b.*")) return "6.1";
            if (lower.matches(".*\\b5\\.1\\b.*")) return "5.1";
        }
        return null;
    }

    private boolean isDolbyAtmos(androidx.media3.common.Format format) {
        if (format == null) return false;
        if (androidx.media3.common.MimeTypes.AUDIO_E_AC3_JOC.equalsIgnoreCase(format.sampleMimeType)) {
            return true;
        }
        if (format.codecs != null) {
            String c = format.codecs.toLowerCase(Locale.ROOT);
            if (c.contains("ec+3") || c.contains("joc") || c.contains("atmos")) {
                return true;
            }
        }
        if (format.label != null && format.label.toLowerCase(Locale.ROOT).contains("atmos")) {
            return true;
        }
        return false;
    }

    private String resolveCleanLanguageName(androidx.media3.common.Format format) {
        if (format == null) return "Unknown";
        String fromCode = resolveLanguageName(format.language);
        if (!"Unknown".equalsIgnoreCase(fromCode)) {
            return fromCode;
        }
        // Only extract a recognized language name from label (never leak websites or metadata)
        if (format.label != null && !format.label.trim().isEmpty()) {
            String direct = resolveLanguageName(format.label.trim());
            if (!"Unknown".equalsIgnoreCase(direct)) {
                return direct;
            }
            String extracted = extractLanguageFromLabel(format.label);
            if (extracted != null) {
                return extracted;
            }
        }
        return "Unknown";
    }

    private String extractLanguageFromLabel(String rawLabel) {
        if (rawLabel == null || rawLabel.trim().isEmpty()) return null;
        // Strip URLs/domains first so tokens inside website names never false-match
        String cleaned = rawLabel.toLowerCase(Locale.ROOT)
                .replaceAll("https?://\\S+", " ")
                .replaceAll("www\\.\\S+", " ")
                .replaceAll("\\b\\S+\\.(com|net|org|mx|in|io|tv|co|me|cc|xyz|site|info)\\b", " ");

        String[][] keywords = {
                {"english", "English"}, {"eng", "English"},
                {"hindi", "Hindi"}, {"hin", "Hindi"},
                {"kannada", "Kannada"}, {"kan", "Kannada"},
                {"telugu", "Telugu"}, {"tel", "Telugu"},
                {"tamil", "Tamil"}, {"tam", "Tamil"},
                {"malayalam", "Malayalam"}, {"mal", "Malayalam"},
                {"spanish", "Spanish"}, {"espanol", "Spanish"}, {"español", "Spanish"},
                {"french", "French"}, {"francais", "French"}, {"français", "French"},
                {"german", "German"}, {"deutsch", "German"},
                {"italian", "Italian"}, {"italiano", "Italian"},
                {"japanese", "Japanese"}, {"korean", "Korean"},
                {"chinese", "Chinese"}, {"mandarin", "Chinese"}, {"cantonese", "Chinese"},
                {"russian", "Russian"}, {"portuguese", "Portuguese"},
                {"arabic", "Arabic"}, {"turkish", "Turkish"},
                {"polish", "Polish"}, {"dutch", "Dutch"},
                {"swedish", "Swedish"}, {"norwegian", "Norwegian"},
                {"finnish", "Finnish"}, {"danish", "Danish"},
                {"hebrew", "Hebrew"}, {"indonesian", "Indonesian"},
                {"thai", "Thai"}, {"vietnamese", "Vietnamese"},
                {"ukrainian", "Ukrainian"}, {"czech", "Czech"},
                {"greek", "Greek"}, {"hungarian", "Hungarian"},
                {"romanian", "Romanian"}, {"punjabi", "Punjabi"},
                {"bengali", "Bengali"}, {"marathi", "Marathi"}, {"gujarati", "Gujarati"}
        };

        for (String[] pair : keywords) {
            if (cleaned.matches(".*\\b" + pair[0] + "\\b.*")) {
                return pair[1];
            }
        }
        return null;
    }

    private String resolveLanguageName(String code) {
        if (code == null || code.trim().isEmpty()) {
            return "Unknown";
        }
        String clean = code.trim().toLowerCase(Locale.ROOT);
        // Handle BCP-47 region subtags like "en-US", "hi-IN", "kn-IN"
        int dash = clean.indexOf('-');
        if (dash > 0) clean = clean.substring(0, dash);
        int under = clean.indexOf('_');
        if (under > 0) clean = clean.substring(0, under);

        if (clean.isEmpty() || "und".equals(clean) || "zxx".equals(clean) || "mul".equals(clean)) {
            return "Unknown";
        }

        switch (clean) {
            case "eng": case "en": case "english": return "English";
            case "hin": case "hi": case "hindi": return "Hindi";
            case "tam": case "ta": case "tamil": return "Tamil";
            case "tel": case "te": case "telugu": return "Telugu";
            case "mal": case "ml": case "malayalam": return "Malayalam";
            case "kan": case "kn": case "kannada": return "Kannada";
            case "pan": case "pa": case "punjabi": return "Punjabi";
            case "ben": case "bn": case "bengali": return "Bengali";
            case "mar": case "mr": case "marathi": return "Marathi";
            case "guj": case "gu": case "gujarati": return "Gujarati";
            case "spa": case "es": case "spanish": return "Spanish";
            case "fra": case "fre": case "fr": case "french": return "French";
            case "deu": case "ger": case "de": case "german": return "German";
            case "ita": case "it": case "italian": return "Italian";
            case "jpn": case "ja": case "japanese": return "Japanese";
            case "kor": case "ko": case "korean": return "Korean";
            case "zho": case "chi": case "zh": case "chinese": return "Chinese";
            case "rus": case "ru": case "russian": return "Russian";
            case "por": case "pt": case "portuguese": return "Portuguese";
            case "ara": case "ar": case "arabic": return "Arabic";
            case "tur": case "tr": case "turkish": return "Turkish";
            case "pol": case "pl": case "polish": return "Polish";
            case "nld": case "dut": case "nl": case "dutch": return "Dutch";
            case "swe": case "sv": case "swedish": return "Swedish";
            case "nor": case "no": case "norwegian": return "Norwegian";
            case "fin": case "fi": case "finnish": return "Finnish";
            case "dan": case "da": case "danish": return "Danish";
            case "heb": case "he": case "hebrew": return "Hebrew";
            case "ind": case "id": case "indonesian": return "Indonesian";
            case "tha": case "th": case "thai": return "Thai";
            case "vie": case "vi": case "vietnamese": return "Vietnamese";
            case "ukr": case "uk": case "ukrainian": return "Ukrainian";
            case "ces": case "cze": case "cs": case "czech": return "Czech";
            case "ell": case "gre": case "el": case "greek": return "Greek";
            case "hun": case "hu": case "hungarian": return "Hungarian";
            case "ron": case "rum": case "ro": case "romanian": return "Romanian";
        }

        // Only resolve clean 2-3 letter ISO codes through Locale (never raw words/URLs)
        if (clean.length() == 2 || clean.length() == 3) {
            try {
                Locale loc = new Locale(clean);
                String display = loc.getDisplayLanguage(Locale.ENGLISH);
                if (display != null && !display.isEmpty() && !display.equalsIgnoreCase(clean)) {
                    return display;
                }
            } catch (Exception ignored) {}
        }

        return "Unknown";
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (player == null || playerView == null) {
            return super.dispatchKeyEvent(event);
        }

        int keyCode = event.getKeyCode();
        int action = event.getAction();

        // Eat key-up for Back or Wake keys that we already handled on key-down
        if (action == KeyEvent.ACTION_UP) {
            if (consumedBackKey && keyCode == KeyEvent.KEYCODE_BACK) {
                consumedBackKey = false;
                return true;
            }
            if (consumedWakeKeyCode != 0 && keyCode == consumedWakeKeyCode) {
                consumedWakeKeyCode = 0;
                return true;
            }
        }

        // Hardware Media Rewind / Fast-Forward / Play-Pause keys
        if (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || keyCode == KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD || keyCode == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD) {
            if (action == KeyEvent.ACTION_DOWN) seekDeltaSilent(-10000, "-10s");
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || keyCode == KeyEvent.KEYCODE_MEDIA_STEP_FORWARD || keyCode == KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD) {
            if (action == KeyEvent.ACTION_DOWN) seekDeltaSilent(10000, "+10s");
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_HEADSETHOOK) {
            if (action == KeyEvent.ACTION_DOWN) {
                togglePlayPause();
            }
            return true;
        }

        // Play / Pause right from the seek bar when OK / Enter / Space is pressed
        boolean controlsVisible = isControlsVisible();
        boolean seekBarFocused = (controlsVisible && timeBar != null && timeBar.hasFocus());
        if (seekBarFocused
                && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                    || keyCode == KeyEvent.KEYCODE_SPACE)) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (isDpadScrubbing) {
                    commitDpadScrub();
                }
                togglePlayPause();
            }
            return true;
        }

        // Intercept DPAD LEFT / RIGHT before PlayerView can auto-show the controller!
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dir = (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) ? 1 : -1;

            // Active progressive scrubbing or pending tap-vs-hold (from hidden OR from seek bar)
            if (isDpadScrubbing || pendingDpadDir != 0) {
                if (action == KeyEvent.ACTION_DOWN) {
                    if (isDpadScrubbing) {
                        if (dir != scrubDirection) {
                            // Reversing direction resets cleanly back to Gear 1 for precision fine-tuning
                            scrubDirection = dir;
                            activeScrubTier = 1;
                            scrubStartWallMs = android.os.SystemClock.elapsedRealtime() - HOLD_SCRUB_THRESHOLD_MS;
                        }
                    } else if (event.getRepeatCount() > 0 && !pendingDpadConvertedToHold) {
                        long heldSoFar = android.os.SystemClock.elapsedRealtime() - holdKeyDownWallMs;
                        if (heldSoFar >= HOLD_SCRUB_THRESHOLD_MS) {
                            uiHandler.removeCallbacks(enterHoldScrubRunnable);
                            enterHoldScrubRunnable.run();
                        }
                    }
                    return true;
                } else if (action == KeyEvent.ACTION_UP) {
                    uiHandler.removeCallbacks(enterHoldScrubRunnable);
                    if (isDpadScrubbing || pendingDpadConvertedToHold) {
                        commitDpadScrub();
                    } else if (pendingDpadDir != 0) {
                        int tapDir = pendingDpadDir;
                        boolean fromSeekBar = pendingDpadFromSeekBar;
                        pendingDpadDir = 0;
                        pendingDpadFromSeekBar = false;
                        pendingDpadConvertedToHold = false;
                        if (fromSeekBar) {
                            // Quick click on seek bar: crisp 10s jump keeping controls visible!
                            seekDelta(tapDir * 10000L, tapDir > 0 ? "+10s" : "-10s");
                        } else {
                            // Quick click while hidden: jump 10 seconds silently without showing controls!
                            seekDeltaSilent(tapDir * 10000L, tapDir > 0 ? "+10s" : "-10s");
                        }
                    }
                    return true;
                }
            }

            if (!controlsVisible || seekBarFocused) {
                // Hidden OR seek bar focused: quick click (<350ms) = ±10s jump; hold (≥350ms) = 4-Gear progressive scrub!
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    pendingDpadDir = dir;
                    pendingDpadFromSeekBar = seekBarFocused;
                    pendingDpadConvertedToHold = false;
                    holdKeyDownWallMs = android.os.SystemClock.elapsedRealtime();
                    uiHandler.removeCallbacks(enterHoldScrubRunnable);
                    uiHandler.postDelayed(enterHoldScrubRunnable, HOLD_SCRUB_THRESHOLD_MS);
                    return true;
                }
                return true;
            }
            // Otherwise controller is visible and another button has focus -> normal button navigation
            return super.dispatchKeyEvent(event);
        }

        if (controlsVisible) {
            if (keyCode == KeyEvent.KEYCODE_BACK && action == KeyEvent.ACTION_DOWN) {
                consumedBackKey = true;
                playerView.hideController();
                return true;
            }
            return super.dispatchKeyEvent(event);
        } else {
            // Controller is HIDDEN: wake controls on Enter / Center / Space / Up / Down and keep focus on seek bar
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                    || keyCode == KeyEvent.KEYCODE_SPACE
                    || keyCode == KeyEvent.KEYCODE_DPAD_UP
                    || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (action == KeyEvent.ACTION_DOWN) {
                    consumedWakeKeyCode = keyCode;
                    playerView.showController();
                    if (timeBar != null) {
                        timeBar.requestFocus();
                        timeBar.post(() -> timeBar.requestFocus());
                    }
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
    }

    private void saveProgress(long position) {
        long pos = position > 0 ? position : (player != null ? player.getCurrentPosition() : 0);
        long dur = player != null ? player.getDuration() : 0;
        if (dur > 0) {
            if (isEpisode && episodeId > 0) {
                dbHelper.updateEpisodeWatchProgress(episodeId, pos, dur);
            } else if (movie != null) {
                dbHelper.updateWatchProgress(movie.getId(), pos, dur);
            }
        }
    }

    private void releasePlayer(boolean saveToDb) {
        uiHandler.removeCallbacks(decoderRetryRunnable);
        uiHandler.removeCallbacks(timeTickerRunnable);
        uiHandler.removeCallbacks(periodicSaveRunnable);
        uiHandler.removeCallbacks(enterHoldScrubRunnable);
        uiHandler.removeCallbacks(hideSeekPreviewRunnable);
        android.view.Choreographer.getInstance().removeFrameCallback(scrubFrameCallback);
        pendingDpadDir = 0;
        pendingDpadFromSeekBar = false;
        pendingDpadConvertedToHold = false;
        isHoldingScrubKey = false;
        isDpadScrubbing = false;
        hideSeekPreview();
        if (seekPreviewLoader != null) {
            seekPreviewLoader.release();
            seekPreviewLoader = null;
        }
        if (player != null) {
            long pos = player.getCurrentPosition();
            if (pos > 0) {
                startPositionMs = pos;
            }
            if (saveToDb) {
                saveProgress(pos);
            }
            if (playerView != null) {
                playerView.setPlayer(null);
            }
            player.release();
            player = null;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (playerReleasedInStop && player == null && movie != null) {
            playerReleasedInStop = false;
            initialSeekDone = false;
            decoderRetryCount = 0;
            initPlayer();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        com.streamvault.tv.player.SeekThumbnailManager.setPlaybackActive(true);
        uiHandler.post(timeTickerRunnable);
        uiHandler.post(periodicSaveRunnable);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(timeTickerRunnable);
        uiHandler.removeCallbacks(periodicSaveRunnable);
        uiHandler.removeCallbacks(enterHoldScrubRunnable);
        uiHandler.removeCallbacks(hideSeekPreviewRunnable);
        android.view.Choreographer.getInstance().removeFrameCallback(scrubFrameCallback);
        pendingDpadDir = 0;
        pendingDpadFromSeekBar = false;
        pendingDpadConvertedToHold = false;
        isHoldingScrubKey = false;
        isDpadScrubbing = false;
        hideSeekPreview();
        if (player != null) {
            long pos = player.getCurrentPosition();
            if (pos > 0) startPositionMs = pos;
            saveProgress(pos);
            player.pause();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Always release MediaCodec/VDP0 immediately when leaving foreground so YouTube/other apps
        // never collide with DIVA's hardware video decoder on MediaTek Sony BRAVIA TVs!
        com.streamvault.tv.player.SeekThumbnailManager.setPlaybackActive(false);
        releasePlayer(true);
        playerReleasedInStop = true;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        com.streamvault.tv.player.SeekThumbnailManager.setPlaybackActive(false);
        if (seekPreviewLoader != null) {
            seekPreviewLoader.release();
            seekPreviewLoader = null;
        }
        releasePlayer(true);
    }
}
