package com.streamvault.tv.storage;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Log;

import com.streamvault.tv.models.CastMember;
import com.streamvault.tv.scanner.MediaScanner;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * Shared, persistent, space-optimized cast library stored once at:
 *   <ContentDir>/Cast/
 *     ├── index.json                 (compact deduplicated catalog keyed by TMDB personId / name)
 *     ├── 3223_Robert_Downey_Jr.jpg  (160px-max compact JPEG ~4-6KB, shared across all movies)
 *     └── ...
 *
 * Kept permanently even when movies are deleted so future movies featuring the same cast
 * reuse existing portraits & records with zero re-downloads and zero duplicate disk usage.
 */
public class SharedCastStore {

    private static final String TAG = "SharedCastStore";
    public static final String CAST_ROOT_DIR_NAME = "Cast";
    public static final String INDEX_FILE_NAME = "index.json";
    private static final int MAX_PORTRAIT_WIDTH = 160;
    private static final int MAX_PORTRAIT_HEIGHT = 240;
    private static final int PORTRAIT_JPEG_QUALITY = 72;

    private static final Object LOCK = new Object();
    private static String loadedCastDirPath = null;
    private static JSONObject indexRoot = null;
    private static JSONObject peopleObj = null;
    private static final Map<String, String> nameToKeyMap = new HashMap<>();

    public static class StoredCastResult {
        public final int personId;
        public final String photoFileName; // filename relative to Content/Cast/
        public final String localUri;      // file:///.../Content/Cast/<photoFileName>
        public final String remoteUrl;

        public StoredCastResult(int personId, String photoFileName, String localUri, String remoteUrl) {
            this.personId = personId;
            this.photoFileName = photoFileName;
            this.localUri = localUri;
            this.remoteUrl = remoteUrl;
        }
    }

    /**
     * Finds the Content root directory for a given movie/show folder
     * (e.g. /storage/.../Content/Movies/Oppenheimer -> /storage/.../Content).
     */
    public static File findContentRoot(Context context, File movieFolder) {
        File cur = movieFolder;
        for (int depth = 0; depth < 4 && cur != null; depth++) {
            if ("Content".equalsIgnoreCase(cur.getName()) && cur.isDirectory()) {
                return cur;
            }
            cur = cur.getParentFile();
        }
        if (context != null) {
            File active = MediaScanner.findActiveContentDirectory(context);
            if (active != null && active.exists() && active.isDirectory()) {
                return active;
            }
        }
        return null;
    }

    /**
     * Resolves the writable shared Cast directory directly on the USB HDD:
     *   1. <ContentDir>/Cast (when directly writable)
     *   2. <UsbRoot>/Android/data/com.streamvault.tv/files/Content/Cast (Android 9/10 Sony TV USB HDD!)
     *   3. app internal fallback only if no USB drive is writable
     */
    public static File resolveSharedCastDir(Context context, File movieFolder) {
        return UsbPackPaths.resolveWritableSharedCastDir(context, movieFolder);
    }

