package com.streamvault.tv.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates, stores, and loads seek-preview thumbnails directly inside each movie's own folder:
 *   - Movies:      <MovieFolder>/seek_thumbs/manifest.json + thumb_0000.jpg ... thumb_NNNN.jpg
 *   - TV Episodes: <ShowFolder>/seek_thumbs/<EpisodeBaseName>/manifest.json + thumb_0000.jpg ...
 *
 * Uses hardware keyframe extraction (OPTION_CLOSEST_SYNC at 320x180) so generation is fast,
 * memory-safe, resumable, and pauses automatically whenever active playback is running.
 */
public class SeekThumbnailManager {

    private static final String TAG = "SeekThumbnailManager";
    public static final String SEEK_THUMBS_DIR = "seek_thumbs";
    public static final String MANIFEST_FILE = "manifest.json";
    public static final int THUMB_WIDTH = 320;
    public static final int THUMB_HEIGHT = 180;
    private static final int JPEG_QUALITY = 70;
    private static final int MAX_THUMBS_PER_VIDEO = 120;

    private static volatile boolean playbackActive = false;

    public static void setPlaybackActive(boolean active) {
        playbackActive = active;
    }

    public static boolean isPlaybackActive() {
        return playbackActive;
    }

    public static class Manifest {
        public String videoFileName;
        public long videoFileSize;
        public long durationMs;
        public long intervalMs;
        public int thumbWidth;
        public int thumbHeight;
        public int count;
        public boolean completed;
    }

    /**
     * Resolves the writable seek_thumbs directory directly on the USB HDD:
     *   Tier 1: <MovieFolder>/seek_thumbs/ (when directly writable)
     *   Tier 2: <UsbRoot>/Android/data/com.streamvault.tv/files/Content/<Rel>/seek_thumbs/ (Android 9/10 Sony TV USB HDD!)
     *   Tier 3: internal app cache only if no USB storage is writable
     */
    public static File resolveSeekThumbsDir(Context context, File videoFile, boolean isEpisode) {
        if (videoFile == null) return null;
        File parentDir = videoFile.getParentFile();
        if (parentDir != null) {
            File writableMovieDir = com.streamvault.tv.storage.UsbPackPaths.resolveWritableMovieDataDir(context, parentDir);
            if (writableMovieDir != null) {
                File baseDir = new File(writableMovieDir, SEEK_THUMBS_DIR);
                File targetDir = isEpisode
                        ? new File(baseDir, sanitizeSegment(stripExtension(videoFile.getName())))
                        : baseDir;
                if (targetDir.exists() || targetDir.mkdirs()) {
                    return targetDir;
                }
            }
        }
        if (context != null) {
            String key = sanitizeSegment(stripExtension(videoFile.getName())) + "_" + Math.abs(videoFile.getAbsolutePath().hashCode());
            File fallback = new File(context.getFilesDir(), SEEK_THUMBS_DIR + "/" + key);
            if (fallback.exists() || fallback.mkdirs()) {
                return fallback;
            }
        }
        return null;
    }

    /**
     * Returns all candidate seek_thumbs directories for reading (Tier 1 -> Tier 2 -> legacy internal).
     */
    public static java.util.List<File> getReadableSeekThumbsDirs(Context context, File videoFile, boolean isEpisode) {
        java.util.List<File> dirs = new java.util.ArrayList<>();
        if (videoFile == null) return dirs;
        File parentDir = videoFile.getParentFile();
        String epSub = isEpisode ? sanitizeSegment(stripExtension(videoFile.getName())) : null;
        if (parentDir != null) {
            for (File movieDir : com.streamvault.tv.storage.UsbPackPaths.getReadableMovieDataDirs(context, parentDir)) {
                File base = new File(movieDir, SEEK_THUMBS_DIR);
                File candidate = isEpisode ? new File(base, epSub) : base;
                if (candidate.exists() && candidate.isDirectory() && !dirs.contains(candidate)) {
                    dirs.add(candidate);
                }
            }
        }
        if (context != null) {
            String key = sanitizeSegment(stripExtension(videoFile.getName())) + "_" + Math.abs(videoFile.getAbsolutePath().hashCode());
            File legacy = new File(context.getFilesDir(), SEEK_THUMBS_DIR + "/" + key);
            if (legacy.exists() && legacy.isDirectory() && !dirs.contains(legacy)) {
                dirs.add(legacy);
            }
        }
        return dirs;
    }

