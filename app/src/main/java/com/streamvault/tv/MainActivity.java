package com.streamvault.tv;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.streamvault.tv.models.Movie;
import com.streamvault.tv.models.MovieSection;
import com.streamvault.tv.scanner.MediaScanner;
import com.streamvault.tv.scanner.MovieCategorizer;
import com.streamvault.tv.storage.MovieDatabaseHelper;
import com.streamvault.tv.ui.GenreAdapter;
import com.streamvault.tv.ui.MovieAdapter;
import com.streamvault.tv.ui.SectionAdapter;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity implements MovieAdapter.OnMovieActionListener, SectionAdapter.OnSectionActionListener {

    private ImageView heroBackdrop;
    private ImageView heroLogo;
    private TextView heroTitle;
    private TextView heroMetaLine1;
    private TextView heroGenreLine;
    private ImageView[] heroDots = new ImageView[6];
    private View heroCard;
    private View heroChevronLeft;
    private View heroChevronRight;
    private androidx.core.widget.NestedScrollView mainNestedScrollView;
    private View mainScrollContent;

    private final android.os.Handler bannerHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private int currentBannerIndex = 0;
    private List<Movie> bannerMovies = new ArrayList<>();
    private List<Movie> recentlyAddedMovies = new ArrayList<>();
    private final Runnable bannerSlideRunnable = new Runnable() {
        @Override
        public void run() {
            if (!bannerMovies.isEmpty()) {
                currentBannerIndex = (currentBannerIndex + 1) % bannerMovies.size();
                updateHeroBanner(bannerMovies.get(currentBannerIndex), currentBannerIndex);
            }
            bannerHandler.postDelayed(this, 5000);
        }
    };

    private TextView heroRating;
    private TextView heroYear;
    private TextView heroRuntime;
    private TextView heroQuality;
    private TextView heroGenres;
    private TextView heroOverview;

    private Button btnSpotlightPlay;
    private Button btnSpotlightInfo;
    private Movie currentSpotlightMovie;

    private View singleRowHeaderContainer;
    private TextView txtSectionTitle;
    private RecyclerView recyclerGenreFilter;
    private GenreAdapter genreAdapter;

    private View scanOverlay;
    private ProgressBar scanProgressBar;
    private TextView scanStatusText;
    private TextView scanCountText;

    private Button tabHome;
    private Button tabMore;
    private String currentTab = "Home";
    private String activeOttKey = null;
    private String activeOttName = null;
    private int lastFocusedOttCardId = R.id.cardOttNetflix;
    private String selectedGenre = "All";

    // MORE tab 5-OTT selector & OTT Hub UI
    private View emptyLibraryContainer;
    private Button btnEmptyScanHdd;
    private View moreOttContainer;
    private View ottEmptyContainer;
    private View ottActiveBadge;
    private TextView txtActiveOttBadge;
    private TextView txtOttEmptyTitle;
    private Button btnBackToPlatforms;
    private View cardOttNetflix, cardOttPrime, cardOttJioHotstar, cardOttAppleTv, cardOttSonyLiv;
    private TextView txtCountNetflix, txtCountPrime, txtCountJioHotstar, txtCountAppleTv, txtCountSonyLiv;
    private final java.util.concurrent.ExecutorService ottSyncExecutor = java.util.concurrent.Executors.newFixedThreadPool(4);
    private volatile boolean ottBackfillRunning = false;
    private volatile boolean isScanning = false;
    private boolean usbReceiverRegistered = false;

    private final android.content.BroadcastReceiver usbMediaReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context context, Intent intent) {
            if (isFinishing() || isDestroyed() || intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_MEDIA_UNMOUNTED.equals(action)
                    || Intent.ACTION_MEDIA_REMOVED.equals(action)
                    || Intent.ACTION_MEDIA_EJECT.equals(action)
                    || Intent.ACTION_MEDIA_BAD_REMOVAL.equals(action)) {
                com.streamvault.tv.storage.UsbPackPaths.clearCache();
                MediaScanner.pruneDeletedMediaSync(MainActivity.this);
                loadContent(true);
            } else if (Intent.ACTION_MEDIA_MOUNTED.equals(action)) {
                com.streamvault.tv.storage.UsbPackPaths.clearCache();
                bannerHandler.postDelayed(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    MediaScanner.pruneDeletedMediaSync(MainActivity.this);
                    if (!isScanning && MediaScanner.findActiveContentDirectory(MainActivity.this) != null
                            && (dbHelper.getAllMovies().isEmpty() || MediaScanner.hasUnindexedMediaOnConnectedHdd(MainActivity.this))) {
                        scanConnectedUsbHdd(true);
                    } else {
                        loadContent(true);
                    }
                }, 1200);
            }
        }
    };

    private RecyclerView recyclerMovies;
    private MovieAdapter movieAdapter;
    private RecyclerView recyclerSections;
    private SectionAdapter sectionAdapter;
    private MovieDatabaseHelper dbHelper;
    private SharedPreferences prefs;
    private boolean isFirstLaunch = true;

    // Remember exact clicked item so D-pad returns straight to it when coming back from Details
    private String lastClickedSource = "HERO"; // "HERO" or "SECTION"
    private String lastClickedSectionId = null;
    private long lastClickedMovieId = -1;
    private String lastClickedMovieTitle = null;
    private int lastClickedItemIndex = 0;
    // When user returns UP from Continue Watching / Recently Added to Trending, snap Trending cleanly to top;
    // pressing UP again focuses Hero Banner and resets this to false.
    private boolean trendingSnappedToTop = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        dbHelper = MovieDatabaseHelper.getInstance(this);
        prefs = getSharedPreferences("streamvault_prefs", MODE_PRIVATE);

        initViews();
        setupTabs();

        // Live Filesystem Verification:
        // Immediately purge any deleted, missing, or dummy cached movies BEFORE rendering the UI
        // so deleted movies NEVER appear from SQLite cache!
        MediaScanner.pruneDeletedMediaSync(this);
        loadContent();

        registerUsbStorageReceiver();
        com.streamvault.tv.scanner.MovieFolderPackManager.setOnLibraryUpdatedListener(() -> {
            if (!isFinishing() && !isDestroyed() && !isScanning) {
                loadContent(false);
            }
        });

        // Smart Live Auto-Sync:
        // If a USB HDD is connected and either the library is empty or new files/episodes were added,
        // automatically sync ONLY what's missing without keeping stale/deleted entries.
        if (MediaScanner.findActiveContentDirectory(this) != null) {
            if (dbHelper.getAllMovies().isEmpty()) {
                scanConnectedUsbHdd(false);
            } else if (MediaScanner.hasUnindexedMediaOnConnectedHdd(this)) {
                scanConnectedUsbHdd(true);
            } else {
                // Ensure every movie folder has complete v2 metadata.json + cast portraits + seek_thumbs
                com.streamvault.tv.scanner.MovieFolderPackManager.syncAllInBackground(this);
            }
        } else if (dbHelper.getAllMovies().isEmpty()) {
            String savedServerUrl = prefs.getString("server_url", null);
            if (savedServerUrl != null && !savedServerUrl.trim().isEmpty()) {
                startMediaScan(savedServerUrl);
            }
        }
    }

    private void registerUsbStorageReceiver() {
        if (usbReceiverRegistered) return;
        try {
            android.content.IntentFilter filter = new android.content.IntentFilter();
            filter.addAction(Intent.ACTION_MEDIA_MOUNTED);
            filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
            filter.addAction(Intent.ACTION_MEDIA_REMOVED);
            filter.addAction(Intent.ACTION_MEDIA_EJECT);
            filter.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
            filter.addDataScheme("file");
            ContextCompat.registerReceiver(this, usbMediaReceiver, filter, ContextCompat.RECEIVER_EXPORTED);
            usbReceiverRegistered = true;
        } catch (Exception ignored) {}
    }

    private void initViews() {
        mainNestedScrollView = findViewById(R.id.mainNestedScrollView);
        mainScrollContent = findViewById(R.id.mainScrollContent);
        if (mainNestedScrollView != null) {
            mainNestedScrollView.setFocusable(false);
            mainNestedScrollView.setFocusableInTouchMode(false);
            mainNestedScrollView.setClipToOutline(true);
        }
        heroCard = findViewById(R.id.heroCard);
        heroChevronLeft = findViewById(R.id.heroChevronLeft);
        heroChevronRight = findViewById(R.id.heroChevronRight);

        if (heroCard != null) {
            heroCard.setOnClickListener(v -> {
                if (!bannerMovies.isEmpty() && currentBannerIndex < bannerMovies.size()) {
                    lastClickedSource = "HERO";
                    onMovieClicked(bannerMovies.get(currentBannerIndex));
                }
            });

            heroCard.setOnFocusChangeListener((v, hasFocus) -> {
                v.animate()
                        .scaleX(hasFocus ? 1.036f : 1.0f)
                        .scaleY(hasFocus ? 1.036f : 1.0f)
                        .translationZ(hasFocus ? 24f : 0f)
                        .setDuration(160)
                        .setInterpolator(hasFocus
                                ? new android.view.animation.OvershootInterpolator(1.15f)
                                : new android.view.animation.DecelerateInterpolator())
                        .start();
                float arrowAlpha = (hasFocus && bannerMovies.size() > 1) ? 0.85f : 0.0f;
                if (heroChevronLeft != null) {
                    heroChevronLeft.animate().alpha(arrowAlpha).setDuration(150).start();
                }
                if (heroChevronRight != null) {
                    heroChevronRight.animate().alpha(arrowAlpha).setDuration(150).start();
                }
                if (hasFocus) {
                    trendingSnappedToTop = false;
                    if (mainNestedScrollView != null) {
                        mainNestedScrollView.smoothScrollTo(0, 0);
                    }
                    // Pause auto-slide while user is browsing the hero card so it doesn't switch mid-click
                    bannerHandler.removeCallbacks(bannerSlideRunnable);
                } else if (!bannerMovies.isEmpty()) {
                    bannerHandler.removeCallbacks(bannerSlideRunnable);
                    bannerHandler.postDelayed(bannerSlideRunnable, 5000);
                }
            });

            heroCard.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) {
                    return false;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    return focusFirstItemOfFirstSection();
                }
                if (bannerMovies.size() <= 1) {
                    return false;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    currentBannerIndex = (currentBannerIndex - 1 + bannerMovies.size()) % bannerMovies.size();
                    updateHeroBanner(bannerMovies.get(currentBannerIndex), currentBannerIndex);
                    pulseHeroChevron(heroChevronLeft);
                    return true;
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    currentBannerIndex = (currentBannerIndex + 1) % bannerMovies.size();
                    updateHeroBanner(bannerMovies.get(currentBannerIndex), currentBannerIndex);
                    pulseHeroChevron(heroChevronRight);
                    return true;
                }
                return false;
            });
        }

        heroBackdrop = findViewById(R.id.heroBackdrop);
        heroLogo = findViewById(R.id.heroLogo);
        heroTitle = findViewById(R.id.heroTitle);
        heroMetaLine1 = findViewById(R.id.heroMetaLine1);
        heroGenreLine = findViewById(R.id.heroGenreLine);

        heroDots[0] = findViewById(R.id.dot0);
        heroDots[1] = findViewById(R.id.dot1);
        heroDots[2] = findViewById(R.id.dot2);
        heroDots[3] = findViewById(R.id.dot3);
        heroDots[4] = findViewById(R.id.dot4);
        heroDots[5] = findViewById(R.id.dot5);

        heroRating = findViewById(R.id.heroRating);
        heroYear = findViewById(R.id.heroYear);
        heroRuntime = findViewById(R.id.heroRuntime);
        heroQuality = findViewById(R.id.heroQuality);
        heroGenres = findViewById(R.id.heroGenres);
        heroOverview = findViewById(R.id.heroOverview);

        btnSpotlightPlay = findViewById(R.id.btnSpotlightPlay);
        btnSpotlightInfo = findViewById(R.id.btnSpotlightInfo);

        btnSpotlightPlay.setOnClickListener(v -> {
            if (currentSpotlightMovie != null) {
                launchPlayer(currentSpotlightMovie);
            }
        });

        btnSpotlightInfo.setOnClickListener(v -> {
            if (currentSpotlightMovie != null) {
                onMovieClicked(currentSpotlightMovie);
            }
        });

        singleRowHeaderContainer = findViewById(R.id.singleRowHeaderContainer);
        txtSectionTitle = findViewById(R.id.txtSectionTitle);
        recyclerGenreFilter = findViewById(R.id.recyclerGenreFilter);
        recyclerGenreFilter.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));

        recyclerMovies = findViewById(R.id.recyclerMovies);
        recyclerMovies.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        movieAdapter = new MovieAdapter(this, new ArrayList<>(), this);
        recyclerMovies.setAdapter(movieAdapter);

        recyclerSections = findViewById(R.id.recyclerSections);
        recyclerSections.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false));
        recyclerSections.setHasFixedSize(true);
        recyclerSections.setNestedScrollingEnabled(false);
        recyclerSections.setFocusable(false);
        sectionAdapter = new SectionAdapter(this, new ArrayList<>(), this);
        recyclerSections.setAdapter(sectionAdapter);

        scanOverlay = findViewById(R.id.scanOverlay);
        scanProgressBar = findViewById(R.id.scanProgressBar);
        scanStatusText = findViewById(R.id.scanStatusText);
        scanCountText = findViewById(R.id.scanCountText);

        tabHome = findViewById(R.id.tabHome);
        tabMore = findViewById(R.id.tabMore);
        setupTopTab(tabHome, "Home");
        setupTopTab(tabMore, "More");

        emptyLibraryContainer = findViewById(R.id.emptyLibraryContainer);
        btnEmptyScanHdd = findViewById(R.id.btnEmptyScanHdd);
        if (btnEmptyScanHdd != null) {
            applyPopFocus(btnEmptyScanHdd, 1.08f);
            btnEmptyScanHdd.setOnClickListener(v -> scanConnectedUsbHdd(false));
        }

        Button btnScanUsb = findViewById(R.id.btnScanUsb);
        btnScanUsb.setOnClickListener(v -> scanConnectedUsbHdd(false));
        applyPopFocus(btnScanUsb, 1.12f);
        attachMoreDownKeyHandler(btnScanUsb);

        Button btnServer = findViewById(R.id.btnServer);
        btnServer.setOnClickListener(v -> showServerDialog());
        applyPopFocus(btnServer, 1.12f);
        attachMoreDownKeyHandler(btnServer);

        initOttViews();
        handleIntent(getIntent());
    }

    private void initOttViews() {
        moreOttContainer = findViewById(R.id.moreOttContainer);
        ottEmptyContainer = findViewById(R.id.ottEmptyContainer);
        ottActiveBadge = findViewById(R.id.ottActiveBadge);
        txtActiveOttBadge = findViewById(R.id.txtActiveOttBadge);
        txtOttEmptyTitle = findViewById(R.id.txtOttEmptyTitle);
        btnBackToPlatforms = findViewById(R.id.btnBackToPlatforms);

        cardOttNetflix = findViewById(R.id.cardOttNetflix);
        cardOttPrime = findViewById(R.id.cardOttPrime);
        cardOttJioHotstar = findViewById(R.id.cardOttJioHotstar);
        cardOttAppleTv = findViewById(R.id.cardOttAppleTv);
        cardOttSonyLiv = findViewById(R.id.cardOttSonyLiv);

        txtCountNetflix = findViewById(R.id.txtCountNetflix);
        txtCountPrime = findViewById(R.id.txtCountPrime);
        txtCountJioHotstar = findViewById(R.id.txtCountJioHotstar);
        txtCountAppleTv = findViewById(R.id.txtCountAppleTv);
        txtCountSonyLiv = findViewById(R.id.txtCountSonyLiv);

        setupOttCard(cardOttNetflix, "netflix", "NETFLIX");
        setupOttCard(cardOttPrime, "prime", "PRIME VIDEO");
        setupOttCard(cardOttJioHotstar, "jiohotstar", "JIOHOTSTAR");
        setupOttCard(cardOttAppleTv, "appletv", "APPLE TV+");
        setupOttCard(cardOttSonyLiv, "sonyliv", "SONYLIV");

        if (btnBackToPlatforms != null) {
            applyPopFocus(btnBackToPlatforms, 1.08f);
            btnBackToPlatforms.setOnClickListener(v -> returnToOttSelector());
        }
    }

    private void setupOttCard(View card, String ottKey, String ottDisplayName) {
        if (card == null) return;
        card.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                lastFocusedOttCardId = v.getId();
            }
            v.animate()
                    .scaleX(hasFocus ? 1.075f : 1.0f)
                    .scaleY(hasFocus ? 1.075f : 1.0f)
                    .translationZ(hasFocus ? 28f : 0f)
                    .setDuration(155)
                    .setInterpolator(hasFocus
                            ? new android.view.animation.OvershootInterpolator(1.2f)
                            : new android.view.animation.DecelerateInterpolator())
                    .start();
        });
        card.setOnClickListener(v -> {
            lastFocusedOttCardId = v.getId();
            openOttHub(ottKey, ottDisplayName);
        });
    }

    private void openOttHub(String ottKey, String ottDisplayName) {
        currentTab = "More";
        activeOttKey = ottKey;
        activeOttName = ottDisplayName;
        currentBannerIndex = 0;
        trendingSnappedToTop = false;
        lastClickedSource = "SECTION";
        lastClickedSectionId = "recently_added";
        lastClickedMovieId = -1;
        lastClickedMovieTitle = null;
        lastClickedItemIndex = 0;
        if (mainNestedScrollView != null) {
            mainNestedScrollView.scrollTo(0, 0);
        }
        loadContent(true);
    }

    private void returnToOttSelector() {
        currentTab = "More";
        activeOttKey = null;
        activeOttName = null;
        trendingSnappedToTop = false;
        loadContent(true);
    }

    private void setupTopTab(Button tabBtn, String tabKey) {
        if (tabBtn == null) return;
        tabBtn.setOnFocusChangeListener((v, hasFocus) -> {
            updateTabStyles();
            v.animate()
                    .scaleX(hasFocus ? 1.08f : 1.0f)
                    .scaleY(hasFocus ? 1.08f : 1.0f)
                    .translationZ(hasFocus ? 12f : 0f)
                    .setDuration(140)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
        });
        attachMoreDownKeyHandler(tabBtn);
    }

    private void attachMoreDownKeyHandler(View topBarView) {
        if (topBarView == null) return;
        topBarView.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    && "More".equals(currentTab)) {
                if (activeOttKey == null) {
                    View targetCard = findViewById(lastFocusedOttCardId);
                    if (targetCard == null) targetCard = cardOttNetflix;
                    if (targetCard != null && moreOttContainer != null && moreOttContainer.getVisibility() == View.VISIBLE) {
                        return targetCard.requestFocus();
                    }
                } else if (mainNestedScrollView != null && mainNestedScrollView.getVisibility() == View.VISIBLE) {
                    return focusFirstItemOfFirstSection();
                }
            }
            return false;
        });
    }

    private void applyPopFocus(View view, float popScale) {
        if (view == null) return;
        view.setOnFocusChangeListener((v, hasFocus) -> v.animate()
                .scaleX(hasFocus ? popScale : 1.0f)
                .scaleY(hasFocus ? popScale : 1.0f)
                .translationZ(hasFocus ? 16f : 0f)
                .setDuration(140)
                .setInterpolator(hasFocus
                        ? new android.view.animation.OvershootInterpolator(1.3f)
                        : new android.view.animation.DecelerateInterpolator())
                .start());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent != null && intent.hasExtra("scan_server")) {
            String serverUrl = intent.getStringExtra("scan_server");
            if (serverUrl != null && !serverUrl.trim().isEmpty()) {
                prefs.edit().putString("server_url", serverUrl).apply();
                startMediaScan(serverUrl);
            }
        }
    }

    private void setupTabs() {
        if (tabHome != null) tabHome.setOnClickListener(v -> switchTab("Home"));
        if (tabMore != null) tabMore.setOnClickListener(v -> switchTab("More"));
    }

    private void switchTab(String targetTab) {
        if (targetTab == null) return;
        currentTab = targetTab;
        activeOttKey = null;
        activeOttName = null;
        trendingSnappedToTop = false;
        currentBannerIndex = 0;
        lastClickedSource = "HERO";
        if (mainNestedScrollView != null) {
            mainNestedScrollView.scrollTo(0, 0);
        }
        loadContent(false);
    }

    private void updateTabStyles() {
        boolean isHomeActive = !"More".equals(currentTab);
        if (tabHome != null) {
            tabHome.setBackgroundResource(R.drawable.button_focus_selector);
            int colorRes = tabHome.hasFocus()
                    ? R.color.white
                    : (isHomeActive ? R.color.text_secondary : R.color.text_muted);
            tabHome.setTextColor(ContextCompat.getColor(this, colorRes));
        }
        if (tabMore != null) {
            tabMore.setBackgroundResource(R.drawable.button_focus_selector);
            int colorRes = tabMore.hasFocus()
                    ? R.color.white
                    : (!isHomeActive ? R.color.text_secondary : R.color.text_muted);
            tabMore.setTextColor(ContextCompat.getColor(this, colorRes));
        }
    }

    private void loadGenresFilter() {
        List<String> genres = dbHelper.getDistinctGenres();
        if (!genres.contains("All")) {
            genres.add(0, "All");
        }
        genreAdapter = new GenreAdapter(this, genres, genre -> {
            selectedGenre = genre;
            filterByGenre(genre);
        });
        recyclerGenreFilter.setAdapter(genreAdapter);
        filterByGenre(selectedGenre);
    }

    private void filterByGenre(String genre) {
        if (recyclerSections != null) recyclerSections.setVisibility(View.GONE);
        if (singleRowHeaderContainer != null) singleRowHeaderContainer.setVisibility(View.VISIBLE);
        if (recyclerMovies != null) recyclerMovies.setVisibility(View.VISIBLE);

        List<Movie> movies;
        if ("All".equalsIgnoreCase(genre)) {
            movies = dbHelper.getAllMovies();
            txtSectionTitle.setText("All Movies & Shows (" + movies.size() + ")");
        } else {
            movies = dbHelper.getMoviesByGenre(genre);
            txtSectionTitle.setText(genre + " (" + movies.size() + ")");
        }

        movieAdapter.updateMovies(movies);
        if (!movies.isEmpty()) {
            onMovieFocused(movies.get(0));
        }
    }

    private void loadContent() {
        loadContent(true);
    }

    private void loadContent(boolean restoreFocus) {
        updateTabStyles();

        boolean isMoreTab = "More".equals(currentTab);
        boolean isOttPickerMode = isMoreTab && activeOttKey == null;
        boolean isOttHubMode = isMoreTab && activeOttKey != null;

        List<Movie> all = dbHelper.getAllMovies();
        updateOttCardCounts(all);

        // Mode 1: MORE tab 5-OTT horizontal poster picker
        if (isOttPickerMode) {
            bannerHandler.removeCallbacks(bannerSlideRunnable);
            if (ottActiveBadge != null) ottActiveBadge.setVisibility(View.GONE);
            if (mainNestedScrollView != null) mainNestedScrollView.setVisibility(View.GONE);
            if (ottEmptyContainer != null) ottEmptyContainer.setVisibility(View.GONE);
            if (moreOttContainer != null) moreOttContainer.setVisibility(View.VISIBLE);

            int downTarget = lastFocusedOttCardId;
            if (tabHome != null) tabHome.setNextFocusDownId(downTarget);
            if (tabMore != null) tabMore.setNextFocusDownId(downTarget);
            View btnScan = findViewById(R.id.btnScanUsb);
            if (btnScan != null) btnScan.setNextFocusDownId(downTarget);
            View btnServ = findViewById(R.id.btnServer);
            if (btnServ != null) btnServ.setNextFocusDownId(downTarget);

            if (restoreFocus) {
                View targetCard = findViewById(lastFocusedOttCardId);
                if (targetCard == null) targetCard = cardOttNetflix;
                final View focusTarget = targetCard;
                if (focusTarget != null) {
                    focusTarget.post(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            focusTarget.requestFocus();
                        }
                    });
                }
            }
            return;
        }

        // Mode 2 (OTT Hub) & Mode 3 (HOME): Full Home experience (Hero + all rows & categories)
        if (moreOttContainer != null) moreOttContainer.setVisibility(View.GONE);
        if (ottActiveBadge != null) {
            ottActiveBadge.setVisibility(isOttHubMode ? View.VISIBLE : View.GONE);
        }
        if (txtActiveOttBadge != null && isOttHubMode && activeOttName != null) {
            txtActiveOttBadge.setText(activeOttName);
        }

        List<Movie> scopedAll;
        List<Movie> scopedRecentlyAdded;
        List<Movie> scopedContinueWatching;

        if (isOttHubMode) {
            scopedAll = filterMoviesByOtt(all, activeOttKey);
            scopedRecentlyAdded = filterMoviesByOtt(dbHelper.getRecentlyAddedMovies(), activeOttKey);
            scopedContinueWatching = filterMoviesByOtt(dbHelper.getContinueWatching(), activeOttKey);
        } else {
            scopedAll = all;
            scopedRecentlyAdded = dbHelper.getRecentlyAddedMovies();
            scopedContinueWatching = dbHelper.getContinueWatching();
        }

        // Empty OTT library state
        if (isOttHubMode && scopedAll.isEmpty()) {
            bannerHandler.removeCallbacks(bannerSlideRunnable);
            if (mainNestedScrollView != null) mainNestedScrollView.setVisibility(View.GONE);
            if (ottEmptyContainer != null) ottEmptyContainer.setVisibility(View.VISIBLE);
            if (txtOttEmptyTitle != null) {
                String label = activeOttName != null ? activeOttName : "this platform";
                txtOttEmptyTitle.setText("No " + label + " titles in your library yet");
            }
            if (tabHome != null) tabHome.setNextFocusDownId(R.id.btnBackToPlatforms);
            if (tabMore != null) tabMore.setNextFocusDownId(R.id.btnBackToPlatforms);
            View btnScan = findViewById(R.id.btnScanUsb);
            if (btnScan != null) btnScan.setNextFocusDownId(R.id.btnBackToPlatforms);
            View btnServ = findViewById(R.id.btnServer);
            if (btnServ != null) btnServ.setNextFocusDownId(R.id.btnBackToPlatforms);
            if (btnBackToPlatforms != null) {
                btnBackToPlatforms.post(() -> {
                    if (!isFinishing() && !isDestroyed()) btnBackToPlatforms.requestFocus();
                });
            }
            return;
        }

        // Empty HOME library state (when no real files exist on connected storage — NEVER show stale cached hero/posters!)
        if (!isOttHubMode && scopedAll.isEmpty()) {
            bannerHandler.removeCallbacks(bannerSlideRunnable);
            this.bannerMovies = new ArrayList<>();
            this.currentSpotlightMovie = null;
            if (heroBackdrop != null) heroBackdrop.setImageResource(R.color.bg_dark);
            if (heroLogo != null) {
                heroLogo.setImageDrawable(null);
                heroLogo.setVisibility(View.GONE);
            }
            if (heroMetaLine1 != null) heroMetaLine1.setText("");
            if (heroGenreLine != null) heroGenreLine.setText("");
            if (sectionAdapter != null) sectionAdapter.updateSections(new ArrayList<>());
            if (ottEmptyContainer != null) ottEmptyContainer.setVisibility(View.GONE);
            if (mainNestedScrollView != null) mainNestedScrollView.setVisibility(View.GONE);
            if (emptyLibraryContainer != null) emptyLibraryContainer.setVisibility(View.VISIBLE);

            if (tabHome != null) tabHome.setNextFocusDownId(R.id.btnEmptyScanHdd);
            View btnScan = findViewById(R.id.btnScanUsb);
            if (btnScan != null) btnScan.setNextFocusDownId(R.id.btnEmptyScanHdd);
            View btnServ = findViewById(R.id.btnServer);
            if (btnServ != null) btnServ.setNextFocusDownId(R.id.btnEmptyScanHdd);
            if (btnEmptyScanHdd != null && restoreFocus) {
                btnEmptyScanHdd.post(() -> {
                    if (!isFinishing() && !isDestroyed() && btnEmptyScanHdd != null) {
                        btnEmptyScanHdd.requestFocus();
                    }
                });
            }
            return;
        }

        if (emptyLibraryContainer != null) emptyLibraryContainer.setVisibility(View.GONE);
        if (ottEmptyContainer != null) ottEmptyContainer.setVisibility(View.GONE);
        if (mainNestedScrollView != null) mainNestedScrollView.setVisibility(View.VISIBLE);

        // Hero Banner is shown on HOME, hidden inside OTT Hub per user request
        if (heroCard != null) {
            if (isOttHubMode) {
                bannerHandler.removeCallbacks(bannerSlideRunnable);
                heroCard.setVisibility(View.GONE);
            } else {
                heroCard.setVisibility(View.VISIBLE);
                heroCard.setNextFocusUpId(R.id.tabHome);
            }
        }

        // 1. Hero Banner (6 slides): Fusion of Newly Added & Top Trending titles (HOME only)
        if (!isOttHubMode) {
            this.bannerMovies = buildTrendingAndNewFusion(scopedRecentlyAdded, scopedAll, 6);
        }

        // 2. Build full Home sections (scoped to active OTT when in OTT Hub):
        // Recently Added (strict newest-added-first) -> Continue Watching -> Trending & Newly Added (fusion) -> TV Shows -> Genres -> Collections -> Language -> All (A-Z)
        List<MovieSection> sections = new ArrayList<>();

        if (scopedRecentlyAdded != null && !scopedRecentlyAdded.isEmpty()) {
            sections.add(new MovieSection("recently_added", "Recently Added", "Newest additions to your library", "", scopedRecentlyAdded));
        }

        if (scopedContinueWatching != null && !scopedContinueWatching.isEmpty()) {
            sections.add(new MovieSection("continue_watching", "Continue Watching", "Pick up where you left off", "", scopedContinueWatching));
        }

        List<Movie> moviesOnlyAll = new ArrayList<>();
        for (Movie m : scopedAll) {
            if (!m.isTvShow() && !"TV Shows".equalsIgnoreCase(m.getCategory())) {
                moviesOnlyAll.add(m);
            }
        }
        if (moviesOnlyAll.isEmpty()) {
            moviesOnlyAll.addAll(scopedAll);
        }
        List<Movie> recentMoviesOnly = new ArrayList<>();
        if (scopedRecentlyAdded != null) {
            for (Movie m : scopedRecentlyAdded) {
                if (!m.isTvShow() && !"TV Shows".equalsIgnoreCase(m.getCategory())) {
                    recentMoviesOnly.add(m);
                }
            }
        }
        if (recentMoviesOnly.isEmpty() && scopedRecentlyAdded != null) {
            recentMoviesOnly.addAll(scopedRecentlyAdded);
        }
        List<Movie> fusedTrendingAndNew = buildTrendingAndNewFusion(recentMoviesOnly, moviesOnlyAll, 16);
        if (!fusedTrendingAndNew.isEmpty()) {
            sections.add(new MovieSection("trending", "Trending & Newly Added", "Trending hits & freshly added movies", "", fusedTrendingAndNew));
        }

        sections.addAll(MovieCategorizer.generateCategoriesAndCollections(scopedAll));

        float density = getResources().getDisplayMetrics().density;
        if (recyclerSections != null && recyclerSections.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams) {
            android.view.ViewGroup.MarginLayoutParams lp = (android.view.ViewGroup.MarginLayoutParams) recyclerSections.getLayoutParams();
            int targetMarginTop = Math.round((isOttHubMode ? 0f : 10f) * density);
            if (lp.topMargin != targetMarginTop) {
                lp.topMargin = targetMarginTop;
                recyclerSections.setLayoutParams(lp);
            }
        }
        if (mainScrollContent != null) {
            int bottomPadDp = isOttHubMode
                    ? (sections.size() <= 1 ? 260 : 12)
                    : (sections.size() == 2 ? 260 : 6);
            int bottomPadPx = Math.round(bottomPadDp * density);
            mainScrollContent.setPadding(
                    mainScrollContent.getPaddingLeft(),
                    mainScrollContent.getPaddingTop(),
                    mainScrollContent.getPaddingRight(),
                    bottomPadPx);
        }
        if (singleRowHeaderContainer != null) singleRowHeaderContainer.setVisibility(View.GONE);
        if (recyclerMovies != null) recyclerMovies.setVisibility(View.GONE);
        if (recyclerSections != null) {
            recyclerSections.setVisibility(View.VISIBLE);
            sectionAdapter.setFirstRowNextFocusUpId(isOttHubMode ? R.id.tabMore : R.id.heroCard);
            if (restoreFocus && !isFirstLaunch && "SECTION".equals(lastClickedSource)) {
                int targetSec = findSectionIndexInList(sections, lastClickedSectionId);
                if (targetSec >= 0) {
                    int targetItem = findMovieIndexInList(sections.get(targetSec).getMovies(), lastClickedMovieId, lastClickedMovieTitle, lastClickedItemIndex);
                    sectionAdapter.setPendingHorizontalScroll(targetSec, targetItem);
                }
            }
            sectionAdapter.updateSections(sections);
        }

        int downTargetId = isOttHubMode ? R.id.recyclerSections : R.id.heroCard;
        if (tabHome != null) tabHome.setNextFocusDownId(downTargetId);
        if (tabMore != null) tabMore.setNextFocusDownId(downTargetId);
        View btnScan = findViewById(R.id.btnScanUsb);
        if (btnScan != null) btnScan.setNextFocusDownId(downTargetId);
        View btnServ = findViewById(R.id.btnServer);
        if (btnServ != null) btnServ.setNextFocusDownId(downTargetId);

        if (isOttHubMode) {
            if (restoreFocus) {
                restoreLastSelectionFocus();
            }
            return;
        }

        // Start Banner auto-slide with top movies
        if (!this.bannerMovies.isEmpty()) {
            if (currentBannerIndex >= this.bannerMovies.size()) currentBannerIndex = 0;
            updateHeroBanner(this.bannerMovies.get(currentBannerIndex), currentBannerIndex);
            bannerHandler.removeCallbacks(bannerSlideRunnable);
            if (isFirstLaunch && heroCard != null) {
                heroCard.post(() -> {
                    if (!isFinishing() && !isDestroyed() && heroCard != null) {
                        heroCard.requestFocus();
                    }
                });
            } else if (restoreFocus && !isFirstLaunch) {
                restoreLastSelectionFocus();
                if (!"HERO".equals(lastClickedSource) && this.bannerMovies.size() > 1) {
                    bannerHandler.postDelayed(bannerSlideRunnable, 5000);
                }
            } else if ((heroCard == null || !heroCard.hasFocus()) && this.bannerMovies.size() > 1) {
                bannerHandler.postDelayed(bannerSlideRunnable, 5000);
            }
        } else if (restoreFocus && !isFirstLaunch) {
            restoreLastSelectionFocus();
        }
    }

    /**
     * Builds a balanced interleaved fusion of Newly Added titles (strictly newest added_at first)
     * and Trending titles (top-rated & recent releases), deduplicated cleanly.
     */
    private List<Movie> buildTrendingAndNewFusion(List<Movie> newlyAdded, List<Movie> candidatePool, int maxCount) {
        List<Movie> result = new ArrayList<>();
        if (maxCount <= 0) return result;

        List<Movie> newest = newlyAdded != null ? new ArrayList<>(newlyAdded) : new ArrayList<>();
        List<Movie> trending = candidatePool != null ? new ArrayList<>(candidatePool) : new ArrayList<>();
        java.util.Collections.sort(trending, (a, b) -> {
            int rCmp = Double.compare(b.getRating(), a.getRating());
            if (rCmp != 0) return rCmp;
            int yCmp = Integer.compare(parseReleaseYearSafe(b.getYear()), parseReleaseYearSafe(a.getYear()));
            if (yCmp != 0) return yCmp;
            int tCmp = Long.compare(b.getAddedAtMs(), a.getAddedAtMs());
            return tCmp != 0 ? tCmp : Long.compare(b.getId(), a.getId());
        });

        java.util.Set<String> seenKeys = new java.util.HashSet<>();
        int ni = 0;
        int ti = 0;
        boolean pickNewNext = true;

        while (result.size() < maxCount && (ni < newest.size() || ti < trending.size())) {
            Movie picked = null;
            if (pickNewNext) {
                while (ni < newest.size()) {
                    Movie cand = newest.get(ni++);
                    String key = fusionDedupKey(cand);
                    if (key != null && seenKeys.add(key)) {
                        picked = cand;
                        break;
                    }
                }
            } else {
                while (ti < trending.size()) {
                    Movie cand = trending.get(ti++);
                    String key = fusionDedupKey(cand);
                    if (key != null && seenKeys.add(key)) {
                        picked = cand;
                        break;
                    }
                }
            }
            if (picked != null) {
                result.add(picked);
            }
            pickNewNext = !pickNewNext;
        }
        return result;
    }

    private String fusionDedupKey(Movie m) {
        if (m == null) return null;
        if (m.getId() > 0) return "id:" + m.getId();
        if (m.getOriginalFileName() != null && !m.getOriginalFileName().isEmpty()) {
            return "file:" + m.getOriginalFileName().toLowerCase(Locale.ROOT);
        }
        return "title:" + m.getTitle().toLowerCase(Locale.ROOT);
    }

    private int parseReleaseYearSafe(String yearStr) {
        if (yearStr == null || yearStr.length() < 4) return 0;
        try {
            return Integer.parseInt(yearStr.trim().substring(0, 4));
        } catch (Exception e) {
            return 0;
        }
    }

    private List<Movie> filterMoviesByOtt(List<Movie> source, String ottKey) {
        List<Movie> filtered = new ArrayList<>();
        if (source == null || ottKey == null) return filtered;
        for (Movie m : source) {
            if (m != null && m.isOnOtt(ottKey)) {
                filtered.add(m);
            }
        }
        return filtered;
    }

    private void updateOttCardCounts(List<Movie> allMovies) {
        setOttCountLabel(txtCountNetflix, countForOtt(allMovies, "netflix"));
        setOttCountLabel(txtCountPrime, countForOtt(allMovies, "prime"));
        setOttCountLabel(txtCountJioHotstar, countForOtt(allMovies, "jiohotstar"));
        setOttCountLabel(txtCountAppleTv, countForOtt(allMovies, "appletv"));
        setOttCountLabel(txtCountSonyLiv, countForOtt(allMovies, "sonyliv"));
    }

    private int countForOtt(List<Movie> list, String ottKey) {
        int c = 0;
        if (list == null) return 0;
        for (Movie m : list) {
            if (m != null && m.isOnOtt(ottKey)) c++;
        }
        return c;
    }

    private void setOttCountLabel(TextView tv, int count) {
        if (tv == null) return;
        if (count > 0) {
            tv.setText(count + (count == 1 ? " Title" : " Titles"));
        } else {
            tv.setText(ottBackfillRunning ? "Syncing..." : "0 Titles");
        }
    }

    private void syncMissingOttProvidersInBackground() {
        if (ottBackfillRunning) return;
        List<Movie> all = dbHelper.getAllMovies();
        List<Movie> missing = new ArrayList<>();
        for (Movie m : all) {
            if (m.getRawOttProviders() == null) {
                missing.add(m);
            }
        }
        if (missing.isEmpty()) return;

        ottBackfillRunning = true;
        updateOttCardCounts(all);
        final java.util.concurrent.atomic.AtomicInteger remaining = new java.util.concurrent.atomic.AtomicInteger(missing.size());
        for (Movie movie : missing) {
            ottSyncExecutor.execute(() -> {
                try {
                    if (isFinishing() || isDestroyed()) return;
                    String providers = com.streamvault.tv.tmdb.TmdbScraper.fetchOttProvidersForMovie(movie);
                    if (providers != null) {
                        dbHelper.updateMovieOttProviders(movie.getId(), providers);
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            updateOttCardCounts(dbHelper.getAllMovies());
                        });
                    }
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        ottBackfillRunning = false;
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            updateOttCardCounts(dbHelper.getAllMovies());
                            if ("More".equals(currentTab) && activeOttKey != null) {
                                loadContent(true);
                            }
                        });
                    }
                }
            });
        }
    }

    private int findSectionIndexInList(List<MovieSection> list, String sectionId) {
        if (list == null || sectionId == null) return -1;
        for (int i = 0; i < list.size(); i++) {
            if (sectionId.equals(list.get(i).getId())) return i;
        }
        return -1;
    }

    private int findMovieIndexInList(List<Movie> movies, long movieId, String title, int fallbackIdx) {
        if (movies == null || movies.isEmpty()) return 0;
        if (movieId > 0) {
            for (int i = 0; i < movies.size(); i++) {
                if (movies.get(i).getId() == movieId) return i;
            }
        }
        if (title != null && !title.isEmpty()) {
            for (int i = 0; i < movies.size(); i++) {
                if (title.equalsIgnoreCase(movies.get(i).getTitle())) return i;
            }
        }
        return Math.max(0, Math.min(fallbackIdx, movies.size() - 1));
    }

    private void restoreLastSelectionFocus() {
        if ("HERO".equals(lastClickedSource)) {
            if (heroCard != null) {
                heroCard.post(() -> {
                    if (!isFinishing() && !isDestroyed() && heroCard != null) {
                        if (mainNestedScrollView != null) {
                            mainNestedScrollView.scrollTo(0, 0);
                        }
                        heroCard.requestFocus();
                    }
                });
                heroCard.postDelayed(() -> {
                    if (!isFinishing() && !isDestroyed() && heroCard != null && !heroCard.hasFocus()
                            && "HERO".equals(lastClickedSource)) {
                        if (mainNestedScrollView != null) {
                            mainNestedScrollView.scrollTo(0, 0);
                        }
                        heroCard.requestFocus();
                    }
                }, 120);
            }
            return;
        }

        if ("SECTION".equals(lastClickedSource) && recyclerSections != null && sectionAdapter != null) {
            final int secIdx = sectionAdapter.findSectionIndexById(lastClickedSectionId);
            if (secIdx >= 0) {
                final int itemIdx = sectionAdapter.findMovieIndexInSection(secIdx, lastClickedMovieId, lastClickedMovieTitle, lastClickedItemIndex);
                recyclerSections.post(() -> focusSectionItemWithRetry(secIdx, itemIdx, 0));
                return;
            }
        }

        if ("More".equals(currentTab)) {
            if (activeOttKey != null && recyclerSections != null && sectionAdapter != null && sectionAdapter.getItemCount() > 0) {
                recyclerSections.post(() -> focusSectionItemWithRetry(0, 0, 0));
                return;
            }
            if (tabMore != null) {
                tabMore.post(() -> {
                    if (!isFinishing() && !isDestroyed() && tabMore != null) {
                        tabMore.requestFocus();
                    }
                });
            }
            return;
        }

        if (heroCard != null) {
            heroCard.post(() -> {
                if (!isFinishing() && !isDestroyed() && heroCard != null) {
                    if (mainNestedScrollView != null) {
                        mainNestedScrollView.scrollTo(0, 0);
                    }
                    heroCard.requestFocus();
                }
            });
        }
    }

    private void focusSectionItemWithRetry(int secIdx, int itemIdx, int attempt) {
        if (isFinishing() || isDestroyed() || recyclerSections == null) return;
        RecyclerView.ViewHolder secVh = recyclerSections.findViewHolderForAdapterPosition(secIdx);
        if (secVh instanceof SectionAdapter.ViewHolder) {
            RecyclerView innerRv = ((SectionAdapter.ViewHolder) secVh).recyclerMovies;
            if (innerRv != null) {
                RecyclerView.ViewHolder movieVh = innerRv.findViewHolderForAdapterPosition(itemIdx);
                if (movieVh != null && movieVh.itemView != null) {
                    movieVh.itemView.requestFocus();
                    if (secIdx == 0 && !trendingSnappedToTop && mainNestedScrollView != null) {
                        mainNestedScrollView.post(() -> {
                            if (mainNestedScrollView != null) mainNestedScrollView.scrollTo(0, 0);
                        });
                    }
                    // Safety re-verify after any pending RecyclerView layout pass settles
                    final View targetView = movieVh.itemView;
                    innerRv.postDelayed(() -> {
                        if (!isFinishing() && !isDestroyed() && !targetView.hasFocus()
                                && "SECTION".equals(lastClickedSource)) {
                            RecyclerView.ViewHolder freshSec = recyclerSections.findViewHolderForAdapterPosition(secIdx);
                            if (freshSec instanceof SectionAdapter.ViewHolder && ((SectionAdapter.ViewHolder) freshSec).recyclerMovies != null) {
                                RecyclerView.ViewHolder freshItem = ((SectionAdapter.ViewHolder) freshSec).recyclerMovies.findViewHolderForAdapterPosition(itemIdx);
                                if (freshItem != null && freshItem.itemView != null) {
                                    freshItem.itemView.requestFocus();
                                }
                            }
                        }
                    }, 120);
                    return;
                }
                innerRv.scrollToPosition(itemIdx);
            }
        }
        if (attempt < 12) {
            recyclerSections.postDelayed(() -> focusSectionItemWithRetry(secIdx, itemIdx, attempt + 1), 35);
        }
    }

    private boolean focusFirstItemOfFirstSection() {
        if (recyclerSections == null) return false;
        RecyclerView.ViewHolder secVh = recyclerSections.findViewHolderForAdapterPosition(0);
        if (secVh instanceof SectionAdapter.ViewHolder) {
            RecyclerView innerRv = ((SectionAdapter.ViewHolder) secVh).recyclerMovies;
            if (innerRv != null && innerRv.getAdapter() != null && innerRv.getAdapter().getItemCount() > 0) {
                RecyclerView.ViewHolder firstVh = innerRv.findViewHolderForAdapterPosition(0);
                if (firstVh != null && firstVh.itemView != null) {
                    innerRv.smoothScrollToPosition(0);
                    return firstVh.itemView.requestFocus();
                }
                innerRv.scrollToPosition(0);
                innerRv.post(() -> {
                    RecyclerView.ViewHolder vh = innerRv.findViewHolderForAdapterPosition(0);
                    if (vh != null && vh.itemView != null) {
                        vh.itemView.requestFocus();
                    }
                });
                return true;
            }
        }
        return false;
    }

    private void pulseHeroChevron(View chevron) {
        if (chevron == null) return;
        chevron.animate().cancel();
        chevron.setScaleX(1.25f);
        chevron.setScaleY(1.25f);
        chevron.setAlpha(1.0f);
        chevron.animate().scaleX(1.0f).scaleY(1.0f).alpha(0.75f).setDuration(180).start();
    }

    private void updateHeroBanner(Movie movie, int dotIndex) {
        if (movie == null || isFinishing() || isDestroyed()) return;
        this.currentSpotlightMovie = movie;

        // Smooth subject- & face-aware backdrop framing inside heroCard
        if (movie.getBackdropUrl() != null && !movie.getBackdropUrl().isEmpty()) {
            Glide.with(this)
                    .load(movie.getBackdropUrl())
                    .transform(new com.streamvault.tv.ui.SmartSubjectCropTransformation())
                    .transition(DrawableTransitionOptions.withCrossFade(350))
                    .placeholder(R.color.bg_dark)
                    .into(heroBackdrop);
        }

        // ClearLogo ONLY: Text title is NEVER shown per user request
        if (heroTitle != null) {
            heroTitle.setVisibility(View.GONE);
        }

        if (movie.getLogoUrl() != null && !movie.getLogoUrl().isEmpty()) {
            Glide.with(this)
                    .load(movie.getLogoUrl())
                    .listener(new com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>() {
                        @Override
                        public boolean onLoadFailed(com.bumptech.glide.load.engine.GlideException e, Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, boolean isFirstResource) {
                            if (heroLogo != null) heroLogo.setVisibility(View.GONE);
                            return false;
                        }

                        @Override
                        public boolean onResourceReady(android.graphics.drawable.Drawable resource, Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, com.bumptech.glide.load.DataSource dataSource, boolean isFirstResource) {
                            if (heroLogo != null) heroLogo.setVisibility(View.VISIBLE);
                            return false;
                        }
                    })
                    .into(heroLogo);
        } else {
            if (heroLogo != null) heroLogo.setVisibility(View.GONE);
        }

        // Line 1: Year • Age rated • play time • available languages
        if (heroMetaLine1 != null) {
            StringBuilder sb = new StringBuilder();
            sb.append(movie.getYear());
            sb.append(" • ").append(movie.getAgeRating());
            String runtime = movie.getFormattedRuntime();
            if (!runtime.isEmpty()) {
                sb.append(" • ").append(runtime);
            }
            sb.append(" • ").append(movie.getLanguage());
            heroMetaLine1.setText(sb.toString());
        }

        // Line 2: Genre
        if (heroGenreLine != null) {
            heroGenreLine.setText(movie.getGenres());
        }

        // Bottom Center Dots: show exact count of slides in current banner (hide if <= 1)
        int slideCount = Math.min(6, Math.max(0, bannerMovies.size()));
        int activeIndex = slideCount > 0 ? (dotIndex % slideCount) : 0;
        for (int i = 0; i < 6; i++) {
            if (heroDots[i] != null) {
                if (slideCount > 1 && i < slideCount) {
                    heroDots[i].setVisibility(View.VISIBLE);
                    heroDots[i].setImageResource(i == activeIndex ? R.drawable.dot_active : R.drawable.dot_inactive);
                } else {
                    heroDots[i].setVisibility(View.GONE);
                }
            }
        }
        if (heroCard != null && heroCard.hasFocus()) {
            float arrowAlpha = slideCount > 1 ? 0.85f : 0.0f;
            if (heroChevronLeft != null) heroChevronLeft.setAlpha(arrowAlpha);
            if (heroChevronRight != null) heroChevronRight.setAlpha(arrowAlpha);
        }
    }

    @Override
    public void onViewAllClicked(MovieSection section) {
        if (section == null) return;
        Intent intent = new Intent(this, CategoryActivity.class);
        intent.putExtra("section", section);
        startActivity(intent);
    }

    @Override
    public void onMovieFocused(Movie movie) {
        // Selection scaling with 3D elevation is handled in MovieAdapter with no border
    }

    @Override
    public void onSectionMovieFocused(int sectionIndex, MovieSection section, Movie movie) {
        onMovieFocused(movie);
        if (mainNestedScrollView == null || recyclerSections == null) return;
        final boolean isOttHubMode = "More".equals(currentTab) && activeOttKey != null;
        if (!isOttHubMode && sectionIndex >= 1) {
            trendingSnappedToTop = true;
        }
        final boolean snapRow0ToTop = isOttHubMode || trendingSnappedToTop;
        mainNestedScrollView.post(() -> {
            if (isFinishing() || isDestroyed() || mainNestedScrollView == null || recyclerSections == null) return;
            if (sectionIndex <= 0 && !snapRow0ToTop) {
                if (mainNestedScrollView.getScrollY() != 0) {
                    mainNestedScrollView.smoothScrollTo(0, 0);
                }
            } else {
                RecyclerView.ViewHolder secVh = recyclerSections.findViewHolderForAdapterPosition(Math.max(0, sectionIndex));
                if (secVh != null && secVh.itemView != null) {
                    int targetY = Math.max(0, recyclerSections.getTop() + secVh.itemView.getTop());
                    mainNestedScrollView.smoothScrollTo(0, targetY);
                }
            }
        });
    }

    @Override
    public void onBackPressed() {
        if ("More".equals(currentTab)) {
            if (activeOttKey != null) {
                returnToOttSelector();
                return;
            }
            switchTab("Home");
            if (heroCard != null) {
                heroCard.post(() -> {
                    if (!isFinishing() && !isDestroyed() && heroCard != null) {
                        heroCard.requestFocus();
                    }
                });
            }
            return;
        }
        super.onBackPressed();
    }



    @Override
    protected void onPause() {
        super.onPause();
        if (bannerHandler != null && bannerSlideRunnable != null) {
            bannerHandler.removeCallbacks(bannerSlideRunnable);
        }
    }

    @Override
    public void onSectionMovieClicked(MovieSection section, Movie movie, int positionInRow) {
        if (movie == null) return;
        lastClickedSource = "SECTION";
        lastClickedSectionId = section != null ? section.getId() : null;
        lastClickedMovieId = movie.getId();
        lastClickedMovieTitle = movie.getTitle();
        lastClickedItemIndex = positionInRow;
        onMovieClicked(movie);
    }

    @Override
    public void onMovieClicked(Movie movie) {
        if (movie == null) return;
        Intent intent = new Intent(this, DetailsActivity.class);
        intent.putExtra("movie", movie);
        startActivity(intent);
    }

    private void launchPlayer(Movie movie) {
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("movie", movie);
        intent.putExtra("start_position", movie.getLastPositionMs());
        startActivity(intent);
    }

    private void scanConnectedUsbHdd() {
        scanConnectedUsbHdd(false);
    }

    private void scanConnectedUsbHdd(boolean incrementalOnly) {
        if (isScanning) return;
        isScanning = true;
        if (scanOverlay != null) {
            scanOverlay.setVisibility(View.VISIBLE);
            scanProgressBar.setProgress(0);
            scanStatusText.setText(incrementalOnly
                    ? "Syncing new movies & shows from USB HDD..."
                    : "Discovering movies on USB HDD...");
            scanCountText.setText("");
        }

        MediaScanner scanner = new MediaScanner(this);
        scanner.scanConnectedHdd(null, incrementalOnly, new MediaScanner.ScanListener() {
            @Override
            public void onProgress(String status, int current, int total) {
                if (scanOverlay != null && scanOverlay.getVisibility() == View.VISIBLE) {
                    scanStatusText.setText(status);
                    int progress = total > 0 ? (int) (((float) current / total) * 100) : 0;
                    scanProgressBar.setProgress(progress);
                    scanCountText.setText(current + " / " + total);
                }
            }

            @Override
            public void onComplete(int newMoviesFound) {
                isScanning = false;
                if (isFinishing() || isDestroyed()) return;
                if (scanOverlay != null) {
                    scanOverlay.setVisibility(View.GONE);
                }
                Toast.makeText(MainActivity.this, "Library synced! " + newMoviesFound + " title(s) on HDD.", Toast.LENGTH_LONG).show();
                loadContent();
                com.streamvault.tv.scanner.MovieFolderPackManager.syncAllInBackground(MainActivity.this);
            }

            @Override
            public void onError(String error) {
                isScanning = false;
                if (isFinishing() || isDestroyed()) return;
                if (scanOverlay != null) {
                    scanOverlay.setVisibility(View.GONE);
                }
                // Refresh UI immediately so cleared/deleted movies vanish from screen
                loadContent();
                if (!incrementalOnly) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("USB Scan Notice")
                            .setMessage(error)
                            .setPositiveButton("OK", null)
                            .show();
                }
            }
        });
    }

    private void showServerDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_server_config, null);
        builder.setView(dialogView);

        AlertDialog dialog = builder.create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        EditText editUrl = dialogView.findViewById(R.id.editServerUrl);
        String savedUrl = prefs.getString("server_url", "http://192.168.0.106:8080");
        editUrl.setText(savedUrl);

        dialogView.findViewById(R.id.btnCancelDialog).setOnClickListener(v -> dialog.dismiss());
        dialogView.findViewById(R.id.btnSaveDialog).setOnClickListener(v -> {
            String url = editUrl.getText().toString().trim();
            if (!url.isEmpty()) {
                prefs.edit().putString("server_url", url).apply();
                dialog.dismiss();
                startMediaScan(url);
            }
        });

        dialog.show();
    }

    private void startMediaScan(String serverUrl) {
        if (scanOverlay != null) {
            scanOverlay.setVisibility(View.VISIBLE);
            scanProgressBar.setProgress(0);
            scanStatusText.setText("Connecting to PC at " + serverUrl + " ...");
            scanCountText.setText("");
        }

        MediaScanner scanner = new MediaScanner(this);
        scanner.scanHttpServer(serverUrl, null, new MediaScanner.ScanListener() {
            @Override
            public void onProgress(String status, int current, int total) {
                if (scanOverlay != null && scanOverlay.getVisibility() == View.VISIBLE) {
                    scanStatusText.setText(status);
                    int progress = (int) (((float) current / total) * 100);
                    scanProgressBar.setProgress(progress);
                    scanCountText.setText(current + " / " + total);
                }
            }

            @Override
            public void onComplete(int newMoviesFound) {
                if (isFinishing() || isDestroyed()) return;
                if (scanOverlay != null) {
                    scanOverlay.setVisibility(View.GONE);
                }
                Toast.makeText(MainActivity.this, "Connected! Loaded " + newMoviesFound + " titles from PC.", Toast.LENGTH_LONG).show();
                loadContent();
            }

            @Override
            public void onError(String error) {
                if (isFinishing() || isDestroyed()) return;
                if (scanOverlay != null) {
                    scanOverlay.setVisibility(View.GONE);
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Connection Notice")
                        .setMessage(error + "\n\nMake sure START_DIVA_SERVER.bat is running on your Windows PC.")
                        .setPositiveButton("OK", null)
                        .show();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isFirstLaunch) {
            // Re-verify live files every time user returns to Home so deleted files vanish immediately
            MediaScanner.pruneDeletedMediaSync(this);
            loadContent();
            if (!isScanning && MediaScanner.findActiveContentDirectory(this) != null
                    && MediaScanner.hasUnindexedMediaOnConnectedHdd(this)) {
                scanConnectedUsbHdd(true);
            }
        } else if (bannerHandler != null && bannerSlideRunnable != null && !bannerMovies.isEmpty()
                && (heroCard == null || !heroCard.hasFocus())) {
            bannerHandler.removeCallbacks(bannerSlideRunnable);
            bannerHandler.postDelayed(bannerSlideRunnable, 5000);
        }
        isFirstLaunch = false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        com.streamvault.tv.scanner.MovieFolderPackManager.setOnLibraryUpdatedListener(null);
        if (bannerHandler != null && bannerSlideRunnable != null) {
            bannerHandler.removeCallbacks(bannerSlideRunnable);
        }
        if (usbReceiverRegistered) {
            try {
                unregisterReceiver(usbMediaReceiver);
            } catch (Exception ignored) {}
            usbReceiverRegistered = false;
        }
    }
}