    private static void ensureIndexLoadedLocked(File castDir) {
        String dirPath = castDir.getAbsolutePath();
        if (indexRoot != null && dirPath.equals(loadedCastDirPath)) {
            return;
        }
        loadedCastDirPath = dirPath;
        nameToKeyMap.clear();
        indexRoot = new JSONObject();
        peopleObj = new JSONObject();

        File indexFile = new File(castDir, INDEX_FILE_NAME);
        if (indexFile.exists() && indexFile.isFile() && indexFile.length() > 2) {
            try {
                String raw = readTextFile(indexFile);
                if (raw != null && !raw.isEmpty()) {
                    JSONObject parsed = new JSONObject(raw);
                    JSONObject p = parsed.optJSONObject("people");
                    if (p != null) {
                        indexRoot = parsed;
                        peopleObj = p;
                        Iterator<String> keys = peopleObj.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            JSONObject entry = peopleObj.optJSONObject(k);
                            if (entry != null) {
                                String norm = normalizeName(entry.optString("name", ""));
                                if (!norm.isEmpty()) {
                                    // Prefer id:<num> entries over name-only keys if both ever existed
                                    if (!nameToKeyMap.containsKey(norm) || k.startsWith("id:")) {
                                        nameToKeyMap.put(norm, k);
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Resetting unreadable Cast/index.json: " + e.getMessage());
            }
        }

        try {
            indexRoot.put("schemaVersion", 1);
            indexRoot.put("people", peopleObj);
        } catch (Exception ignored) {}
    }

    private static void flushIndexLocked(File castDir) {
        if (castDir == null || indexRoot == null) return;
        File indexFile = new File(castDir, INDEX_FILE_NAME);
        // Compact JSON (no indentation) to minimize disk footprint on the HDD
        writeTextFileAtomic(indexFile, indexRoot.toString());
    }

    /**
     * Checks if an actor already exists in Content/Cast/ (with local photo if applicable)
     * without making any network requests.
     */
    public static boolean hasStoredActor(Context context, File movieFolder, int personId, String actorName, String photoFileHint, String remoteProfileUrl) {
        File castDir = resolveSharedCastDir(context, movieFolder);
        if (castDir == null) return false;

        // Fast direct photo hint check
        if (photoFileHint != null && !photoFileHint.isEmpty()) {
            File f = new File(castDir, photoFileHint);
            if (f.exists() && f.isFile() && f.length() > 0) {
                return true;
            }
        }

        synchronized (LOCK) {
            ensureIndexLoadedLocked(castDir);
            String key = findExistingKeyLocked(personId, actorName);
            if (key == null) return false;
            JSONObject entry = peopleObj.optJSONObject(key);
            if (entry == null) return false;
            String photo = entry.optString("photo", "");
            if (!photo.isEmpty()) {
                File f = new File(castDir, photo);
                return f.exists() && f.isFile() && f.length() > 0;
            }
            // Actor had no portrait URL on TMDB -> entry itself is complete
            String storedRemote = entry.optString("profileUrl", "");
            return (remoteProfileUrl == null || remoteProfileUrl.isEmpty()) && storedRemote.isEmpty();
        }
    }

    /**
     * Resolves an actor's local portrait file across Tier 1 (Content/Cast), Tier 2 (USB HDD app Content/Cast),
     * and Tier 3 (internal cache) for fast offline loading.
     */
    public static File resolveLocalPhotoFile(Context context, File movieFolder, int personId, String actorName, String photoFileHint) {
        java.util.List<File> readableDirs = UsbPackPaths.getReadableSharedCastDirs(context, movieFolder);
        if (photoFileHint != null && !photoFileHint.isEmpty()) {
            String baseName = new File(photoFileHint).getName();
            for (File dir : readableDirs) {
                File direct = new File(dir, baseName);
                if (direct.exists() && direct.isFile() && direct.length() > 0) {
                    return direct;
                }
            }
        }

        File castDir = resolveSharedCastDir(context, movieFolder);
        if (castDir == null) return null;

        synchronized (LOCK) {
            ensureIndexLoadedLocked(castDir);
            String key = findExistingKeyLocked(personId, actorName);
            if (key != null) {
                JSONObject entry = peopleObj.optJSONObject(key);
                if (entry != null) {
                    String photo = entry.optString("photo", "");
                    if (!photo.isEmpty()) {
                        for (File dir : readableDirs) {
                            File f = new File(dir, photo);
                            if (f.exists() && f.isFile() && f.length() > 0) {
                                return f;
                            }
                        }
                        File f = new File(castDir, photo);
                        if (f.exists() && f.isFile() && f.length() > 0) {
                            return f;
                        }
                    }
                }
            }
        }
        return null;
    }

    /**
     * Stores or reuses a cast member in the shared Content/Cast/ directory.
     * - If the actor already exists in Content/Cast/ (e.g. from another movie, or a previously deleted movie),
     *   reuses the existing portrait immediately with ZERO download and ZERO duplicate file!
     * - If new (or portrait not yet downloaded), downloads, resizes to 160px max, compresses to compact JPEG,
     *   and saves ONE shared file in Content/Cast/.
     */
    public static StoredCastResult ensureCastMemberStored(Context context, File movieFolder, CastMember member, File legacyMovieCastFile) {
        if (member == null || member.getName().trim().isEmpty()) {
            return null;
        }
        File castDir = resolveSharedCastDir(context, movieFolder);
        if (castDir == null) {
            return new StoredCastResult(member.getPersonId(), "", member.getProfileUrl(), isHttp(member.getProfileUrl()) ? member.getProfileUrl() : "");
        }

        String actorName = member.getName().trim();
        int personId = member.getPersonId();
        String curProfile = member.getProfileUrl();
        String remoteUrl = isHttp(curProfile) ? curProfile : "";

        // 1. Check existing shared index first (fast, zero-download reuse!)
        String existingKey;
        JSONObject existingEntry = null;
        String photoFileName = "";
        int resolvedId = personId;

        synchronized (LOCK) {
            ensureIndexLoadedLocked(castDir);
            existingKey = findExistingKeyLocked(personId, actorName);
            if (existingKey != null) {
                existingEntry = peopleObj.optJSONObject(existingKey);
                if (existingEntry != null) {
                    if (resolvedId <= 0) resolvedId = existingEntry.optInt("id", 0);
                    if (remoteUrl.isEmpty()) remoteUrl = existingEntry.optString("profileUrl", "");
                    photoFileName = existingEntry.optString("photo", "");
                }
            }
        }

        // If shared portrait already exists on disk, reuse it immediately (ZERO download!)
        if (!photoFileName.isEmpty()) {
            File existingPhoto = new File(castDir, photoFileName);
            if (existingPhoto.exists() && existingPhoto.isFile() && existingPhoto.length() > 0) {
                // Upgrade index with personId if we just learned it
                synchronized (LOCK) {
                    ensureIndexLoadedLocked(castDir);
                    upsertIndexEntryLocked(castDir, existingKey, resolvedId, actorName, photoFileName, remoteUrl, false);
                }
                String localUri = Uri.fromFile(existingPhoto).toString();
                member.setPersonId(resolvedId);
                member.setProfileUrl(localUri);
                return new StoredCastResult(resolvedId, photoFileName, localUri, remoteUrl);
            }
        }

        // 2. Choose canonical deduplicated filename inside Content/Cast/
        String safeName = sanitizeSegment(actorName);
        String targetPhotoName = (resolvedId > 0)
                ? (resolvedId + "_" + safeName + ".jpg")
                : (safeName + ".jpg");
        File targetPhotoFile = new File(castDir, targetPhotoName);

        boolean haveLocalPhoto = targetPhotoFile.exists() && targetPhotoFile.isFile() && targetPhotoFile.length() > 0;

        // 3. Migrate from legacy per-movie cast/ file if available (avoids re-downloading!)
        if (!haveLocalPhoto && legacyMovieCastFile != null && legacyMovieCastFile.exists() && legacyMovieCastFile.length() > 0) {
            haveLocalPhoto = optimizeLocalFileToTarget(legacyMovieCastFile, targetPhotoFile);
        }

        // 4. Download & space-optimize portrait ONCE from TMDB (160x240 max, JPEG quality 72 ~4-6KB)
        if (!haveLocalPhoto && !remoteUrl.isEmpty()) {
            haveLocalPhoto = downloadAndOptimizePortrait(remoteUrl, targetPhotoFile);
        }

        String finalPhotoName = haveLocalPhoto ? targetPhotoName : "";
        String finalUri = haveLocalPhoto ? Uri.fromFile(targetPhotoFile).toString() : (!remoteUrl.isEmpty() ? remoteUrl : curProfile);

        synchronized (LOCK) {
            ensureIndexLoadedLocked(castDir);
            upsertIndexEntryLocked(castDir, existingKey, resolvedId, actorName, finalPhotoName, remoteUrl, true);
        }

        member.setPersonId(resolvedId);
        if (finalUri != null && !finalUri.isEmpty()) {
            member.setProfileUrl(finalUri);
        }
        return new StoredCastResult(resolvedId, finalPhotoName, finalUri, remoteUrl);
    }

    /**
     * Flushes any pending index updates to Content/Cast/index.json.
     */
    public static void flushIndex(Context context, File movieFolder) {
        File castDir = resolveSharedCastDir(context, movieFolder);
        if (castDir == null) return;
        synchronized (LOCK) {
            ensureIndexLoadedLocked(castDir);
            flushIndexLocked(castDir);
        }
    }

    private static String findExistingKeyLocked(int personId, String actorName) {
        if (personId > 0) {
            String idKey = "id:" + personId;
            if (peopleObj.has(idKey)) return idKey;
        }
        String norm = normalizeName(actorName);
        if (!norm.isEmpty()) {
            String mapped = nameToKeyMap.get(norm);
            if (mapped != null && peopleObj.has(mapped)) return mapped;
            String nameKey = "name:" + norm;
            if (peopleObj.has(nameKey)) return nameKey;
        }
        return null;
    }

    private static void upsertIndexEntryLocked(File castDir, String existingKey, int personId, String actorName,
                                               String photoFileName, String remoteUrl, boolean flushNow) {
        try {
            String norm = normalizeName(actorName);
            String canonicalKey = personId > 0 ? ("id:" + personId) : ("name:" + norm);
            boolean changed = false;

            // If previously stored under name: and we now have id:, migrate entry cleanly without duplicates
            if (existingKey != null && !existingKey.equals(canonicalKey) && peopleObj.has(existingKey)) {
                peopleObj.remove(existingKey);
                changed = true;
            }

            JSONObject entry = peopleObj.optJSONObject(canonicalKey);
            if (entry == null) {
                entry = new JSONObject();
                changed = true;
            }

            if (personId > 0 && entry.optInt("id", 0) != personId) {
                entry.put("id", personId);
                changed = true;
            }
            if (!actorName.equals(entry.optString("name", ""))) {
                entry.put("name", actorName);
                changed = true;
            }
            if (photoFileName != null && !photoFileName.isEmpty() && !photoFileName.equals(entry.optString("photo", ""))) {
                entry.put("photo", photoFileName);
                changed = true;
            }
            if (remoteUrl != null && !remoteUrl.isEmpty() && entry.optString("profileUrl", "").isEmpty()) {
                entry.put("profileUrl", remoteUrl);
                changed = true;
            }

            peopleObj.put(canonicalKey, entry);
            if (!norm.isEmpty()) {
                nameToKeyMap.put(norm, canonicalKey);
            }

            if (changed && flushNow) {
                flushIndexLocked(castDir);
            }
        } catch (Exception e) {
            Log.w(TAG, "upsertIndexEntry failed: " + e.getMessage());
        }
    }

    private static boolean optimizeLocalFileToTarget(File srcFile, File targetFile) {
        Bitmap bmp = null;
        Bitmap scaled = null;
        try {
            bmp = BitmapFactory.decodeFile(srcFile.getAbsolutePath());
            if (bmp == null) return false;
            scaled = scaleToFit(bmp, MAX_PORTRAIT_WIDTH, MAX_PORTRAIT_HEIGHT);
            return writeCompressedJpeg(scaled, targetFile);
        } catch (Throwable t) {
            return false;
        } finally {
            if (scaled != null && scaled != bmp) scaled.recycle();
            if (bmp != null) bmp.recycle();
        }
    }

    private static boolean downloadAndOptimizePortrait(String urlStr, File targetFile) {
        HttpURLConnection conn = null;
        InputStream in = null;
        Bitmap bmp = null;
        Bitmap scaled = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android TV; DIVA/2.0)");
            if (conn.getResponseCode() != 200) return false;

            in = conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            byte[] bytes = baos.toByteArray();
            if (bytes.length == 0) return false;

            bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bmp == null) return false;

            scaled = scaleToFit(bmp, MAX_PORTRAIT_WIDTH, MAX_PORTRAIT_HEIGHT);
            return writeCompressedJpeg(scaled, targetFile);
        } catch (Throwable t) {
            try { if (targetFile.exists() && targetFile.length() == 0) targetFile.delete(); } catch (Exception ignored) {}
            return false;
        } finally {
            if (scaled != null && scaled != bmp) scaled.recycle();
            if (bmp != null) bmp.recycle();
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            if (conn != null) conn.disconnect();
        }
    }

    private static Bitmap scaleToFit(Bitmap src, int maxW, int maxH) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= maxW && h <= maxH) return src;
        float ratio = Math.min((float) maxW / w, (float) maxH / h);
        int outW = Math.max(1, Math.round(w * ratio));
        int outH = Math.max(1, Math.round(h * ratio));
        return Bitmap.createScaledBitmap(src, outW, outH, true);
    }