    public static long computeIntervalMs(long durationMs) {
        if (durationMs <= 0) return 10_000L;
        if (durationMs <= 120_000L) {
            // Short clip (<= 2m): every 2 seconds (at least 1s)
            return Math.max(1_000L, Math.min(2_000L, durationMs / 10L));
        }
        if (durationMs <= 15L * 60_000L) {
            // Short video (2m - 15m): every 5 seconds
            return 5_000L;
        }
        if (durationMs <= 70L * 60_000L) {
            // TV episode (15m - 70m): every 15 seconds (max ~240 thumbs)
            return Math.max(15_000L, (long) Math.ceil(durationMs / (double) MAX_THUMBS_PER_VIDEO));
        }
        // Full movie (> 70m): evenly distributed up to 240 keyframes (e.g. 30s for 2h, 45s for 3h)
        long rawInterval = (long) Math.ceil(durationMs / (double) MAX_THUMBS_PER_VIDEO);
        // Round to neat 5-second multiple for clean timestamps
        long rounded = ((rawInterval + 4_999L) / 5_000L) * 5_000L;
        return Math.max(15_000L, rounded);
    }

    public static File getThumbFile(File thumbsDir, int index) {
        return new File(thumbsDir, String.format(Locale.US, "thumb_%04d.jpg", index));
    }

