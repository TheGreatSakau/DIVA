package com.streamvault.tv.storage;

import android.content.Context;

import com.streamvault.tv.scanner.MediaScanner;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves writable storage directly on the USB HDD across all Android versions:
 *
 *   Tier 1 (Preferred whenever writable — Android 11+ All Files Access, Emulator, PC):
 *     Directly inside <UsbRoot>/Content/... (e.g. Content/Cast/, Content/Movies/<Movie>/seek_thumbs/)
 *
 *   Tier 2 (Official Android 9/10 Sony BRAVIA USB HDD app storage — ZERO internal TV space wasted!):
 *     Directly on the SAME USB HDD inside:
 *     <UsbRoot>/Android/data/com.streamvault.tv/files/Content/...
 *
 *   Tier 3 (Last-resort fallback only if no USB storage is writable):
 *     App internal storage: context.getFilesDir()/...
 *
 * Read operations check Tier 1 first, then Tier 2, then Tier 3 so files written on PC or TV
 * work together seamlessly.
 */
public class UsbPackPaths {

    private static final ConcurrentHashMap<String, Boolean> WRITABLE_CACHE = new ConcurrentHashMap<>();
    private static final long EXT_DIRS_CACHE_TTL_MS = 60_000L;
    private static volatile File[] cachedExternalFilesDirs = null;
    private static volatile long cachedExternalFilesDirsTimeMs = 0L;

    public static void clearCache() {
        WRITABLE_CACHE.clear();
        cachedExternalFilesDirs = null;
        cachedExternalFilesDirsTimeMs = 0L;
    }

    private static File[] getCachedExternalFilesDirs(Context context) {
        if (context == null) return null;
        long now = android.os.SystemClock.elapsedRealtime();
        File[] cached = cachedExternalFilesDirs;
        if (cached != null && (now - cachedExternalFilesDirsTimeMs) < EXT_DIRS_CACHE_TTL_MS) {
            return cached;
        }
        synchronized (UsbPackPaths.class) {
            cached = cachedExternalFilesDirs;
            if (cached != null && (now - cachedExternalFilesDirsTimeMs) < EXT_DIRS_CACHE_TTL_MS) {
                return cached;
            }
            File[] raw = null;
            try {
                raw = context.getApplicationContext().getExternalFilesDirs(null);
            } catch (Throwable ignored) {}
            List<File> valid = new ArrayList<>();
            if (raw != null) {
                for (File f : raw) {
                    if (f == null) continue;
                    String p = f.getAbsolutePath();
                    if (p.startsWith("/dev/null")) continue;
                    valid.add(f);
                }
            }
            File[] result = valid.toArray(new File[0]);
            cachedExternalFilesDirs = result;
            cachedExternalFilesDirsTimeMs = now;
            return result;
        }
    }

    /**
     * Tests real write capability (Android 9 sdcardfs can return true on File.canWrite()
     * even when creating files fails with EACCES!). Cached per directory path.
     */
    public static boolean isActuallyWritable(File dir) {
        if (dir == null) return false;
        String key = dir.getAbsolutePath();
        Boolean cached = WRITABLE_CACHE.get(key);
        if (cached != null) return cached;

        boolean ok = false;
        try {
            if (!dir.exists()) {
                dir.mkdirs();
            }
            if (dir.exists() && dir.isDirectory()) {
                File probe = new File(dir, ".diva_write_probe_" + Thread.currentThread().getId());
                try (FileOutputStream fos = new FileOutputStream(probe)) {
                    fos.write(1);
                    fos.flush();
                }
                ok = probe.exists() && probe.length() > 0;
                //noinspection ResultOfMethodCallIgnored
                probe.delete();
            }
        } catch (Throwable ignored) {
            ok = false;
        }
        WRITABLE_CACHE.put(key, ok);
        return ok;
    }

    /**
     * Given a path like /storage/yCEDC.../Content/Movies/Bandar, returns the relative path
     * beneath Content (e.g. "Movies/Bandar"), or null if not inside a Content directory.
     */
    public static String extractRelativeUnderContent(File folder) {
        if (folder == null) return null;
        String p = folder.getAbsolutePath().replace('\\', '/');
        String lower = p.toLowerCase();
        int idx = lower.indexOf("/content/");
        if (idx >= 0) {
            return p.substring(idx + "/content/".length());
        }
        if (lower.endsWith("/content")) {
            return "";
        }
        return null;
    }

    /**
     * Finds the official Android app-owned writable files directory on the SAME USB HDD
     * as the given file/folder (e.g. /storage/yCEDC.../Android/data/com.streamvault.tv/files).
     */
    public static File findMatchingUsbAppFilesDir(Context context, File referenceOnDrive) {
        if (context == null) return null;
        File[] extDirs = getCachedExternalFilesDirs(context);
        if (extDirs == null || extDirs.length == 0) return null;

        String refPath = referenceOnDrive != null ? referenceOnDrive.getAbsolutePath().replace('\\', '/') : null;
        String refVolumeRoot = extractVolumeRoot(refPath);

        // 1. Exact volume match (e.g. both on /storage/yCEDC3809DC37EA7B)
        if (refVolumeRoot != null) {
            for (File d : extDirs) {
                if (d == null) continue;
                String dPath = d.getAbsolutePath().replace('\\', '/');
                if (dPath.startsWith(refVolumeRoot + "/") && isActuallyWritable(d)) {
                    return d;
                }
            }
        }

        // 2. Any writable removable USB volume (non-emulated)
        for (File d : extDirs) {
            if (d == null) continue;
            String dPath = d.getAbsolutePath().replace('\\', '/');
            if (!dPath.contains("/emulated/") && isActuallyWritable(d)) {
                return d;
            }
        }
        return null;
    }