    private static boolean writeCompressedJpeg(Bitmap bitmap, File targetFile) {
        if (bitmap == null || targetFile == null) return false;
        try (FileOutputStream fos = new FileOutputStream(targetFile)) {
            bitmap.compress(Bitmap.CompressFormat.JPEG, PORTRAIT_JPEG_QUALITY, fos);
            fos.flush();
            return targetFile.exists() && targetFile.length() > 0;
        } catch (Throwable t) {
            try { targetFile.delete(); } catch (Exception ignored) {}
            return false;
        }
    }

    private static String normalizeName(String name) {
        if (name == null) return "";
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String sanitizeSegment(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "actor";
        String cleaned = raw.trim().replaceAll("[^a-zA-Z0-9_-]+", "_");
        while (cleaned.startsWith("_")) cleaned = cleaned.substring(1);
        while (cleaned.endsWith("_")) cleaned = cleaned.substring(0, cleaned.length() - 1);
        if (cleaned.length() > 40) cleaned = cleaned.substring(0, 40);
        return cleaned.isEmpty() ? "actor" : cleaned;
    }

    private static boolean isHttp(String s) {
        if (s == null) return false;
        String lower = s.trim().toLowerCase(Locale.ROOT);
        if (lower.endsWith("null")) return false;
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static String readTextFile(File file) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean writeTextFileAtomic(File target, String content) {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (OutputStreamWriter osw = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            osw.write(content);
            osw.flush();
        } catch (Exception e) {
            try { tmp.delete(); } catch (Exception ignored) {}
            return false;
        }
        if (target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
        if (tmp.renameTo(target)) {
            return true;
        }
        try (OutputStreamWriter osw = new OutputStreamWriter(new FileOutputStream(target), StandardCharsets.UTF_8)) {
            osw.write(content);
            osw.flush();
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return true;
        } catch (Exception e) {
            try { tmp.delete(); } catch (Exception ignored) {}
            return false;
        }
    }
}