    public static Manifest readManifest(File thumbsDir) {
        if (thumbsDir == null || !thumbsDir.exists()) return null;
        File mf = new File(thumbsDir, MANIFEST_FILE);
        if (!mf.exists() || !mf.isFile() || mf.length() < 10) return null;
        try {
            String raw = readText(mf);
            if (raw == null || raw.isEmpty()) return null;
            JSONObject obj = new JSONObject(raw);
            Manifest m = new Manifest();
            m.videoFileName = obj.optString("videoFileName", "");
            m.videoFileSize = obj.optLong("videoFileSize", 0L);
            m.durationMs = obj.optLong("durationMs", 0L);
            m.intervalMs = obj.optLong("intervalMs", 15_000L);
            m.thumbWidth = obj.optInt("thumbWidth", THUMB_WIDTH);
            m.thumbHeight = obj.optInt("thumbHeight", THUMB_HEIGHT);
            m.count = obj.optInt("count", 0);
            m.completed = obj.optBoolean("completed", false);
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeManifest(File thumbsDir, Manifest m) {
        if (thumbsDir == null || m == null) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("schemaVersion", 1);
            obj.put("videoFileName", m.videoFileName != null ? m.videoFileName : "");
            obj.put("videoFileSize", m.videoFileSize);
            obj.put("durationMs", m.durationMs);
            obj.put("intervalMs", m.intervalMs);
            obj.put("thumbWidth", m.thumbWidth);
            obj.put("thumbHeight", m.thumbHeight);
            obj.put("count", m.count);
            obj.put("completed", m.completed);

            File mf = new File(thumbsDir, MANIFEST_FILE);
            try (OutputStreamWriter osw = new OutputStreamWriter(new FileOutputStream(mf), StandardCharsets.UTF_8)) {
                osw.write(obj.toString());
                osw.flush();
            }
        } catch (Exception e) {
            Log.w(TAG, "writeManifest failed: " + e.getMessage());
        }
    }

    public static boolean isCompletedForVideo(Context context, File videoFile, boolean isEpisode) {
        if (videoFile == null || !videoFile.exists() || !videoFile.isFile()) return false;
        File dir = resolveSeekThumbsDir(context, videoFile, isEpisode);
        if (dir == null) return false;
        Manifest m = readManifest(dir);
        if (m == null || !m.completed || m.count <= 0) return false;
        if (!videoFile.getName().equals(m.videoFileName) || videoFile.length() != m.videoFileSize) {
            return false;
        }
        // Spot-check first and last thumbnails exist
        File first = getThumbFile(dir, 0);
        File last = getThumbFile(dir, m.count - 1);
        return (first.exists() && first.length() > 0) || (last.exists() && last.length() > 0);
    }

    /**
     * Generates and saves seek-preview thumbnails directly into <MovieFolder>/seek_thumbs/.
     * Safe to call repeatedly: skips already-completed movies and resumes partial runs seamlessly.
     * Automatically pauses while a movie is playing in PlayerActivity to avoid I/O contention.
     */
    public static boolean generateForVideoFile(Context context, File videoFile, boolean isEpisode) {
        if (videoFile == null || !videoFile.exists() || !videoFile.isFile() || videoFile.length() < 4096) {
            return false;
        }
        if (isCompletedForVideo(context, videoFile, isEpisode)) {
            return true;
        }

        File thumbsDir = resolveSeekThumbsDir(context, videoFile, isEpisode);
        if (thumbsDir == null) return false;

        // If video was replaced (different name or size), wipe stale seek_thumbs before regenerating
        Manifest existing = readManifest(thumbsDir);
        if (existing != null && (!videoFile.getName().equals(existing.videoFileName)
                || videoFile.length() != existing.videoFileSize)) {
            clearDirectoryContents(thumbsDir);
            existing = null;
        }

        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(videoFile);
            retriever.setDataSource(fis.getFD());

            String durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (durStr == null || durStr.isEmpty()) {
                return false;
            }
            long durationMs = Long.parseLong(durStr);
            if (durationMs < 2_000L) {
                return false;
            }

            long intervalMs = (existing != null && existing.intervalMs > 0 && existing.durationMs == durationMs)
                    ? existing.intervalMs
                    : computeIntervalMs(durationMs);
            int count = Math.max(1, (int) (durationMs / intervalMs) + 1);
            if (count > MAX_THUMBS_PER_VIDEO + 2) {
                count = MAX_THUMBS_PER_VIDEO + 2;
            }

            Manifest manifest = new Manifest();
            manifest.videoFileName = videoFile.getName();
            manifest.videoFileSize = videoFile.length();
            manifest.durationMs = durationMs;
            manifest.intervalMs = intervalMs;
            manifest.thumbWidth = THUMB_WIDTH;
            manifest.thumbHeight = THUMB_HEIGHT;
            manifest.count = count;
            manifest.completed = false;
            writeManifest(thumbsDir, manifest);

            int extractedCount = 0;
            int consecutiveFailures = 0;

            for (int i = 0; i < count; i++) {
                // Pause politely while active movie playback is running so 4K playback stays 100% smooth
                while (playbackActive) {
                    try { Thread.sleep(1500); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }

                if (!videoFile.exists()) {
                    return false;
                }

                File thumbFile = getThumbFile(thumbsDir, i);
                if (thumbFile.exists() && thumbFile.length() > 500) {
                    extractedCount++;
                    consecutiveFailures = 0;
                    continue;
                }

                long timeMs = Math.min(durationMs - 500L, i * intervalMs);
                if (timeMs < 0) timeMs = 0;
                long timeUs = timeMs * 1000L;

                Bitmap frame = extractScaledKeyframe(retriever, timeUs, THUMB_WIDTH, THUMB_HEIGHT);
                if (frame != null) {
                    boolean saved = saveBitmapJpeg(frame, thumbFile);
                    frame.recycle();
                    if (saved) {
                        extractedCount++;
                        consecutiveFailures = 0;
                    }
                } else {
                    consecutiveFailures++;
                    // If codec is unsupported by MediaMetadataRetriever (first 5 frames all fail), stop cleanly
                    if (extractedCount == 0 && consecutiveFailures >= 5) {
                        Log.w(TAG, "Skipping unsupported video codec for thumbnails: " + videoFile.getName());
                        return false;
                    }
                }

                // Yield briefly so TV UI stays 60 FPS
                try { Thread.sleep(25); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }

            if (extractedCount > 0) {
                manifest.completed = true;
                writeManifest(thumbsDir, manifest);
                Log.i(TAG, "Saved " + extractedCount + " seek thumbnails in " + thumbsDir.getAbsolutePath());
                return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Thumbnail generation error for " + videoFile.getName() + ": " + t.getMessage());
        } finally {
            try { retriever.release(); } catch (Throwable ignored) {}
            try { if (fis != null) fis.close(); } catch (Throwable ignored) {}
        }
        return false;
    }

    private static Bitmap extractScaledKeyframe(MediaMetadataRetriever retriever, long timeUs, int targetW, int targetH) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            // Hardware-scaled keyframe decode (fast & low memory on Sony BRAVIA Android 9 MediaTek SoC!)
            try {
                Bitmap b = retriever.getScaledFrameAtTime(
                        timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetW, targetH);
                if (b != null) return b;
            } catch (Throwable ignored) {}
            // Fallback to PREVIOUS_SYNC (still hardware-scaled — avoids 33MB unscaled 4K bitmap decode stalls!)
            try {
                Bitmap b = retriever.getScaledFrameAtTime(
                        timeUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC, targetW, targetH);
                if (b != null) return b;
            } catch (Throwable ignored) {}
            return null;
        }

        try {
            Bitmap full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (full != null) {
                int w = full.getWidth();
                int h = full.getHeight();
                if (w > targetW || h > targetH) {
                    float scale = Math.min((float) targetW / w, (float) targetH / h);
                    int outW = Math.max(1, Math.round(w * scale));
                    int outH = Math.max(1, Math.round(h * scale));
                    Bitmap scaled = Bitmap.createScaledBitmap(full, outW, outH, true);
                    if (scaled != full) full.recycle();
                    return scaled;
                }
                return full;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean saveBitmapJpeg(Bitmap bitmap, File target) {
        if (bitmap == null || target == null) return false;
        try (FileOutputStream fos = new FileOutputStream(target)) {
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos);
            fos.flush();
            return target.exists() && target.length() > 0;
        } catch (Throwable t) {
            try { target.delete(); } catch (Exception ignored) {}
            return false;
        }
    }

    private static void clearDirectoryContents(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            try { f.delete(); } catch (Exception ignored) {}
        }
    }

    private static String stripExtension(String fileName) {
        if (fileName == null) return "video";
        String n = fileName;
        if (n.toLowerCase().endsWith(".fdmdownload") || n.toLowerCase().endsWith(".crdownload") || n.toLowerCase().endsWith(".part")) {
            int dot = n.lastIndexOf('.');
            if (dot > 0) n = n.substring(0, dot);
        }
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    private static String sanitizeSegment(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "video";
        String c = raw.trim().replaceAll("[^a-zA-Z0-9._-]+", "_");
        if (c.length() > 56) c = c.substring(0, 56);
        return c.isEmpty() ? "video" : c;
    }

    private static String readText(File file) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Jellyfin-compatible .trickplay sprite-sheet source:
     *   <MovieOrShowFolder>/<VideoBaseName>.trickplay/<TileW> - <Cols>x<Rows>/0.jpg .. N.jpg
     *
     * Uses Android's BitmapRegionDecoder to crop ONLY the requested 320x180 tile (~115 KB RGB_565)
     * in ~1-2 ms without ever decoding the full 3200x1800 sprite sheet into RAM.
     */
    private static final class TrickplaySource {
        private static final Pattern GRID_DIR_PATTERN = Pattern.compile("^(\\d+)\\s*-\\s*(\\d+)\\s*[xX]\\s*(\\d+)$");
        private static final Pattern SHEET_FILE_PATTERN = Pattern.compile("^(\\d+)\\.(jpg|jpeg|webp|png)$", Pattern.CASE_INSENSITIVE);
        private static final long DEFAULT_INTERVAL_MS = 10_000L;

        final File gridDir;
        final int cols;
        final int rows;
        final int tilesPerSheet;
        final int tileWidth;
        final int tileHeight;
        final List<File> sheetFiles;

        private int cachedSheetIdx = -1;
        private BitmapRegionDecoder cachedDecoder = null;

        private TrickplaySource(File gridDir, int cols, int rows, int tileWidth, int tileHeight, List<File> sheetFiles) {
            this.gridDir = gridDir;
            this.cols = cols;
            this.rows = rows;
            this.tilesPerSheet = cols * rows;
            this.tileWidth = tileWidth;
            this.tileHeight = tileHeight;
            this.sheetFiles = sheetFiles;
        }

        static TrickplaySource discover(Context context, File videoFile, boolean isEpisode) {
            if (videoFile == null) return null;
            File parentDir = videoFile.getParentFile();
            if (parentDir == null) return null;

            String baseName = stripExtension(videoFile.getName());
            String targetDirName = baseName + ".trickplay";

            List<File> searchDirs = com.streamvault.tv.storage.UsbPackPaths.getReadableMovieDataDirs(context, parentDir);
            List<File> trickplayDirs = new ArrayList<>();

            // Priority 1: Exact or case-insensitive <VideoBaseName>.trickplay
            for (File dir : searchDirs) {
                if (dir == null || !dir.exists() || !dir.isDirectory()) continue;
                File exact = new File(dir, targetDirName);
                if (exact.exists() && exact.isDirectory() && !trickplayDirs.contains(exact)) {
                    trickplayDirs.add(exact);
                }
                File[] children = dir.listFiles();
                if (children == null) continue;
                for (File c : children) {
                    if (!c.isDirectory()) continue;
                    String cName = c.getName();
                    if (cName.equalsIgnoreCase(targetDirName) && !trickplayDirs.contains(c)) {
                        trickplayDirs.add(c);
                    }
                }
            }

            // Priority 2 (Movies only): Any *.trickplay folder in the movie directory
            if (!isEpisode) {
                for (File dir : searchDirs) {
                    if (dir == null || !dir.exists() || !dir.isDirectory()) continue;
                    File[] children = dir.listFiles();
                    if (children == null) continue;
                    for (File c : children) {
                        if (c.isDirectory() && c.getName().toLowerCase(Locale.ROOT).endsWith(".trickplay") && !trickplayDirs.contains(c)) {
                            trickplayDirs.add(c);
                        }
                    }
                }
            }

            TrickplaySource best = null;
            for (File tpDir : trickplayDirs) {
                TrickplaySource cand = parseTrickplayDir(tpDir);
                if (cand != null) {
                    if (best == null || cand.sheetFiles.size() > best.sheetFiles.size()) {
                        best = cand;
                    }
                    // If exact match succeeded with sheets, use it right away
                    if (tpDir.getName().equalsIgnoreCase(targetDirName)) {
                        return cand;
                    }
                }
            }
            return best;
        }

        private static TrickplaySource parseTrickplayDir(File tpDir) {
            File[] subDirs = tpDir.listFiles();
            if (subDirs == null) return null;

            File chosenGridDir = null;
            int chosenCols = 0;
            int chosenRows = 0;
            int bestWidthDiff = Integer.MAX_VALUE;

            for (File sub : subDirs) {
                if (!sub.isDirectory()) continue;
                Matcher m = GRID_DIR_PATTERN.matcher(sub.getName().trim());
                if (!m.matches()) continue;
                try {
                    int w = Integer.parseInt(m.group(1));
                    int cols = Integer.parseInt(m.group(2));
                    int rows = Integer.parseInt(m.group(3));
                    if (cols <= 0 || rows <= 0 || w <= 0) continue;
                    int diff = Math.abs(w - THUMB_WIDTH);
                    if (chosenGridDir == null || diff < bestWidthDiff) {
                        chosenGridDir = sub;
                        chosenCols = cols;
                        chosenRows = rows;
                        bestWidthDiff = diff;
                    }
                } catch (NumberFormatException ignored) {}
            }

            if (chosenGridDir == null) return null;

            File[] rawFiles = chosenGridDir.listFiles();
            if (rawFiles == null || rawFiles.length == 0) return null;

            List<File> sheets = new ArrayList<>();
            for (File f : rawFiles) {
                if (!f.isFile() || f.length() < 200) continue;
                Matcher fm = SHEET_FILE_PATTERN.matcher(f.getName());
                if (fm.matches()) {
                    sheets.add(f);
                }
            }
            if (sheets.isEmpty()) return null;

            Collections.sort(sheets, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Integer.compare(parseLeadingInt(a.getName()), parseLeadingInt(b.getName()));
                }
            });

            // Read sheet 0 dimensions with 0 bitmap RAM allocation
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(sheets.get(0).getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int tileW = bounds.outWidth / chosenCols;
            int tileH = bounds.outHeight / chosenRows;
            if (tileW <= 0 || tileH <= 0) return null;

            Log.i(TAG, "Loaded Jellyfin trickplay: " + chosenGridDir.getAbsolutePath()
                    + " (" + sheets.size() + " sheets, " + chosenCols + "x" + chosenRows
                    + ", tile=" + tileW + "x" + tileH + ")");
            return new TrickplaySource(chosenGridDir, chosenCols, chosenRows, tileW, tileH, sheets);
        }

        private static int parseLeadingInt(String name) {
            int dot = name.indexOf('.');
            String num = dot > 0 ? name.substring(0, dot) : name;
            try {
                return Integer.parseInt(num);
            } catch (Exception e) {
                return Integer.MAX_VALUE;
            }
        }

        long resolveIntervalMs(long durationMs) {
            if (durationMs <= 0) return DEFAULT_INTERVAL_MS;
            int totalSheets = sheetFiles.size();
            long maxCapacity = (long) totalSheets * tilesPerSheet;
            long minCapacity = (long) Math.max(0, totalSheets - 1) * tilesPerSheet;
            long tilesAtDefault = (durationMs + DEFAULT_INTERVAL_MS - 1L) / DEFAULT_INTERVAL_MS;
            if (tilesAtDefault > minCapacity && tilesAtDefault <= maxCapacity + 2) {
                return DEFAULT_INTERVAL_MS;
            }
            // Adaptive fallback if Jellyfin was configured with a custom interval (e.g. 5s, 15s, 30s)
            long estimatedTiles = Math.max(1L, minCapacity + Math.max(1L, tilesPerSheet / 2L));
            long computed = Math.round(durationMs / (double) estimatedTiles);
            return Math.max(1_000L, Math.min(60_000L, computed));
        }

        int computeTileIndex(long clampedPosMs, long durationMs) {
            long intervalMs = resolveIntervalMs(durationMs);
            int maxByDuration = Math.max(0, (int) ((Math.max(0L, durationMs - 1L)) / intervalMs));
            int maxBySheets = Math.max(0, (sheetFiles.size() * tilesPerSheet) - 1);
            int maxIdx = Math.min(maxByDuration, maxBySheets);
            int idx = (int) (clampedPosMs / intervalMs);
            return Math.max(0, Math.min(maxIdx, idx));
        }

        /**
         * Decodes a single 320x180 tile from the sprite sheet using BitmapRegionDecoder (~1-2 ms, ~115 KB).
         * Must be called on the single-threaded loaderExecutor.
         */
        Bitmap decodeTile(int tileIdx) {
            if (tileIdx < 0 || sheetFiles.isEmpty()) return null;
            int sheetIdx = tileIdx / tilesPerSheet;
            if (sheetIdx >= sheetFiles.size()) {
                sheetIdx = sheetFiles.size() - 1;
            }
            int inSheet = tileIdx % tilesPerSheet;
            int row = inSheet / cols;
            int col = inSheet % cols;

            try {
                if (cachedDecoder == null || cachedSheetIdx != sheetIdx) {
                    recycleDecoder();
                    File sheetFile = sheetFiles.get(sheetIdx);
                    if (!sheetFile.exists() || sheetFile.length() < 200) return null;
                    cachedDecoder = BitmapRegionDecoder.newInstance(sheetFile.getAbsolutePath(), false);
                    cachedSheetIdx = sheetIdx;
                }
                if (cachedDecoder == null) return null;

                int sw = cachedDecoder.getWidth();
                int sh = cachedDecoder.getHeight();
                if (sw <= 0 || sh <= 0) return null;

                int maxCols = Math.max(1, sw / tileWidth);
                int maxRows = Math.max(1, sh / tileHeight);
                int safeCol = Math.min(col, maxCols - 1);
                int safeRow = Math.min(row, maxRows - 1);

                int left = safeCol * tileWidth;
                int top = safeRow * tileHeight;
                int right = Math.min(sw, left + tileWidth);
                int bottom = Math.min(sh, top + tileHeight);
                if (right <= left || bottom <= top) return null;

                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
                return cachedDecoder.decodeRegion(new Rect(left, top, right, bottom), opts);
            } catch (Throwable t) {
                Log.w(TAG, "Trickplay decodeTile(" + tileIdx + ") error: " + t.getMessage());
                recycleDecoder();
                return null;
            }
        }

        void recycleDecoder() {
            if (cachedDecoder != null) {
                try {
                    cachedDecoder.recycle();
                } catch (Throwable ignored) {}
                cachedDecoder = null;
            }
            cachedSheetIdx = -1;
        }
    }

    private static boolean hasActualSeekThumbFiles(File thumbsDir) {
        if (thumbsDir == null || !thumbsDir.exists() || !thumbsDir.isDirectory()) return false;
        File f0 = getThumbFile(thumbsDir, 0);
        if (f0.exists() && f0.length() > 300) return true;
        File[] files = thumbsDir.listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f.isFile() && f.length() > 300) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.startsWith("thumb_") && n.endsWith(".jpg")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Ultra-fast runtime seek preview loader for PlayerActivity:
     * 1. Checks in-memory LruCache (0ms)
     * 2. Priority 1: Loads single 320x180 tile from Jellyfin .trickplay sprite sheet via BitmapRegionDecoder (~1-2ms, ~115 KB RAM)
     * 3. Priority 2: Loads pre-generated JPEG from <MovieFolder>/seek_thumbs/thumb_XXXX.jpg (< 3ms)
     * Never opens MediaMetadataRetriever during active 4K playback!
     */
    public static class SeekPreviewLoader {

        public interface Callback {
            void onThumbnailReady(Bitmap bitmap, long positionMs);
        }

        private final Context appContext;
        private final File videoFile;
        private final boolean isEpisode;
        private final File thumbsDir;
        private final TrickplaySource trickplaySource;
        private volatile Manifest manifest;
        private final boolean cachedHasSeekThumbFiles;
        private final LruCache<Integer, Bitmap> memoryCache;
        private final ExecutorService loaderExecutor = Executors.newSingleThreadExecutor();
        private final Handler mainHandler = new Handler(Looper.getMainLooper());
        private final AtomicInteger requestToken = new AtomicInteger(0);

        private MediaMetadataRetriever onDemandRetriever;
        private FileInputStream onDemandFis;
        private boolean onDemandFailedPermanently = false;
        private volatile boolean released = false;

        public SeekPreviewLoader(Context context, String videoPath, boolean isEpisode) {
            this.appContext = context.getApplicationContext();
            this.isEpisode = isEpisode;
            File vf = null;
            if (videoPath != null && !videoPath.startsWith("http://") && !videoPath.startsWith("https://")) {
                String clean = videoPath.startsWith("file://") ? videoPath.substring(7) : videoPath;
                File candidate = new File(clean);
                if (candidate.exists() && candidate.isFile()) {
                    vf = candidate;
                }
            }
            this.videoFile = vf;
            this.trickplaySource = vf != null ? TrickplaySource.discover(appContext, vf, isEpisode) : null;
            this.thumbsDir = vf != null ? resolveSeekThumbsDir(appContext, vf, isEpisode) : null;

            Manifest foundManifest = null;
            boolean foundRealThumbs = false;
            if (vf != null) {
                List<File> readableDirs = getReadableSeekThumbsDirs(appContext, vf, isEpisode);
                if (thumbsDir != null && !readableDirs.contains(thumbsDir)) {
                    readableDirs.add(thumbsDir);
                }
                for (File dir : readableDirs) {
                    Manifest m = readManifest(dir);
                    if (m != null && m.count > 0 && hasActualSeekThumbFiles(dir)) {
                        foundManifest = m;
                        foundRealThumbs = true;
                        break;
                    }
                }
            }
            this.manifest = foundManifest;
            this.cachedHasSeekThumbFiles = foundRealThumbs;
            this.memoryCache = new LruCache<>(40);
        }

        public boolean isAvailable() {
            return videoFile != null && videoFile.exists();
        }

        public boolean hasPreGeneratedThumbs() {
            if (videoFile == null) return false;
            return trickplaySource != null || cachedHasSeekThumbFiles;
        }

        public void loadPreviewForPosition(long positionMs, long durationMs, Callback callback) {
            if (released || callback == null || videoFile == null || durationMs <= 0) return;

            final int token = requestToken.incrementAndGet();
            final long clampedPos = Math.max(0, Math.min(durationMs, positionMs));

            // Priority 1: Jellyfin .trickplay sprite sheet (BitmapRegionDecoder ~1-2ms, ~115 KB RAM)
            if (trickplaySource != null) {
                final int tileIdx = trickplaySource.computeTileIndex(clampedPos, durationMs);
                Bitmap cached = memoryCache.get(tileIdx);
                if (cached != null && !cached.isRecycled()) {
                    callback.onThumbnailReady(cached, clampedPos);
                    return;
                }
                loaderExecutor.execute(() -> {
                    if (released || token != requestToken.get()) return;
                    Bitmap tile = trickplaySource.decodeTile(tileIdx);
                    if (tile != null && !tile.isRecycled()) {
                        memoryCache.put(tileIdx, tile);
                        if (!released && token == requestToken.get()) {
                            final Bitmap finalBmp = tile;
                            mainHandler.post(() -> {
                                if (!released && token == requestToken.get()) {
                                    callback.onThumbnailReady(finalBmp, clampedPos);
                                }
                            });
                        }
                    }
                });
                return;
            }

            if (!cachedHasSeekThumbFiles) return;

            // Priority 2: Pre-generated DIVA seek_thumbs/thumb_XXXX.jpg
            Manifest m = this.manifest;
            long intervalMs = (m != null && m.intervalMs > 0) ? m.intervalMs : computeIntervalMs(durationMs);
            int maxIdx = (m != null && m.count > 0) ? (m.count - 1) : Math.max(0, (int) (durationMs / intervalMs));
            final int thumbIdx = Math.max(0, Math.min(maxIdx, (int) Math.round(clampedPos / (double) intervalMs)));

            // 1. Instant 0ms memory cache hit
            Bitmap cached = memoryCache.get(thumbIdx);
            if (cached != null && !cached.isRecycled()) {
                callback.onThumbnailReady(cached, clampedPos);
                return;
            }

            // 2. Lightweight background disk JPEG read ONLY (NEVER opens MediaMetadataRetriever during
            //    active 4K playback so hardware video decoders on Android TV are never starved!)
            loaderExecutor.execute(() -> {
                if (released || token != requestToken.get()) return;

                List<File> searchDirs = getReadableSeekThumbsDirs(appContext, videoFile, isEpisode);
                if (thumbsDir != null && !searchDirs.contains(thumbsDir)) {
                    searchDirs.add(thumbsDir);
                }

                Bitmap bmp = null;
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.RGB_565;

                // Exact index match
                for (File dir : searchDirs) {
                    File thumbFile = getThumbFile(dir, thumbIdx);
                    if (thumbFile.exists() && thumbFile.length() > 300) {
                        bmp = BitmapFactory.decodeFile(thumbFile.getAbsolutePath(), opts);
                        if (bmp != null) break;
                    }
                }

                // Nearest neighbor match (±1..4)
                if (bmp == null) {
                    outer:
                    for (int delta = 1; delta <= 4; delta++) {
                        for (int sign : new int[]{-1, 1}) {
                            int cand = thumbIdx + (sign * delta);
                            if (cand < 0) continue;
                            for (File dir : searchDirs) {
                                File near = getThumbFile(dir, cand);
                                if (near.exists() && near.length() > 300) {
                                    bmp = BitmapFactory.decodeFile(near.getAbsolutePath(), opts);
                                    if (bmp != null) break outer;
                                }
                            }
                        }
                    }
                }

                if (bmp != null && !bmp.isRecycled()) {
                    memoryCache.put(thumbIdx, bmp);
                    if (!released && token == requestToken.get()) {
                        final Bitmap finalBmp = bmp;
                        mainHandler.post(() -> {
                            if (!released && token == requestToken.get()) {
                                callback.onThumbnailReady(finalBmp, clampedPos);
                            }
                        });
                    }
                }
            });
        }

        private Bitmap extractOnDemandAndCache(int thumbIdx, long positionMs, long durationMs, long intervalMs) {
            try {
                if (onDemandRetriever == null) {
                    onDemandRetriever = new MediaMetadataRetriever();
                    onDemandFis = new FileInputStream(videoFile);
                    onDemandRetriever.setDataSource(onDemandFis.getFD());
                }
                long sampleMs = Math.min(durationMs - 500L, thumbIdx * intervalMs);
                if (sampleMs < 0) sampleMs = positionMs;
                Bitmap b = extractScaledKeyframe(onDemandRetriever, sampleMs * 1000L, THUMB_WIDTH, THUMB_HEIGHT);
                if (b != null && thumbsDir != null) {
                    // Save straight into <MovieFolder>/seek_thumbs/ so next scrub is instant!
                    if (this.manifest == null) {
                        Manifest m = new Manifest();
                        m.videoFileName = videoFile.getName();
                        m.videoFileSize = videoFile.length();
                        m.durationMs = durationMs;
                        m.intervalMs = intervalMs;
                        m.thumbWidth = THUMB_WIDTH;
                        m.thumbHeight = THUMB_HEIGHT;
                        m.count = Math.max(1, (int) (durationMs / intervalMs) + 1);
                        m.completed = false;
                        writeManifest(thumbsDir, m);
                        this.manifest = m;
                    }
                    saveBitmapJpeg(b, getThumbFile(thumbsDir, thumbIdx));
                }
                return b;
            } catch (Throwable t) {
                onDemandFailedPermanently = true;
                Log.w(TAG, "On-demand seek preview failed: " + t.getMessage());
                return null;
            }
        }

        public void release() {
            released = true;
            requestToken.incrementAndGet();
            loaderExecutor.execute(() -> {
                try {
                    if (trickplaySource != null) trickplaySource.recycleDecoder();
                } catch (Throwable ignored) {}
                try {
                    if (onDemandRetriever != null) onDemandRetriever.release();
                } catch (Throwable ignored) {}
                try {
                    if (onDemandFis != null) onDemandFis.close();
                } catch (Throwable ignored) {}
                onDemandRetriever = null;
                onDemandFis = null;
            });
            loaderExecutor.shutdown();
            memoryCache.evictAll();
        }
    }
}