    private static String extractVolumeRoot(String path) {
        if (path == null) return null;
        if (path.startsWith("/storage/")) {
            int secondSlash = path.indexOf('/', "/storage/".length());
            if (secondSlash > 0) {
                return path.substring(0, secondSlash);
            }
        } else if (path.startsWith("/mnt/media_rw/")) {
            int secondSlash = path.indexOf('/', "/mnt/media_rw/".length());
            if (secondSlash > 0) {
                return path.substring(0, secondSlash);
            }
        }
        return null;
    }

    /**
     * Resolves the writable directory for a movie/show's metadata or seek_thumbs:
     *   1. <MovieFolder> directly (if writable)
     *   2. <UsbRoot>/Android/data/com.streamvault.tv/files/Content/<RelativePath> (on the USB HDD!)
     *   3. context.getFilesDir()/Content/<RelativePath> (last-resort fallback)
     */
    public static File resolveWritableMovieDataDir(Context context, File movieFolder) {
        if (movieFolder != null && isActuallyWritable(movieFolder)) {
            return movieFolder;
        }
        String rel = extractRelativeUnderContent(movieFolder);
        if (rel == null || rel.isEmpty()) {
            rel = movieFolder != null ? ("Movies/" + movieFolder.getName()) : "Movies/unknown";
        }

        File usbAppFiles = findMatchingUsbAppFilesDir(context, movieFolder);
        if (usbAppFiles != null) {
            File target = new File(usbAppFiles, "Content/" + rel);
            if (target.exists() || target.mkdirs()) {
                return target;
            }
        }

        if (context != null) {
            File internal = new File(context.getFilesDir(), "Content/" + rel);
            if (internal.exists() || internal.mkdirs()) {
                return internal;
            }
        }
        return movieFolder;
    }

    /**
     * Returns all candidate directories (in priority order: Tier 1 -> Tier 2 -> Tier 3)
     * where metadata.json or seek_thumbs for a movie folder may exist for reading.
     */
    public static List<File> getReadableMovieDataDirs(Context context, File movieFolder) {
        List<File> dirs = new ArrayList<>();
        if (movieFolder != null && movieFolder.exists() && movieFolder.isDirectory()) {
            dirs.add(movieFolder);
        }
        String rel = extractRelativeUnderContent(movieFolder);
        if (rel == null || rel.isEmpty()) {
            rel = movieFolder != null ? ("Movies/" + movieFolder.getName()) : null;
        }
        if (rel != null) {
            File usbAppFiles = findMatchingUsbAppFilesDir(context, movieFolder);
            if (usbAppFiles != null) {
                File usbMirror = new File(usbAppFiles, "Content/" + rel);
                if (usbMirror.exists() && usbMirror.isDirectory() && !dirs.contains(usbMirror)) {
                    dirs.add(usbMirror);
                }
            }
            if (context != null) {
                File internal = new File(context.getFilesDir(), "Content/" + rel);
                if (internal.exists() && internal.isDirectory() && !dirs.contains(internal)) {
                    dirs.add(internal);
                }
            }
        }
        return dirs;
    }

    /**
     * Resolves the writable shared Cast directory directly on the USB HDD:
     *   1. <ContentDir>/Cast (if writable)
     *   2. <UsbRoot>/Android/data/com.streamvault.tv/files/Content/Cast (on the USB HDD!)
     *   3. context.getFilesDir()/shared_cast (last-resort fallback)
     */
    public static File resolveWritableSharedCastDir(Context context, File referenceMovieFolder) {
        File contentRoot = SharedCastStore.findContentRoot(context, referenceMovieFolder);
        if (contentRoot != null && isActuallyWritable(contentRoot)) {
            File directCast = new File(contentRoot, SharedCastStore.CAST_ROOT_DIR_NAME);
            if ((directCast.exists() || directCast.mkdirs()) && isActuallyWritable(directCast)) {
                return directCast;
            }
        }

        File usbAppFiles = findMatchingUsbAppFilesDir(context, contentRoot != null ? contentRoot : referenceMovieFolder);
        if (usbAppFiles != null) {
            File usbCast = new File(usbAppFiles, "Content/" + SharedCastStore.CAST_ROOT_DIR_NAME);
            if (usbCast.exists() || usbCast.mkdirs()) {
                return usbCast;
            }
        }

        if (context != null) {
            File fallback = new File(context.getFilesDir(), "shared_cast");
            if (fallback.exists() || fallback.mkdirs()) {
                return fallback;
            }
        }
        return null;
    }

    /**
     * Returns all candidate shared Cast directories (Tier 1 -> Tier 2 -> Tier 3) for reading.
     */
    public static List<File> getReadableSharedCastDirs(Context context, File referenceMovieFolder) {
        List<File> dirs = new ArrayList<>();
        File contentRoot = SharedCastStore.findContentRoot(context, referenceMovieFolder);
        if (contentRoot != null) {
            File directCast = new File(contentRoot, SharedCastStore.CAST_ROOT_DIR_NAME);
            if (directCast.exists() && directCast.isDirectory()) {
                dirs.add(directCast);
            }
        }
        File usbAppFiles = findMatchingUsbAppFilesDir(context, contentRoot != null ? contentRoot : referenceMovieFolder);
        if (usbAppFiles != null) {
            File usbCast = new File(usbAppFiles, "Content/" + SharedCastStore.CAST_ROOT_DIR_NAME);
            if (usbCast.exists() && usbCast.isDirectory() && !dirs.contains(usbCast)) {
                dirs.add(usbCast);
            }
        }
        if (context != null) {
            File internal = new File(context.getFilesDir(), "shared_cast");
            if (internal.exists() && internal.isDirectory() && !dirs.contains(internal)) {
                dirs.add(internal);
            }
        }
        return dirs;
    }
}
