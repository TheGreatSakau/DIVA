package com.streamvault.tv.scanner;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import com.streamvault.tv.models.Episode;
import com.streamvault.tv.models.Movie;
import com.streamvault.tv.storage.MovieDatabaseHelper;
import com.streamvault.tv.tmdb.TmdbScraper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MediaScanner {

    public interface ScanListener {
        void onProgress(String status, int current, int total);
        void onComplete(int newMoviesFound);
        void onError(String error);
    }

    private static final List<String> VIDEO_EXTENSIONS = Arrays.asList(
            ".mkv", ".mp4", ".avi", ".mov", ".m4v", ".webm", ".ts", ".iso", ".fdmdownload", ".crdownload", ".part"
    );

    private final Context context;
    private final MovieDatabaseHelper db;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public MediaScanner(Context context) {
        this.context = context;
        this.db = MovieDatabaseHelper.getInstance(context);
    }

    public void scanHttpServer(String serverBaseUrl, String customApiKey, ScanListener listener) {
        executor.execute(() -> {
            try {
                String cleanBase = serverBaseUrl.endsWith("/") ? serverBaseUrl.substring(0, serverBaseUrl.length() - 1) : serverBaseUrl;
                String apiUrl = cleanBase + "/api/movies";

                String jsonStr = fetchUrl(apiUrl);
                if (jsonStr == null) {
                    mainHandler.post(() -> listener.onError("Could not connect to PC server at: " + apiUrl));
                    return;
                }

                JSONObject root = new JSONObject(jsonStr);
                JSONArray array = root.getJSONArray("movies");
                int total = array.length();

                List<JSONObject> movieItems = new ArrayList<>();
                Map<String, List<JSONObject>> showGroups = new LinkedHashMap<>();
                List<JSONObject> extraItems = new ArrayList<>();

                for (int i = 0; i < total; i++) {
                    JSONObject item = array.getJSONObject(i);
                    String relPath = item.optString("path", "").replace('\\', '/');
                    String lowerPath = relPath.toLowerCase();
                    String rawName = item.getString("name");

                    if (lowerPath.contains("tv shows/") || lowerPath.contains("tv show/") || lowerPath.contains("series/")
                            || rawName.matches("(?i).*s\\d{1,2}\\s*e\\d{1,2}.*")) {
                        String showName = null;
                        if (lowerPath.contains("tv shows/")) {
                            int idx = lowerPath.indexOf("tv shows/") + 9;
                            int nextSlash = relPath.indexOf('/', idx);
                            if (nextSlash > idx) {
                                showName = relPath.substring(idx, nextSlash).trim();
                            }
                        } else if (lowerPath.contains("tv show/")) {
                            int idx = lowerPath.indexOf("tv show/") + 8;
                            int nextSlash = relPath.indexOf('/', idx);
                            if (nextSlash > idx) {
                                showName = relPath.substring(idx, nextSlash).trim();
                            }
                        }
                        if (showName == null || showName.isEmpty()) {
                            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)^(.*?)(?:[ ._-]+(?:s\\d{1,2}|season|\\d{1,2}x))").matcher(rawName);
                            if (m.find()) {
                                showName = m.group(1).trim();
                            } else {
                                showName = rawName;
                            }
                        }
                        if (!showGroups.containsKey(showName)) {
                            showGroups.put(showName, new ArrayList<>());
                        }
                        showGroups.get(showName).add(item);
                    } else if (lowerPath.contains("extras/") || lowerPath.contains("extra/")) {
                        extraItems.add(item);
                    } else {
                        movieItems.add(item);
                    }
                }

                java.util.Set<String> validOriginalNames = new java.util.HashSet<>();
                java.util.Set<String> validEpPaths = new java.util.HashSet<>();
                int totalEntities = movieItems.size() + showGroups.size() + extraItems.size();
                int currentProgress = 0;
                int added = 0;

                // 1. Process Movies
                for (JSONObject item : movieItems) {
                    currentProgress++;
                    String fileName = item.getString("name");
                    String streamUrl = item.optString("url", cleanBase + "/stream/" + fileName);
                    boolean isDownloading = item.optBoolean("downloading", false)
                            || fileName.toLowerCase().endsWith(".fdmdownload")
                            || fileName.toLowerCase().endsWith(".crdownload")
                            || fileName.toLowerCase().endsWith(".part");

                    int p = currentProgress;
                    mainHandler.post(() -> listener.onProgress("[Movie] " + fileName, p, totalEntities));

                    Movie movie = new Movie(fileName, streamUrl, streamUrl);
                    movie.setOriginalFileName(fileName);
                    movie.setCategory("Movies");
                    movie.setIsTvShow(false);

                    TmdbScraper.scrapeMetadata(movie, customApiKey);

                    if (item.has("landscape") && !item.getString("landscape").isEmpty()) {
                        movie.setLandscapeUrl(item.getString("landscape"));
                    }
                    if (item.has("backdrop") && !item.getString("backdrop").isEmpty()) {
                        movie.setBackdropUrl(item.getString("backdrop"));
                        if (movie.getLandscapeUrl() == null || movie.getLandscapeUrl().isEmpty()) {
                            movie.setLandscapeUrl(item.getString("backdrop"));
                        }
                    }
                    if (item.has("poster") && !item.getString("poster").isEmpty()) {
                        movie.setPosterUrl(item.getString("poster"));
                    }
                    if (item.has("logo") && !item.getString("logo").isEmpty()) {
                        movie.setLogoUrl(item.getString("logo"));
                    }

                    if (isDownloading) {
                        movie.setResolution("DOWNLOADING • " + movie.getResolution());
                    }

                    // Prefer explicit Matroska container FlagOriginal (0x55AE=1) when present
                    if (!movie.isTvShow() && movie.getFilePath() != null) {
                        com.streamvault.tv.player.MkvTrackProbe.ProbeResult pr =
                                com.streamvault.tv.player.MkvTrackProbe.probeLocalMkv(movie.getFilePath());
                        if (pr != null && pr.originalLanguageCode != null && !pr.originalLanguageCode.isEmpty()) {
                            movie.setLanguage(TmdbScraper.mapLanguageCode(pr.originalLanguageCode));
                        }
                    }

                    MovieCategorizer.enrichMovie(movie);
                    db.insertOrUpdateMovie(movie);
                    validOriginalNames.add(fileName);
                    added++;
                }

                // 2. Process TV Shows (Grouped by series!)
                for (Map.Entry<String, List<JSONObject>> entry : showGroups.entrySet()) {
                    currentProgress++;
                    String showName = entry.getKey();
                    List<JSONObject> episodes = entry.getValue();

                    int p = currentProgress;
                    mainHandler.post(() -> listener.onProgress("[TV Show] " + showName + " (" + episodes.size() + " eps)", p, totalEntities));

                    String firstUrl = episodes.get(0).optString("url", "");
                    Movie showMovie = new Movie(showName, firstUrl, firstUrl);
                    showMovie.setOriginalFileName(showName);
                    showMovie.setCategory("TV Shows");
                    showMovie.setIsTvShow(true);

                    TmdbScraper.scrapeTvMetadata(showMovie, customApiKey);

                    JSONObject firstItem = episodes.get(0);
                    if (firstItem.has("landscape") && !firstItem.getString("landscape").isEmpty()) {
                        showMovie.setLandscapeUrl(firstItem.getString("landscape"));
                    }
                    if (firstItem.has("backdrop") && !firstItem.getString("backdrop").isEmpty()) {
                        showMovie.setBackdropUrl(firstItem.getString("backdrop"));
                        if (showMovie.getLandscapeUrl() == null || showMovie.getLandscapeUrl().isEmpty()) {
                            showMovie.setLandscapeUrl(firstItem.getString("backdrop"));
                        }
                    }

                    long rowId = db.insertOrUpdateMovie(showMovie);
                    validOriginalNames.add(showName);

                    for (JSONObject epItem : episodes) {
                        String epFileName = epItem.getString("name");
                        String epStreamUrl = epItem.optString("url", "");

                        int dot = epFileName.lastIndexOf('.');
                        String epBase = dot > 0 ? epFileName.substring(0, dot) : epFileName;
                        if (epBase.toLowerCase().endsWith(".fdmdownload")) {
                            epBase = epBase.substring(0, epBase.lastIndexOf('.'));
                        }

                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)(s\\d{1,2}\\s*e\\d{1,2}|\\d{1,2}x\\d{1,2}|e\\d{1,2})").matcher(epBase);
                        String epCode = m.find() ? m.group(1).toUpperCase().replaceAll("\\s+", "") : "EP";
                        String epTitle = showName + " " + epCode;

                        Episode ep = new Episode(rowId, showName, epTitle, epCode, epStreamUrl);
                        ep.setFilePath(epStreamUrl);
                        ep.setStreamUrl(epStreamUrl);

                        db.insertOrUpdateEpisode(ep);
                        validEpPaths.add(epStreamUrl);
                    }
                    added++;
                }

                // 3. Process Extras
                for (JSONObject item : extraItems) {
                    currentProgress++;
                    String fileName = item.getString("name");
                    String streamUrl = item.optString("url", cleanBase + "/stream/" + fileName);

                    int p = currentProgress;
                    mainHandler.post(() -> listener.onProgress("[Extra] " + fileName, p, totalEntities));

                    Movie extra = new Movie(fileName, streamUrl, streamUrl);
                    extra.setOriginalFileName(fileName);
                    extra.setCategory("Extras");
                    extra.setIsTvShow(false);

                    TmdbScraper.scrapeMetadata(extra, customApiKey);

                    db.insertOrUpdateMovie(extra);
                    validOriginalNames.add(fileName);
                    added++;
                }

                // 4. Prune deleted movies and episodes from database!
                db.pruneStaleMedia(validOriginalNames, validEpPaths);

                int finalAdded = added;
                mainHandler.post(() -> listener.onComplete(finalAdded));
            } catch (Exception e) {
                e.printStackTrace();
                mainHandler.post(() -> listener.onError("Error scanning: " + e.getMessage()));
            }
        });
    }

    public static boolean isVideoFile(String fileName) {
        if (fileName == null) return false;
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".fdmdownload") || lower.endsWith(".crdownload") || lower.endsWith(".part")) {
            return true;
        }
        for (String ext : VIDEO_EXTENSIONS) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    public static boolean isIgnoredEntryName(String name) {
        if (name == null || name.isEmpty()) return true;
        String lower = name.toLowerCase();
        return name.startsWith(".")
                || name.startsWith("$")
                || lower.equals("system volume information")
                || lower.equals("lost.dir")
                || lower.equals("android")
                || lower.equals("cast")
                || lower.equals("seek_thumbs");
    }

    public static File findMainVideoFile(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return null;
        File[] files = dir.listFiles();
        if (files == null) return null;
        File largest = null;
        long maxSize = 0;
        for (File f : files) {
            if (f.isFile() && !isIgnoredEntryName(f.getName()) && isVideoFile(f.getName())) {
                String lower = f.getName().toLowerCase();
                if (lower.startsWith("sample") || lower.contains("-sample") || lower.contains(".sample.")) {
                    continue;
                }
                long len = f.length();
                if (len > 0 && len > maxSize) {
                    maxSize = len;
                    largest = f;
                }
            }
        }
        return largest;
    }

    public static void checkAndApplyLocalArtwork(File dir, Movie movie) {
        if (dir == null || !dir.exists() || movie == null) return;

        File folderJpg = findLocalArtFile(dir, "folder.jpg", "poster.jpg", "-poster.jpg");
        if (folderJpg != null) {
            movie.setPosterUrl(Uri.fromFile(folderJpg).toString());
        }

        File backdropJpg = findLocalArtFile(dir, "backdrop.jpg", "fanart.jpg", "-backdrop.jpg");
        if (backdropJpg != null) {
            movie.setBackdropUrl(Uri.fromFile(backdropJpg).toString());
        }

        File landscapeJpg = findLocalArtFile(dir, "landscape.jpg", "thumb.jpg", "-landscape.jpg");
        if (landscapeJpg != null) {
            movie.setLandscapeUrl(Uri.fromFile(landscapeJpg).toString());
        } else if (backdropJpg != null) {
            movie.setLandscapeUrl(Uri.fromFile(backdropJpg).toString());
        }

        File logoPng = findLocalArtFile(dir, "logo.png", "clearlogo.png", "-logo.png");
        if (logoPng != null) {
            movie.setLogoUrl(Uri.fromFile(logoPng).toString());
        }
    }

    private static File findLocalArtFile(File dir, String exact1, String exact2, String suffixFallback) {
        File f1 = new File(dir, exact1);
        if (f1.exists() && f1.isFile() && f1.length() > 100) return f1;
        File f2 = new File(dir, exact2);
        if (f2.exists() && f2.isFile() && f2.length() > 100) return f2;
        if (suffixFallback != null) {
            File[] children = dir.listFiles();
            if (children != null) {
                for (File c : children) {
                    if (c.isFile() && c.length() > 100 && c.getName().toLowerCase().endsWith(suffixFallback)) {
                        return c;
                    }
                }
            }
        }
        return null;
    }

    public static boolean isReadableDirectory(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return false;
        try {
            File[] files = dir.listFiles();
            return files != null && files.length > 0;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isLiveDirectory(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return false;
        try {
            return dir.listFiles() != null;
        } catch (Exception e) {
            return false;
        }
    }

    public static File findActiveContentDirectory(Context context) {
        File emptyFallback = null;

        // Priority 1: Check mounted USB drives
        List<File> drives = getMountedUsbDrives(context);
        for (File drive : drives) {
            File c = new File(drive, "Content");
            if (isReadableDirectory(c)) {
                return c;
            }
            if (emptyFallback == null && isLiveDirectory(c)) {
                emptyFallback = c;
            }
        }

        // Priority 2: Check all directories under /storage
        File storage = new File("/storage");
        if (storage.exists() && storage.isDirectory()) {
            File[] files = storage.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.getName().equalsIgnoreCase("emulated") || f.getName().equalsIgnoreCase("self")) continue;
                    File c = new File(f, "Content");
                    if (isReadableDirectory(c)) {
                        return c;
                    }
                    if (emptyFallback == null && isLiveDirectory(c)) {
                        emptyFallback = c;
                    }
                }
            }
        }

        // Priority 3: Check internal storage /storage/emulated/0/Content (PC Emulator / local storage)
        File internalContent = new File("/storage/emulated/0/Content");
        if (isReadableDirectory(internalContent)) {
            return internalContent;
        }
        if (emptyFallback == null && isLiveDirectory(internalContent)) {
            emptyFallback = internalContent;
        }

        // Priority 4: Legacy /mnt/media_rw fallback (only if nothing found under /storage to avoid SELinux denials)
        if (emptyFallback == null) {
            File mnt = new File("/mnt/media_rw");
            if (mnt.exists() && mnt.isDirectory()) {
                File[] files = mnt.listFiles();
                if (files != null) {
                    for (File f : files) {
                        File c = new File(f, "Content");
                        if (isReadableDirectory(c)) {
                            return c;
                        }
                        if (emptyFallback == null && isLiveDirectory(c)) {
                            emptyFallback = c;
                        }
                    }
                }
            }
        }
        return emptyFallback;
    }

    private static String toSafeCacheDirName(String title) {
        return title != null ? title.replaceAll("[^a-zA-Z0-9.-]", "_") : "movie";
    }

    private static boolean isHttpUrl(String path) {
        if (path == null) return false;
        String lower = path.trim().toLowerCase();
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static boolean isDummySampleMovie(Movie m) {
        if (m == null) return true;
        String orig = m.getOriginalFileName();
        String path = m.getFilePath();
        String url = m.getStreamUrl();
        if (orig == null || orig.trim().isEmpty()) return true;
        if ((path == null || path.trim().isEmpty()) && (url == null || url.trim().isEmpty())) return true;
        if (url != null && (url.contains("BigBuckBunny") || url.contains("commondatastorage.googleapis.com"))) {
            return true;
        }
        return false;
    }

    /**
     * Remaps a previously scanned path (e.g. /storage/CEDC.../Content/Movies/...) to the
     * currently active Content directory if Android TV re-mounted the USB drive under a new prefix.
     */
    private static File remapPathToActiveContent(String oldPath, File activeContentDir) {
        if (oldPath == null || activeContentDir == null) return null;
        String normalized = oldPath.replace('\\', '/');
        String marker = "/Content/";
        int idx = normalized.indexOf(marker);
        if (idx < 0) {
            idx = normalized.toLowerCase().indexOf("/content/");
        }
        if (idx < 0) return null;
        String relative = normalized.substring(idx + marker.length());
        if (relative.isEmpty()) return null;
        return new File(activeContentDir, relative);
    }

    private static String remapFileUriIfNeeded(String uriStr, File activeContentDir) {
        if (uriStr == null || !uriStr.startsWith("file://")) return null;
        try {
            Uri uri = Uri.parse(uriStr);
            String path = uri.getPath();
            if (path == null) return null;
            File existing = new File(path);
            if (existing.exists() && existing.isFile()) return null;
            File remapped = remapPathToActiveContent(path, activeContentDir);
            if (remapped != null && remapped.exists() && remapped.isFile()) {
                return Uri.fromFile(remapped).toString();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static void deleteRecursive(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        try { target.delete(); } catch (Exception ignored) {}
    }

    public static void cleanupOrphanMetadataCache(Context context, java.util.Set<String> activeSafeTitles) {
        if (context == null) return;
        try {
            File metaRoot = new File(context.getFilesDir(), "metadata");
            if (!metaRoot.exists() || !metaRoot.isDirectory()) return;
            File[] dirs = metaRoot.listFiles();
            if (dirs == null) return;
            for (File d : dirs) {
                if (activeSafeTitles == null || !activeSafeTitles.contains(d.getName())) {
                    deleteRecursive(d);
                }
            }
        } catch (Exception ignored) {}
    }

    /**
     * Fast live filesystem verification (< 30ms):
     * Immediately removes any deleted, missing, or dummy cached movies/shows/episodes from SQLite
     * and cleans up orphaned internal metadata cache so deleted media NEVER shows on screen.
     */
    public static long computeAddedAtMs(File videoFile, File containerDir) {
        long fileTs = (videoFile != null && videoFile.exists()) ? videoFile.lastModified() : 0L;
        long dirTs = 0L;
        if (containerDir != null && containerDir.exists()) {
            long rawDirTs = containerDir.lastModified();
            // On writable Android 11+/FUSE storage, writing metadata.json inside containerDir bumps dir mtime
            // because FUSE ignores dir.setLastModified(). Ignore dirTs when it matches DIVA's metadata.json mtime.
            File divaMeta = new File(containerDir, com.streamvault.tv.storage.LocalMetadataManager.METADATA_FILE_NAME);
            boolean dirBumpedByDiva = divaMeta.exists() && Math.abs(rawDirTs - divaMeta.lastModified()) <= 15_000L;
            if (!dirBumpedByDiva) {
                dirTs = rawDirTs;
            }
        }
        return Math.max(fileTs, dirTs);
    }

    public static long computeTvShowAddedAtMs(File showDir, List<File> episodes) {
        long ts = 0L;
        if (showDir != null && showDir.exists()) {
            long rawDirTs = showDir.lastModified();
            File divaMeta = new File(showDir, com.streamvault.tv.storage.LocalMetadataManager.METADATA_FILE_NAME);
            boolean dirBumpedByDiva = divaMeta.exists() && Math.abs(rawDirTs - divaMeta.lastModified()) <= 15_000L;
            if (!dirBumpedByDiva) {
                ts = rawDirTs;
            }
        }
        if (episodes != null) {
            for (File ep : episodes) {
                if (ep != null && ep.exists()) {
                    long epTs = ep.lastModified();
                    if (epTs > ts) ts = epTs;
                }
            }
        }
        return ts;
    }

    public static int pruneDeletedMediaSync(Context context) {
        if (context == null) return 0;
        MovieDatabaseHelper db = MovieDatabaseHelper.getInstance(context);
        List<Movie> allMovies = db.getAllMovies();
        File activeContentDir = findActiveContentDirectory(context);
        java.util.Set<String> activeSafeTitles = new java.util.HashSet<>();
        int removed = 0;

        for (Movie m : allMovies) {
            if (isDummySampleMovie(m)) {
                db.deleteMovieById(m.getId());
                removed++;
                continue;
            }

            String filePath = m.getFilePath();
            String streamUrl = m.getStreamUrl();

            // Keep live PC HTTP server streams (managed by Wi-Fi scan)
            if (isHttpUrl(filePath) || (filePath == null || filePath.trim().isEmpty()) && isHttpUrl(streamUrl)) {
                activeSafeTitles.add(toSafeCacheDirName(m.getTitle()));
                continue;
            }

            if (filePath == null || filePath.trim().isEmpty()) {
                db.deleteMovieById(m.getId());
                removed++;
                continue;
            }

            boolean isTv = m.isTvShow() || "TV Shows".equalsIgnoreCase(m.getCategory());
            if (isTv) {
                File epFile = new File(filePath);
                File showDir = null;
                if (epFile.getParentFile() != null && epFile.getParentFile().exists() && epFile.getParentFile().isDirectory()) {
                    showDir = epFile.getParentFile();
                } else if (activeContentDir != null) {
                    File remappedEp = remapPathToActiveContent(filePath, activeContentDir);
                    if (remappedEp != null && remappedEp.getParentFile() != null
                            && remappedEp.getParentFile().exists() && remappedEp.getParentFile().isDirectory()) {
                        showDir = remappedEp.getParentFile();
                    }
                    if (showDir == null && m.getOriginalFileName() != null) {
                        File tvDir = new File(activeContentDir, "TV Shows");
                        if (!tvDir.exists()) tvDir = new File(activeContentDir, "TV Show");
                        File candidateDir = new File(tvDir, m.getOriginalFileName());
                        if (candidateDir.exists() && candidateDir.isDirectory()) {
                            showDir = candidateDir;
                        }
                    }
                }

                List<File> liveEpisodes = new ArrayList<>();
                if (showDir != null) {
                    collectVideoFilesStatic(showDir, liveEpisodes);
                    Collections.sort(liveEpisodes, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                }

                if (liveEpisodes.isEmpty()) {
                    db.deleteMovieById(m.getId());
                    removed++;
                } else {
                    String newFirstPath = liveEpisodes.get(0).getAbsolutePath();
                    String newPoster = remapFileUriIfNeeded(m.getPosterUrl(), activeContentDir);
                    String newBackdrop = remapFileUriIfNeeded(m.getBackdropUrl(), activeContentDir);
                    String newLogo = remapFileUriIfNeeded(m.getLogoUrl(), activeContentDir);
                    if (!newFirstPath.equals(filePath) || newPoster != null || newBackdrop != null || newLogo != null) {
                        db.updateMoviePathsAndArtwork(m.getId(), newFirstPath, newFirstPath, newPoster, newBackdrop, newLogo);
                    }
                    long liveAddedAt = computeTvShowAddedAtMs(showDir, liveEpisodes);
                    if (liveAddedAt > 0 && liveAddedAt != m.getAddedAtMs()) {
                        db.updateMovieAddedAt(m.getId(), liveAddedAt);
                    }
                    activeSafeTitles.add(toSafeCacheDirName(m.getTitle()));
                }
            } else {
                File liveFile = new File(filePath);
                boolean exists = liveFile.exists() && liveFile.isFile() && liveFile.length() > 0;
                if (!exists && activeContentDir != null) {
                    File remapped = remapPathToActiveContent(filePath, activeContentDir);
                    if (remapped != null && remapped.exists() && remapped.isFile() && remapped.length() > 0) {
                        liveFile = remapped;
                        exists = true;
                        String newPoster = remapFileUriIfNeeded(m.getPosterUrl(), activeContentDir);
                        String newBackdrop = remapFileUriIfNeeded(m.getBackdropUrl(), activeContentDir);
                        String newLogo = remapFileUriIfNeeded(m.getLogoUrl(), activeContentDir);
                        db.updateMoviePathsAndArtwork(
                                m.getId(),
                                liveFile.getAbsolutePath(),
                                liveFile.getAbsolutePath(),
                                newPoster, newBackdrop, newLogo
                        );
                    }
                }

                if (!exists) {
                    db.deleteMovieById(m.getId());
                    removed++;
                } else {
                    File parentDir = liveFile.getParentFile();
                    // Only include parentDir mtime if it's a dedicated movie subfolder (not Content/Extras root)
                    boolean isDedicatedFolder = parentDir != null
                            && !"Movies".equalsIgnoreCase(parentDir.getName())
                            && !"Extras".equalsIgnoreCase(parentDir.getName())
                            && !"Extra".equalsIgnoreCase(parentDir.getName());
                    long liveAddedAt = computeAddedAtMs(liveFile, isDedicatedFolder ? parentDir : null);
                    if (liveAddedAt > 0 && liveAddedAt != m.getAddedAtMs()) {
                        db.updateMovieAddedAt(m.getId(), liveAddedAt);
                    }
                    activeSafeTitles.add(toSafeCacheDirName(m.getTitle()));
                }
            }
        }

        // Verify all episode rows against disk as well
        for (Episode ep : db.getAllEpisodes()) {
            String epPath = ep.getFilePath();
            if (epPath == null || epPath.trim().isEmpty()) {
                db.deleteEpisodeById(ep.getId());
                removed++;
                continue;
            }
            if (isHttpUrl(epPath)) continue;

            File ef = new File(epPath);
            if (!ef.exists() || !ef.isFile() || ef.length() <= 0) {
                File remapped = remapPathToActiveContent(epPath, activeContentDir);
                if (remapped != null && remapped.exists() && remapped.isFile() && remapped.length() > 0) {
                    String newThumb = null;
                    if (ep.getThumbnailPath() != null && !ep.getThumbnailPath().isEmpty()) {
                        File remappedThumb = remapPathToActiveContent(ep.getThumbnailPath(), activeContentDir);
                        if (remappedThumb != null && remappedThumb.exists()) {
                            newThumb = remappedThumb.getAbsolutePath();
                        }
                    }
                    db.updateEpisodePath(ep.getId(), remapped.getAbsolutePath(), remapped.getAbsolutePath(), newThumb);
                } else {
                    db.deleteEpisodeById(ep.getId());
                    removed++;
                }
            }
        }

        db.pruneOrphanRows();
        cleanupOrphanMetadataCache(context, activeSafeTitles);
        return removed;
    }

    /**
     * Checks whether the connected USB HDD has newly added movies/shows (or unindexed TV episodes)
     * that aren't in the database yet.
     */
    public static boolean hasUnindexedMediaOnConnectedHdd(Context context) {
        if (context == null) return false;
        File contentFolder = findActiveContentDirectory(context);
        if (contentFolder == null || !contentFolder.exists()) return false;

        MovieDatabaseHelper db = MovieDatabaseHelper.getInstance(context);
        java.util.Set<String> indexedOrigNames = new java.util.HashSet<>();
        java.util.Map<String, Movie> indexedTvShows = new java.util.HashMap<>();
        for (Movie m : db.getAllMovies()) {
            if (m.getOriginalFileName() != null) {
                indexedOrigNames.add(m.getOriginalFileName());
                if (m.isTvShow() || "TV Shows".equalsIgnoreCase(m.getCategory())) {
                    indexedTvShows.put(m.getOriginalFileName(), m);
                }
            }
        }

        File moviesFolder = new File(contentFolder, "Movies");
        if (moviesFolder.exists() && moviesFolder.isDirectory()) {
            File[] movieDirs = moviesFolder.listFiles();
            if (movieDirs != null) {
                for (File movieDir : movieDirs) {
                    if (!movieDir.isDirectory() || isIgnoredEntryName(movieDir.getName())) continue;
                    File mainVideo = findMainVideoFile(movieDir);
                    if (mainVideo != null && !indexedOrigNames.contains(mainVideo.getName())) {
                        return true;
                    }
                }
            }
        }

        File tvFolder = new File(contentFolder, "TV Shows");
        if (!tvFolder.exists()) tvFolder = new File(contentFolder, "TV Show");
        if (tvFolder.exists() && tvFolder.isDirectory()) {
            File[] showDirs = tvFolder.listFiles();
            if (showDirs != null) {
                for (File showDir : showDirs) {
                    if (!showDir.isDirectory() || isIgnoredEntryName(showDir.getName())) continue;
                    List<File> eps = new ArrayList<>();
                    collectVideoFilesStatic(showDir, eps);
                    if (!eps.isEmpty()) {
                        String showKey = showDir.getName();
                        if (!indexedOrigNames.contains(showKey)) {
                            return true;
                        }
                        Movie showMovie = indexedTvShows.get(showKey);
                        if (showMovie != null) {
                            List<Episode> dbEps = db.getEpisodesForShow(showMovie.getId());
                            if (dbEps.size() < eps.size()) {
                                return true;
                            }
                        }
                    }
                }
            }
        }

        File extrasFolder = new File(contentFolder, "Extras");
        if (!extrasFolder.exists()) extrasFolder = new File(contentFolder, "Extra");
        if (extrasFolder.exists() && extrasFolder.isDirectory()) {
            File[] extraItems = extrasFolder.listFiles();
            if (extraItems != null) {
                for (File item : extraItems) {
                    if (isIgnoredEntryName(item.getName())) continue;
                    if (item.isDirectory()) {
                        File video = findMainVideoFile(item);
                        if (video != null && !indexedOrigNames.contains(video.getName())) {
                            return true;
                        }
                    } else if (item.isFile() && item.length() > 0 && isVideoFile(item.getName())) {
                        if (!indexedOrigNames.contains(item.getName())) {
                            return true;
                        }
                    }
                }
            }
        }

        return false;
    }

    /**
     * Primary Direct HDD Scanner:
     * Discovers external USB storage and directly traverses:
     * - Content > Movies > Movie name > movies related files
     * - Content > TV Shows > TV Show name > show related files
     * - Content > Extras > extras name > extras related file
     */
    public void scanConnectedHdd(String customApiKey, ScanListener listener) {
        scanConnectedHdd(customApiKey, false, listener);
    }

    public void scanConnectedHdd(String customApiKey, boolean incrementalOnly, ScanListener listener) {
        executor.execute(() -> {
            File contentFolder = findActiveContentDirectory(context);

            List<Movie> candidates = new ArrayList<>();
            Map<Movie, File> movieFolderMap = new HashMap<>();
            Map<String, List<Episode>> showEpisodesMap = new HashMap<>();

            if (contentFolder != null && contentFolder.exists()) {
                // 1. Content > Movies > <Movie name> > <movies related files>
                File moviesFolder = new File(contentFolder, "Movies");
                if (moviesFolder.exists() && moviesFolder.isDirectory()) {
                    File[] movieDirs = moviesFolder.listFiles();
                    if (movieDirs != null) {
                        for (File movieDir : movieDirs) {
                            if (!movieDir.isDirectory() || isIgnoredEntryName(movieDir.getName())) continue;
                            String movieName = movieDir.getName();
                            File mainVideo = findMainVideoFile(movieDir);
                            if (mainVideo != null) {
                                Movie movie = new Movie(movieName, mainVideo.getAbsolutePath(), mainVideo.getAbsolutePath());
                                movie.setOriginalFileName(mainVideo.getName());
                                movie.setCategory("Movies");
                                movie.setIsTvShow(false);
                                movie.setAddedAtMs(computeAddedAtMs(mainVideo, movieDir));
                                checkAndApplyLocalArtwork(movieDir, movie);
                                candidates.add(movie);
                                movieFolderMap.put(movie, movieDir);
                            }
                        }
                    }
                }

                // 2. Content > TV Shows > <TV Show name> > <show related files>
                // Groups all episodes under ONE TV Show card on the home screen!
                File tvFolder = new File(contentFolder, "TV Shows");
                if (!tvFolder.exists()) tvFolder = new File(contentFolder, "TV Show");
                if (tvFolder.exists() && tvFolder.isDirectory()) {
                    File[] showDirs = tvFolder.listFiles();
                    if (showDirs != null) {
                        for (File showDir : showDirs) {
                            if (!showDir.isDirectory() || isIgnoredEntryName(showDir.getName())) continue;
                            String showName = showDir.getName();

                            List<File> episodes = new ArrayList<>();
                            collectVideoFilesStatic(showDir, episodes);
                            Collections.sort(episodes, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));

                            if (!episodes.isEmpty()) {
                                // Master Series entry for Home Screen carousel
                                Movie showMovie = new Movie(showName, episodes.get(0).getAbsolutePath(), episodes.get(0).getAbsolutePath());
                                showMovie.setOriginalFileName(showName);
                                showMovie.setCategory("TV Shows");
                                showMovie.setIsTvShow(true);
                                showMovie.setAddedAtMs(computeTvShowAddedAtMs(showDir, episodes));
                                checkAndApplyLocalArtwork(showDir, showMovie);
                                candidates.add(showMovie);
                                movieFolderMap.put(showMovie, showDir);

                                List<Episode> epList = new ArrayList<>();
                                for (File epFile : episodes) {
                                    String epFileName = epFile.getName();
                                    String lower = epFileName.toLowerCase();
                                    if (lower.startsWith("sample") || lower.contains("-sample")) continue;

                                    int dot = epFileName.lastIndexOf('.');
                                    String epBase = dot > 0 ? epFileName.substring(0, dot) : epFileName;

                                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)(s\\d{1,2}\\s*e\\d{1,2}|\\d{1,2}x\\d{1,2})").matcher(epBase);
                                    String epCode = m.find() ? m.group(1).toUpperCase().replaceAll("\\s+", "") : "EP";
                                    String epTitle = showName + " " + epCode;

                                    Episode ep = new Episode(0, showName, epTitle, epCode, epFile.getAbsolutePath());
                                    File epThumb = new File(epFile.getParentFile(), epBase + "-thumb.jpg");
                                    if (epThumb.exists()) {
                                        ep.setThumbnailPath(epThumb.getAbsolutePath());
                                    }
                                    epList.add(ep);
                                }
                                showEpisodesMap.put(showName, epList);
                            }
                        }
                    }
                }

                // 3. Content > Extras > <extras name> > <extras related file>
                File extrasFolder = new File(contentFolder, "Extras");
                if (!extrasFolder.exists()) extrasFolder = new File(contentFolder, "Extra");
                if (extrasFolder.exists() && extrasFolder.isDirectory()) {
                    File[] extraItems = extrasFolder.listFiles();
                    if (extraItems != null) {
                        for (File item : extraItems) {
                            if (isIgnoredEntryName(item.getName())) continue;
                            if (item.isDirectory()) {
                                String extraName = item.getName();
                                File video = findMainVideoFile(item);
                                if (video != null) {
                                    Movie extraMovie = new Movie(extraName, video.getAbsolutePath(), video.getAbsolutePath());
                                    extraMovie.setOriginalFileName(video.getName());
                                    extraMovie.setCategory("Extras");
                                    extraMovie.setIsTvShow(false);
                                    extraMovie.setAddedAtMs(computeAddedAtMs(video, item));
                                    checkAndApplyLocalArtwork(item, extraMovie);
                                    candidates.add(extraMovie);
                                    movieFolderMap.put(extraMovie, item);
                                }
                            } else if (item.isFile() && item.length() > 0 && isVideoFile(item.getName())) {
                                String baseName = item.getName();
                                int dot = baseName.lastIndexOf('.');
                                if (dot > 0) baseName = baseName.substring(0, dot);
                                Movie extraMovie = new Movie(baseName, item.getAbsolutePath(), item.getAbsolutePath());
                                extraMovie.setOriginalFileName(item.getName());
                                extraMovie.setCategory("Extras");
                                extraMovie.setIsTvShow(false);
                                extraMovie.setAddedAtMs(item.lastModified());
                                candidates.add(extraMovie);
                            }
                        }
                    }
                }
            } else {
                // Only fall back to MediaStore when no Content folder exists at all (never resurrect deleted Content files!)
                candidates = queryMediaStoreCandidates();
            }

            if (candidates.isEmpty()) {
                // Wipe stale cached DB rows so deleted movies never linger on screen!
                db.clearAllMedia();
                cleanupOrphanMetadataCache(context, Collections.emptySet());
                mainHandler.post(() -> listener.onError(
                        "No movies or shows found on external HDD.\n\nMake sure the HDD is plugged into the Sony TV USB port and contains:\n• Content/Movies/<Movie Name>/\n• Content/TV Shows/<Show Name>/\n• Content/Extras/<Extras Name>/"));
                return;
            }

            // Immediately prune any deleted movies/episodes BEFORE hitting TMDB so deleted titles vanish right away
            java.util.Set<String> preValidNames = new java.util.HashSet<>();
            java.util.Set<String> preValidEpPaths = new java.util.HashSet<>();
            for (Movie c : candidates) {
                if (c.getOriginalFileName() != null && !c.getOriginalFileName().isEmpty()) {
                    preValidNames.add(c.getOriginalFileName());
                }
            }
            for (List<Episode> epList : showEpisodesMap.values()) {
                for (Episode ep : epList) {
                    if (ep.getFilePath() != null && !ep.getFilePath().isEmpty()) {
                        preValidEpPaths.add(ep.getFilePath());
                    }
                }
            }
            db.pruneStaleMedia(preValidNames, preValidEpPaths);

            // Build lookup of already-indexed movies for fast incremental mode
            Map<String, Movie> existingByOrigName = new HashMap<>();
            if (incrementalOnly) {
                for (Movie existing : db.getAllMovies()) {
                    if (existing.getOriginalFileName() != null) {
                        existingByOrigName.put(existing.getOriginalFileName(), existing);
                    }
                }
            }

            int total = candidates.size();
            int added = 0;
            java.util.Set<String> validOriginalNames = new java.util.HashSet<>();
            java.util.Set<String> validEpPaths = new java.util.HashSet<>();
            java.util.Set<String> activeSafeTitles = new java.util.HashSet<>();

            for (int i = 0; i < total; i++) {
                Movie movie = candidates.get(i);
                final String showKey = movie.getOriginalFileName();
                int progress = i + 1;
                String prefix = "Movies".equals(movie.getCategory()) ? "[Movie] " :
                             ("TV Shows".equals(movie.getCategory()) ? "[TV] " : "[Extra] ");

                Movie existingMovie = incrementalOnly && showKey != null ? existingByOrigName.get(showKey) : null;
                boolean canReuseExisting = existingMovie != null
                        && isValidArtworkUrl(existingMovie.getPosterUrl())
                        && isValidArtworkUrl(existingMovie.getBackdropUrl())
                        && existingMovie.getOverview() != null && !existingMovie.getOverview().isEmpty();

                long rowId;
                if (canReuseExisting) {
                    rowId = existingMovie.getId();
                    if (!movie.getFilePath().equals(existingMovie.getFilePath())) {
                        db.updateMovieStreamUrl(rowId, movie.getStreamUrl(), movie.getFilePath());
                    }
                    if (movie.getAddedAtMs() > 0 && movie.getAddedAtMs() != existingMovie.getAddedAtMs()) {
                        db.updateMovieAddedAt(rowId, movie.getAddedAtMs());
                    }
                    movie.setTitle(existingMovie.getTitle());
                } else {
                    mainHandler.post(() -> listener.onProgress(
                            prefix + movie.getTitle(), progress, total));

                    File targetDir = movieFolderMap.get(movie);
                    boolean loadedOfflinePack = targetDir != null
                            && com.streamvault.tv.storage.LocalMetadataManager.loadCompleteMetadataPack(context, targetDir, movie);

                    // Only hit TMDB if this movie folder doesn't already have a complete offline metadata+cast pack
                    if (!loadedOfflinePack) {
                        if (movie.isTvShow()) {
                            TmdbScraper.scrapeTvMetadata(movie, customApiKey);
                        } else {
                            TmdbScraper.scrapeMetadata(movie, customApiKey);
                        }
                    }

                    // Prefer explicit Matroska container FlagOriginal (0x55AE=1) when present
                    if (!movie.isTvShow() && movie.getFilePath() != null) {
                        com.streamvault.tv.player.MkvTrackProbe.ProbeResult pr =
                                com.streamvault.tv.player.MkvTrackProbe.probeLocalMkv(movie.getFilePath());
                        if (pr != null && pr.originalLanguageCode != null && !pr.originalLanguageCode.isEmpty()) {
                            movie.setLanguage(TmdbScraper.mapLanguageCode(pr.originalLanguageCode));
                        }
                    }

                    MovieCategorizer.enrichMovie(movie);

                    // Save compact metadata.json in movie folder & deduplicated cast portraits into Content/Cast/
                    if (targetDir != null && targetDir.exists() && targetDir.isDirectory()) {
                        if (!loadedOfflinePack || !com.streamvault.tv.storage.LocalMetadataManager.hasCompleteLocalMetadataPack(context, targetDir)) {
                            com.streamvault.tv.storage.LocalMetadataManager.saveCompleteMetadataPack(context, targetDir, movie);
                        }
                    }

                    rowId = db.insertOrUpdateMovie(movie);
                }

                validOriginalNames.add(movie.getOriginalFileName());
                activeSafeTitles.add(toSafeCacheDirName(movie.getTitle()));

                // Save episodes for TV shows (keyed by folder name `showKey`, NOT TMDB-renamed title!)
                if (movie.isTvShow() && showKey != null && showEpisodesMap.containsKey(showKey)) {
                    List<Episode> eps = showEpisodesMap.get(showKey);
                    if (eps != null) {
                        for (Episode ep : eps) {
                            ep.setShowId(rowId);
                            ep.setSeriesName(movie.getTitle());
                            db.insertOrUpdateEpisode(ep);
                            validEpPaths.add(ep.getFilePath());
                        }
                    }
                }

                added++;
            }

            // Final prune of deleted files & orphan metadata cache
            db.pruneStaleMedia(validOriginalNames, validEpPaths);
            cleanupOrphanMetadataCache(context, activeSafeTitles);

            int finalAdded = added;
            mainHandler.post(() -> listener.onComplete(finalAdded));
        });
    }

    private List<Movie> queryMediaStoreCandidates() {
        List<Movie> list = new ArrayList<>();
        String[] projection = {
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DATA,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION
        };
        Uri uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        try (Cursor cursor = context.getContentResolver().query(
                uri, projection, null, null,
                MediaStore.Video.Media.DISPLAY_NAME + " ASC")) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String path = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA));
                    String name = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME));
                    if (path == null || name == null || isIgnoredEntryName(name)) continue;

                    // Verify file genuinely exists on disk (never resurrect stale deleted MediaStore cache!)
                    File realFile = new File(path);
                    if (!realFile.exists() || !realFile.isFile() || realFile.length() <= 0) continue;

                    if (isVideoFile(name)) {
                        String lower = path.toLowerCase();
                        String category = "Movies";
                        boolean isTv = false;
                        if (lower.contains("/tv shows/") || lower.contains("/tv show/") || lower.contains("/series/")) {
                            category = "TV Shows";
                            isTv = true;
                        } else if (lower.contains("/extras/") || lower.contains("/extra/")) {
                            category = "Extras";
                        }
                        String baseName = name;
                        int dot = baseName.lastIndexOf('.');
                        if (dot > 0) baseName = baseName.substring(0, dot);

                        Movie movie = new Movie(baseName, path, path);
                        movie.setOriginalFileName(name);
                        movie.setCategory(category);
                        movie.setIsTvShow(isTv);
                        list.add(movie);
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public static List<File> getMountedUsbDrives(Context context) {
        List<File> drives = new ArrayList<>();

        // 1. Check /storage directory
        File storage = new File("/storage");
        if (storage.exists() && storage.isDirectory()) {
            File[] files = storage.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isDirectory() && !f.getName().equalsIgnoreCase("emulated") && !f.getName().equalsIgnoreCase("self")) {
                        drives.add(f);
                    }
                }
            }
        }

        // 2. Read /proc/mounts for mounted volumes (skip /mnt/media_rw when /storage volumes exist to avoid SELinux denials)
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new java.io.FileInputStream("/proc/mounts")))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 2) {
                    String mount = parts[1];
                    if (mount.startsWith("/storage/") && !mount.equals("/storage/emulated") && !mount.equals("/storage/self")) {
                        File mf = new File(mount);
                        if (mf.exists() && mf.isDirectory() && !drives.contains(mf)) {
                            drives.add(mf);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        // 3. Only check getExternalFilesDirs if /storage didn't already list the drive (avoids unmountable-partition vold spam)
        if (drives.isEmpty() && context != null) {
            File[] dirs = context.getExternalFilesDirs(null);
            if (dirs != null) {
                for (File d : dirs) {
                    if (d != null) {
                        String path = d.getAbsolutePath();
                        if (path.startsWith("/dev/null")) continue;
                        int androidIdx = path.indexOf("/Android/");
                        if (androidIdx > 0) {
                            File root = new File(path.substring(0, androidIdx));
                            if (root.exists() && !drives.contains(root) && !root.getName().equalsIgnoreCase("emulated")) {
                                drives.add(root);
                            }
                        }
                    }
                }
            }
        }
        return drives;
    }

    public void scanLocalDirectory(File rootDir, String customApiKey, ScanListener listener) {
        executor.execute(() -> {
            List<File> videoFiles = new ArrayList<>();
            collectVideoFiles(rootDir, videoFiles);

            int total = videoFiles.size();
            int added = 0;

            for (int i = 0; i < total; i++) {
                File file = videoFiles.get(i);
                int finalI = i + 1;
                mainHandler.post(() -> listener.onProgress("Scanning: " + file.getName(), finalI, total));

                Movie movie = new Movie(file.getName(), file.getAbsolutePath(), file.getAbsolutePath());
                movie.setOriginalFileName(file.getName());

                // Scrape TMDb
                TmdbScraper.scrapeMetadata(movie, customApiKey);
                MovieCategorizer.enrichMovie(movie);

                db.insertOrUpdateMovie(movie);
                added++;
            }

            int finalAdded = added;
            mainHandler.post(() -> listener.onComplete(finalAdded));
        });
    }

    private void collectVideoFiles(File dir, List<File> result) {
        collectVideoFilesStatic(dir, result);
    }

    public static void collectVideoFilesStatic(File dir, List<File> result) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files == null) return;

        for (File f : files) {
            if (isIgnoredEntryName(f.getName())) continue;
            if (f.isDirectory()) {
                collectVideoFilesStatic(f, result);
            } else if (f.isFile() && f.length() > 0) {
                String lower = f.getName().toLowerCase();
                if (lower.startsWith("sample") || lower.contains("-sample") || lower.contains(".sample.")) {
                    continue;
                }
                if (isVideoFile(f.getName())) {
                    result.add(f);
                }
            }
        }
    }

    private void downloadArtworkToFolder(File folder, Movie movie) {
        if (folder == null || movie == null) return;

        // Internal metadata directory for 100% offline persistence
        String safeTitle = movie.getTitle() != null ? movie.getTitle().replaceAll("[^a-zA-Z0-9.-]", "_") : "movie";
        File internalDir = new File(context.getFilesDir(), "metadata/" + safeTitle);
        if (!internalDir.exists()) internalDir.mkdirs();

        // 1. Poster -> folder.jpg
        File posterFile = new File(folder, "folder.jpg");
        File altPoster = new File(folder, "poster.jpg");
        File internalPoster = new File(internalDir, "folder.jpg");
        if (!posterFile.exists() && !altPoster.exists()) {
            String pUrl = movie.getPosterUrl();
            if (pUrl != null && pUrl.startsWith("http")) {
                if (downloadUrlToFile(pUrl, posterFile)) {
                    movie.setPosterUrl(Uri.fromFile(posterFile).toString());
                } else if (downloadUrlToFile(pUrl, internalPoster)) {
                    movie.setPosterUrl(Uri.fromFile(internalPoster).toString());
                }
            }
        }

        // 2. Backdrop -> backdrop.jpg
        File backdropFile = new File(folder, "backdrop.jpg");
        File altBackdrop = new File(folder, "fanart.jpg");
        File internalBackdrop = new File(internalDir, "backdrop.jpg");
        if (!backdropFile.exists() && !altBackdrop.exists()) {
            String bUrl = movie.getBackdropUrl();
            if (bUrl != null && bUrl.startsWith("http")) {
                if (downloadUrlToFile(bUrl, backdropFile)) {
                    movie.setBackdropUrl(Uri.fromFile(backdropFile).toString());
                } else if (downloadUrlToFile(bUrl, internalBackdrop)) {
                    movie.setBackdropUrl(Uri.fromFile(internalBackdrop).toString());
                }
            }
        }

        // 3. Landscape -> landscape.jpg
        File landscapeFile = new File(folder, "landscape.jpg");
        File internalLandscape = new File(internalDir, "landscape.jpg");
        if (!landscapeFile.exists()) {
            String landUrl = movie.getLandscapeUrl();
            if (landUrl == null || landUrl.isEmpty()) landUrl = movie.getBackdropUrl();
            if (landUrl != null && landUrl.startsWith("http")) {
                if (downloadUrlToFile(landUrl, landscapeFile)) {
                    movie.setLandscapeUrl(Uri.fromFile(landscapeFile).toString());
                } else if (downloadUrlToFile(landUrl, internalLandscape)) {
                    movie.setLandscapeUrl(Uri.fromFile(internalLandscape).toString());
                }
            } else if (backdropFile.exists()) {
                movie.setLandscapeUrl(Uri.fromFile(backdropFile).toString());
            }
        } else {
            movie.setLandscapeUrl(Uri.fromFile(landscapeFile).toString());
        }

        // 4. ClearLogo -> logo.png
        File logoFile = new File(folder, "logo.png");
        File altLogo = new File(folder, "clearlogo.png");
        File internalLogo = new File(internalDir, "logo.png");
        if (!logoFile.exists() && !altLogo.exists()) {
            String lUrl = movie.getLogoUrl();
            if (lUrl != null && lUrl.startsWith("http")) {
                if (downloadUrlToFile(lUrl, logoFile)) {
                    movie.setLogoUrl(Uri.fromFile(logoFile).toString());
                } else if (downloadUrlToFile(lUrl, internalLogo)) {
                    movie.setLogoUrl(Uri.fromFile(internalLogo).toString());
                }
            }
        }

        // 4. Save metadata.json so full movie info is kept forever in the movie folder & internal storage
        saveMetadataJson(folder, internalDir, movie);
    }

    private void saveMetadataJson(File hddFolder, File internalDir, Movie movie) {
        try {
            org.json.JSONObject meta = new org.json.JSONObject();
            meta.put("title", movie.getTitle());
            meta.put("year", movie.getYear());
            meta.put("rating", movie.getRating());
            meta.put("runtime", movie.getRuntimeMinutes());
            meta.put("overview", movie.getOverview());
            meta.put("genres", movie.getGenres());
            meta.put("resolution", movie.getResolution());
            meta.put("isTvShow", movie.isTvShow());
            meta.put("originalFileName", movie.getOriginalFileName());

            String jsonStr = meta.toString(2);

            // Save to HDD folder if writable
            if (hddFolder != null && hddFolder.canWrite()) {
                File hddMeta = new File(hddFolder, "metadata.json");
                try (java.io.FileWriter fw = new java.io.FileWriter(hddMeta)) {
                    fw.write(jsonStr);
                } catch (Exception ignored) {}
            }

            // Also save to internal persistent cache
            if (internalDir != null) {
                File internalMeta = new File(internalDir, "metadata.json");
                try (java.io.FileWriter fw = new java.io.FileWriter(internalMeta)) {
                    fw.write(jsonStr);
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private static boolean isValidArtworkUrl(String uriStr) {
        if (uriStr == null || uriStr.trim().isEmpty()) return false;
        String lower = uriStr.trim().toLowerCase();
        if (lower.endsWith("null")) return false;
        if (lower.startsWith("file://")) {
            try {
                String p = Uri.parse(uriStr).getPath();
                if (p == null || p.isEmpty()) return false;
                File f = new File(p);
                return f.exists() && f.isFile() && f.length() > 100;
            } catch (Exception e) {
                return false;
            }
        }
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    public static boolean downloadUrlToFile(String fileUrl, File targetFile) {
        if (fileUrl == null || fileUrl.trim().isEmpty() || targetFile == null) return false;
        String lowerUrl = fileUrl.trim().toLowerCase();
        if (lowerUrl.endsWith("null") || (!lowerUrl.startsWith("http://") && !lowerUrl.startsWith("https://"))) {
            return false;
        }
        File parent = targetFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmpFile = new File(parent, targetFile.getName() + ".dl.tmp");
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection conn = null;
            java.io.InputStream in = null;
            java.io.OutputStream out = null;
            try {
                URL url = new URL(fileUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(9000);
                conn.setReadTimeout(18000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android TV; DIVA/2.0)");
                int code = conn.getResponseCode();
                if (code == 200) {
                    in = conn.getInputStream();
                    out = new java.io.FileOutputStream(tmpFile);
                    byte[] buf = new byte[16384];
                    int len;
                    long totalBytes = 0;
                    while ((len = in.read(buf)) != -1) {
                        out.write(buf, 0, len);
                        totalBytes += len;
                    }
                    out.flush();
                    out.close();
                    out = null;
                    if (totalBytes >= 200 && tmpFile.exists() && tmpFile.length() >= 200) {
                        if (targetFile.exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            targetFile.delete();
                        }
                        if (tmpFile.renameTo(targetFile)) {
                            return true;
                        }
                        // Fallback copy if rename fails on some FUSE/sdcardfs bridges
                        try (java.io.FileInputStream fis = new java.io.FileInputStream(tmpFile);
                             java.io.FileOutputStream fos = new java.io.FileOutputStream(targetFile)) {
                            while ((len = fis.read(buf)) != -1) fos.write(buf, 0, len);
                            fos.flush();
                        }
                        //noinspection ResultOfMethodCallIgnored
                        tmpFile.delete();
                        return targetFile.exists() && targetFile.length() >= 200;
                    } else {
                        //noinspection ResultOfMethodCallIgnored
                        tmpFile.delete();
                    }
                } else if (code == 404 || code == 403 || code == 401) {
                    return false;
                }
            } catch (Exception e) {
                try { if (tmpFile.exists()) tmpFile.delete(); } catch (Exception ignored) {}
            } finally {
                try { if (in != null) in.close(); } catch (Exception ignored) {}
                try { if (out != null) out.close(); } catch (Exception ignored) {}
                if (conn != null) conn.disconnect();
            }
            if (attempt == 0) {
                try { Thread.sleep(400); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return false;
    }

    private String fetchUrl(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(10000);
            if (conn.getResponseCode() == 200) {
                BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
                r.close();
                return sb.toString();
            }
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }
}
