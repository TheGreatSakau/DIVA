package com.streamvault.tv.scanner;

import android.content.Context;
import android.os.Process;
import android.util.Log;

import com.streamvault.tv.models.CastMember;
import com.streamvault.tv.models.Episode;
import com.streamvault.tv.models.Movie;
import com.streamvault.tv.player.SeekThumbnailManager;
import com.streamvault.tv.storage.LocalMetadataManager;
import com.streamvault.tv.storage.MovieDatabaseHelper;
import com.streamvault.tv.storage.SharedCastStore;
import com.streamvault.tv.storage.UsbPackPaths;
import com.streamvault.tv.tmdb.TmdbScraper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Background pack manager that keeps every movie/show on the USB HDD self-contained:
 *   - On directly writable storage (Android 11+/PC/Emulator): saves in <ContentDir>/...
 *   - On Android 9/10 Sony BRAVIA USB drives: saves directly on the USB HDD inside
 *     <UsbRoot>/Android/data/com.streamvault.tv/files/Content/... (zero internal TV space wasted!).
 *
 *   Phase 0: Migrates any older internal shared_cast cache onto the USB HDD to save bandwidth & TV space.
 *   Phase 1: Ensures complete v4 metadata.json, artwork, and deduplicated shared Cast portraits.
 *   Phase 2: Generates seek-preview thumbnails in priority order:
 *            1) Continue Watching movies -> 2) Recently Added movies -> 3) TV Show episodes.
 */
public class MovieFolderPackManager {

    private static final String TAG = "MovieFolderPackManager";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile java.lang.ref.WeakReference<Runnable> libraryUpdatedListener = null;

    public static void setOnLibraryUpdatedListener(Runnable listener) {
        libraryUpdatedListener = listener != null ? new java.lang.ref.WeakReference<>(listener) : null;
    }

    private static void notifyLibraryUpdated() {
        java.lang.ref.WeakReference<Runnable> ref = libraryUpdatedListener;
        Runnable r = ref != null ? ref.get() : null;
        if (r != null) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
        }
    }

    private static boolean hasExistingArtworkFile(String uriStr) {
        if (uriStr == null || uriStr.trim().isEmpty()) return false;
        if (uriStr.startsWith("file://")) {
            try {
                String p = android.net.Uri.parse(uriStr).getPath();
                if (p == null || p.isEmpty()) return false;
                File f = new File(p);
                return f.exists() && f.isFile() && f.length() > 100;
            } catch (Exception e) {
                return false;
            }
        }
        return false;
    }

    public static void syncAllInBackground(Context context) {
        if (context == null) return;
        if (!RUNNING.compareAndSet(false, true)) {
            return; // Already running
        }

        final Context appCtx = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                MovieDatabaseHelper db = MovieDatabaseHelper.getInstance(appCtx);
                List<Movie> allMovies = db.getAllMovies();
                if (allMovies == null || allMovies.isEmpty()) return;

                // Phase 0: If USB HDD writable storage is available, migrate old internal shared_cast onto USB HDD
                migrateInternalCastToUsbIfNeeded(appCtx, allMovies);

                boolean anyUpdated = false;
                // Phase 1: Ensure complete metadata.json + artwork + ClearLogos + shared Cast portraits on USB HDD
                for (Movie movie : allMovies) {
                    if (movie == null) continue;
                    // Never compete with active 4K playback on the TV for USB HDD I/O or CPU
                    while (SeekThumbnailManager.isPlaybackActive()) {
                        try {
                            Thread.sleep(1500);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    File folder = LocalMetadataManager.getMovieFolderForMovie(movie);
                    if (folder == null || !folder.exists()) continue;

                    boolean posterOk = hasExistingArtworkFile(movie.getPosterUrl());
                    boolean backdropOk = hasExistingArtworkFile(movie.getBackdropUrl());
                    boolean logoOnDisk = LocalMetadataManager.findArtworkAcrossDirs(appCtx, folder, "logo.png", "clearlogo.png") != null;
                    boolean logoOk = logoOnDisk && hasExistingArtworkFile(movie.getLogoUrl());

                    if (posterOk && backdropOk && LocalMetadataManager.hasCompleteLocalMetadataPack(appCtx, folder)) {
                        // Even if pack is complete, if DB row was missing the logo URI that exists on disk, heal DB row!
                        if (logoOnDisk && !logoOk) {
                            LocalMetadataManager.loadCompleteMetadataPack(appCtx, folder, movie);
                            db.insertOrUpdateMovie(movie);
                            anyUpdated = true;
                        }
                        continue;
                    }

                    try {
                        List<CastMember> dbCast = db.loadCastForMovie(movie.getId());
                        if (dbCast != null && !dbCast.isEmpty()) {
                            movie.setCast(dbCast);
                        }

                        boolean needsTmdbRefresh = movie.getCast().isEmpty()
                                || movie.getDirector().isEmpty()
                                || !posterOk
                                || !backdropOk
                                || !logoOnDisk
                                || movie.getOverview() == null || movie.getOverview().trim().isEmpty();

                        if (needsTmdbRefresh) {
                            if (movie.isTvShow() || "TV Shows".equalsIgnoreCase(movie.getCategory())) {
                                TmdbScraper.scrapeTvMetadata(movie, null);
                            } else {
                                TmdbScraper.scrapeMetadata(movie, null);
                            }
                            if (!movie.isTvShow() && movie.getFilePath() != null) {
                                com.streamvault.tv.player.MkvTrackProbe.ProbeResult pr =
                                        com.streamvault.tv.player.MkvTrackProbe.probeLocalMkv(movie.getFilePath());
                                if (pr != null && pr.originalLanguageCode != null && !pr.originalLanguageCode.isEmpty()) {
                                    movie.setLanguage(TmdbScraper.mapLanguageCode(pr.originalLanguageCode));
                                }
                            }
                            MovieCategorizer.enrichMovie(movie);
                        }

                        LocalMetadataManager.saveCompleteMetadataPack(appCtx, folder, movie);
                        db.insertOrUpdateMovie(movie);
                        anyUpdated = true;
                    } catch (Throwable t) {
                        Log.w(TAG, "Metadata pack sync error for " + movie.getTitle() + ": " + t.getMessage());
                    }
                }

                if (anyUpdated) {
                    notifyLibraryUpdated();
                }

                // NOTE: Heavy 4K MKV MediaMetadataRetriever decoding is intentionally NOT run on the TV
                // so MediaTek hardware video decoders (media.codec / media.extractor) and RAM stay 100% free
                // for smooth DIVA & YouTube playback. Pre-generated seek_thumbs/ placed in movie folders
                // (e.g. from PC) are loaded automatically in <2ms during scrubbing.
            } catch (Throwable t) {
                Log.w(TAG, "MovieFolderPackManager error: " + t.getMessage());
            } finally {
                RUNNING.set(false);
            }
        });
    }

    /**
     * Moves any previously cached internal shared_cast & old internal seek_thumbs off TV internal
     * storage onto the USB HDD's writable storage directory to free TV storage & avoid re-downloads.
     */
    private static void migrateInternalCastToUsbIfNeeded(Context appCtx, List<Movie> movies) {
        try {
            File sampleFolder = null;
            for (Movie m : movies) {
                File f = LocalMetadataManager.getMovieFolderForMovie(m);
                if (f != null && f.exists()) {
                    sampleFolder = f;
                    break;
                }
            }
            if (sampleFolder == null) return;

            File targetCastDir = UsbPackPaths.resolveWritableSharedCastDir(appCtx, sampleFolder);
            File internalCastDir = new File(appCtx.getFilesDir(), "shared_cast");
            if (targetCastDir != null
                    && !targetCastDir.getAbsolutePath().startsWith(appCtx.getFilesDir().getAbsolutePath())
                    && internalCastDir.exists() && internalCastDir.isDirectory()) {
                File[] files = internalCastDir.listFiles();
                if (files != null) {
                    for (File src : files) {
                        if (!src.isFile() || src.length() <= 0) continue;
                        File dst = new File(targetCastDir, src.getName());
                        if (!dst.exists() || dst.length() <= 0) {
                            copyFile(src, dst);
                        }
                    }
                }
                deleteRecursive(internalCastDir);
                Log.i(TAG, "Migrated shared_cast onto USB HDD: " + targetCastDir.getAbsolutePath());
            }

            // Free old TV-internal metadata/ & seek_thumbs/ if USB HDD storage is writable
            File usbAppFiles = UsbPackPaths.findMatchingUsbAppFilesDir(appCtx, sampleFolder);
            if (usbAppFiles != null) {
                File oldInternalMeta = new File(appCtx.getFilesDir(), "metadata");
                if (oldInternalMeta.exists()) deleteRecursive(oldInternalMeta);
                File oldInternalThumbs = new File(appCtx.getFilesDir(), SeekThumbnailManager.SEEK_THUMBS_DIR);
                if (oldInternalThumbs.exists()) deleteRecursive(oldInternalThumbs);
            }
        } catch (Throwable t) {
            Log.w(TAG, "USB migration check skipped: " + t.getMessage());
        }
    }

    private static void copyFile(File src, File dst) {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
        } catch (Throwable t) {
            try { dst.delete(); } catch (Exception ignored) {}
        }
    }

    private static void deleteRecursive(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        try { target.delete(); } catch (Exception ignored) {}
    }
}
