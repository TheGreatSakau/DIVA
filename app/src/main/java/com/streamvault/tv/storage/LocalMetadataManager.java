package com.streamvault.tv.storage;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import com.streamvault.tv.models.CastMember;
import com.streamvault.tv.models.Movie;
import com.streamvault.tv.scanner.MediaScanner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Saves and restores complete offline movie/show metadata packs directly inside each movie's
 * own folder on the HDD while deduplicating all cast portraits & actor metadata into ONE shared
 * persistent folder at <ContentDir>/Cast/:
 *
 *   Content/
 *     ├── Cast/                      (shared across all movies, kept permanently even if movies are deleted!)
 *     │     ├── index.json
 *     │     └── 3223_Robert_Downey_Jr.jpg
 *     └── Movies/<MovieName>/
 *           ├── <MovieFile>.mkv
 *           ├── metadata.json        (schemaVersion 3: compact metadata + lightweight references to Content/Cast/)
 *           ├── folder.jpg / backdrop.jpg / landscape.jpg / logo.png
 *           └── seek_thumbs/
 */
public class LocalMetadataManager {

    private static final String TAG = "LocalMetadataManager";
    public static final int SCHEMA_VERSION = 4;
    public static final String METADATA_FILE_NAME = "metadata.json";
    private static final String LEGACY_CAST_DIR_NAME = "cast";

    public static File getMovieFolderForMovie(Movie movie) {
        if (movie == null) return null;
        String path = movie.getFilePath();
        if (path == null || path.trim().isEmpty()) return null;
        if (path.startsWith("http://") || path.startsWith("https://")) return null;
        if (path.startsWith("file://")) path = path.substring(7);
        File f = new File(path);
        File parent = f.getParentFile();
        if (parent != null && parent.exists() && parent.isDirectory()) {
            return parent;
        }
        return null;
    }

    private static String sanitizeFileSegment(String raw, String fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        String cleaned = raw.trim().replaceAll("[^a-zA-Z0-9._-]+", "_");
        while (cleaned.startsWith("_")) cleaned = cleaned.substring(1);
        while (cleaned.endsWith("_")) cleaned = cleaned.substring(0, cleaned.length() - 1);
        if (cleaned.length() > 42) cleaned = cleaned.substring(0, 42);
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    /**
     * Quick check (< 2ms): returns true when <MovieFolder>/metadata.json is schema v3
     * (shared Content/Cast/ references, no duplicate per-movie cast/ folder), artwork exists,
     * and every referenced actor is already stored in Content/Cast/.
     */
    public static boolean hasCompleteLocalMetadataPack(Context context, File folder) {
        if (folder == null || !folder.exists() || !folder.isDirectory()) return false;
        // If legacy per-movie cast/ folder still exists on a writable drive, trigger migration/cleanup
        File legacyCastDir = new File(folder, LEGACY_CAST_DIR_NAME);
        if (legacyCastDir.exists() && legacyCastDir.isDirectory() && UsbPackPaths.isActuallyWritable(folder)) return false;

        // Check writable target dir first (Tier 1 <MovieFolder> or Tier 2 USB HDD Android/data/.../Content/<Rel>)
        File writeDir = UsbPackPaths.resolveWritableMovieDataDir(context, folder);
        File metaFile = findReadableMetaFile(context, folder);
        if (metaFile == null || metaFile.length() < 40) return false;
        // If we can now store on USB HDD (Tier 1/Tier 2) and metaFile was only in old internal dir, upgrade it to USB HDD
        if (writeDir != null && !writeDir.equals(metaFile.getParentFile()) && !folder.equals(metaFile.getParentFile())) {
            return false;
        }

        try {
            String raw = readTextFile(metaFile);
            if (raw == null || raw.isEmpty()) return false;
            JSONObject meta = new JSONObject(raw);
            if (meta.optInt("schemaVersion", 0) < SCHEMA_VERSION) return false;
            if (meta.optString("title", "").isEmpty()) return false;

            File poster = findArtworkAcrossDirs(context, folder, "folder.jpg", "poster.jpg");
            if (poster == null) return false;
            File backdrop = findArtworkAcrossDirs(context, folder, "backdrop.jpg", "fanart.jpg");
            if (backdrop == null && (!meta.optString("backdropUrl", "").isEmpty() || !meta.optBoolean("artworkChecked", false))) {
                return false;
            }
            File logo = findArtworkAcrossDirs(context, folder, "logo.png", "clearlogo.png");
            if (logo == null && !meta.optBoolean("logoChecked", false)) {
                return false;
            }

            JSONArray castArr = meta.optJSONArray("cast");
            if (castArr == null) return false;
            for (int i = 0; i < castArr.length(); i++) {
                JSONObject c = castArr.optJSONObject(i);
                if (c == null) continue;
                int pid = c.optInt("id", 0);
                String name = c.optString("name", "");
                String photo = c.optString("photo", "");
                String remote = c.optString("profileUrl", "");
                if (remote.toLowerCase().endsWith("null")) remote = "";
                if (!name.isEmpty() && (!photo.isEmpty() || !remote.isEmpty())) {
                    if (!SharedCastStore.hasStoredActor(context, folder, pid, name, photo, remote)) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static File findReadableMetaFile(Context context, File movieFolder) {
        for (File dir : UsbPackPaths.getReadableMovieDataDirs(context, movieFolder)) {
            File f = new File(dir, METADATA_FILE_NAME);
            if (f.exists() && f.isFile() && f.length() >= 20) {
                try {
                    String raw = readTextFile(f);
                    if (raw != null && raw.contains("\"schemaVersion\"")) {
                        return f;
                    }
                } catch (Exception ignored) {}
            }
        }
        // Fallback to any existing metadata.json even without schemaVersion
        for (File dir : UsbPackPaths.getReadableMovieDataDirs(context, movieFolder)) {
            File f = new File(dir, METADATA_FILE_NAME);
            if (f.exists() && f.isFile() && f.length() >= 20) return f;
        }
        return null;
    }

    public static File findArtworkAcrossDirs(Context context, File movieFolder, String... names) {
        for (File dir : UsbPackPaths.getReadableMovieDataDirs(context, movieFolder)) {
            File found = firstExisting(dir, names);
            if (found != null) return found;
        }
        return null;
    }

    /**
     * Loads metadata, artwork, and shared cast portraits (from Content/Cast/) for a movie folder.
     * Returns true when a complete offline pack (v2 or v3) with cast was restored.
     */
    public static boolean loadCompleteMetadataPack(Context context, File folder, Movie movie) {
        if (folder == null || !folder.exists() || !folder.isDirectory() || movie == null) return false;
        // Apply lower-priority dirs first, then <MovieFolder> last so Tier 1 HDD artwork wins while Tier 2 fills gaps
        List<File> readableDirs = UsbPackPaths.getReadableMovieDataDirs(context, folder);
        for (int i = readableDirs.size() - 1; i >= 0; i--) {
            MediaScanner.checkAndApplyLocalArtwork(readableDirs.get(i), movie);
        }

        File metaFile = findReadableMetaFile(context, folder);
        if (metaFile == null || metaFile.length() < 20) return false;

        try {
            String raw = readTextFile(metaFile);
            if (raw == null || raw.isEmpty()) return false;
            JSONObject meta = new JSONObject(raw);

            int schema = meta.optInt("schemaVersion", 1);
            String title = meta.optString("title", "");
            if (!title.isEmpty()) movie.setTitle(title);

            String year = meta.optString("year", "");
            if (!year.isEmpty()) movie.setYear(year);

            double rating = meta.optDouble("rating", 0.0);
            if (rating > 0.0) movie.setRating(rating);

            int voteCount = meta.optInt("voteCount", 0);
            if (voteCount > 0) movie.setVoteCount(voteCount);

            int tmdbId = meta.optInt("tmdbId", 0);
            if (tmdbId > 0) movie.setTmdbId(tmdbId);

            int runtime = meta.optInt("runtime", 0);
            if (runtime > 0) movie.setRuntimeMinutes(runtime);

            String overview = meta.optString("overview", "");
            if (!overview.isEmpty() && !"No description available.".equals(overview)) {
                movie.setOverview(overview);
            }

            String tagline = meta.optString("tagline", "");
            if (!tagline.isEmpty()) movie.setTagline(tagline);

            String director = meta.optString("director", "");
            if (!director.isEmpty()) movie.setDirector(director);

            String genres = meta.optString("genres", "");
            if (!genres.isEmpty()) movie.setGenres(genres);

            String resolution = meta.optString("resolution", "");
            if (!resolution.isEmpty()) movie.setResolution(resolution);

            String language = meta.optString("language", "");
            if (!language.isEmpty()) movie.setLanguage(language);

            String studio = meta.optString("studio", "");
            if (!studio.isEmpty()) movie.setStudio(studio);

            String collection = meta.optString("collectionName", "");
            if (!collection.isEmpty()) movie.setCollectionName(collection);

            if (meta.has("ottProviders") && !meta.isNull("ottProviders")) {
                movie.setOttProviders(meta.optString("ottProviders", ""));
            }

            if (isEmpty(movie.getPosterUrl())) {
                String p = resolveLocalOrRemote(context, folder, meta.optString("posterFile", ""), meta.optString("posterUrl", ""));
                if (!isEmpty(p)) movie.setPosterUrl(p);
            }
            if (isEmpty(movie.getBackdropUrl())) {
                String b = resolveLocalOrRemote(context, folder, meta.optString("backdropFile", ""), meta.optString("backdropUrl", ""));
                if (!isEmpty(b)) movie.setBackdropUrl(b);
            }
            if (isEmpty(movie.getLandscapeUrl())) {
                String l = resolveLocalOrRemote(context, folder, meta.optString("landscapeFile", ""), meta.optString("landscapeUrl", ""));
                if (!isEmpty(l)) movie.setLandscapeUrl(l);
            }
            if (isEmpty(movie.getLogoUrl())) {
                String lo = resolveLocalOrRemote(context, folder, meta.optString("logoFile", ""), meta.optString("logoUrl", ""));
                if (!isEmpty(lo)) movie.setLogoUrl(lo);
            }

            // Load cast resolving portraits from shared Content/Cast/ (with legacy per-movie fallback)
            JSONArray castArr = meta.optJSONArray("cast");
            if (castArr != null && castArr.length() > 0) {
                List<CastMember> castList = new ArrayList<>();
                for (int i = 0; i < castArr.length(); i++) {
                    JSONObject c = castArr.optJSONObject(i);
                    if (c == null) continue;
                    int pid = c.optInt("id", 0);
                    String name = c.optString("name", "");
                    String character = c.optString("character", "");
                    String sharedPhoto = c.optString("photo", "");
                    String legacyProfileFile = c.optString("profileFile", "");
                    String remoteProfile = c.optString("profileUrl", "");
                    if (remoteProfile.toLowerCase().endsWith("null")) remoteProfile = "";

                    String resolvedProfile = null;
                    File sharedFile = SharedCastStore.resolveLocalPhotoFile(context, folder, pid, name, sharedPhoto);
                    if (sharedFile != null) {
                        resolvedProfile = Uri.fromFile(sharedFile).toString();
                    } else if (!legacyProfileFile.isEmpty()) {
                        resolvedProfile = resolveLocalOrRemote(context, folder, legacyProfileFile, remoteProfile);
                    } else if (!remoteProfile.isEmpty()) {
                        resolvedProfile = remoteProfile;
                    }

                    if (!name.isEmpty()) {
                        castList.add(new CastMember(pid, name, character, resolvedProfile));
                    }
                }
                if (!castList.isEmpty()) {
                    movie.setCast(castList);
                }
            }

            return schema >= 2
                    && !title.isEmpty()
                    && !isEmpty(movie.getPosterUrl())
                    && (castArr != null);
        } catch (Exception e) {
            Log.w(TAG, "Failed reading metadata.json in " + folder.getName() + ": " + e.getMessage());
            return false;
        }
    }

    /**
     * Saves movie artwork & compact v3 metadata.json inside <MovieFolder>/ and stores/reuses
     * all cast members & space-optimized portraits in the single shared <ContentDir>/Cast/ folder.
     * Automatically migrates and deletes any legacy <MovieFolder>/cast/ folder to save space.
     */
    public static void saveCompleteMetadataPack(Context context, File movieFolder, Movie movie) {
        if (movie == null) return;
        // Preserve original folder mtime so saving metadata.json/artwork never alters "Recently Added" order
        final long originalFolderMtime = (movieFolder != null && movieFolder.exists()) ? movieFolder.lastModified() : 0L;

        String remotePosterUrl = isHttp(movie.getPosterUrl()) ? movie.getPosterUrl() : "";
        String remoteBackdropUrl = isHttp(movie.getBackdropUrl()) ? movie.getBackdropUrl() : "";
        String remoteLandscapeUrl = isHttp(movie.getLandscapeUrl()) ? movie.getLandscapeUrl() : "";
        String remoteLogoUrl = isHttp(movie.getLogoUrl()) ? movie.getLogoUrl() : "";

        if (movieFolder != null) {
            File existingMetaFile = findReadableMetaFile(context, movieFolder);
            if (existingMetaFile != null && existingMetaFile.exists()) {
                try {
                    JSONObject prev = new JSONObject(readTextFile(existingMetaFile));
                    if (remotePosterUrl.isEmpty()) remotePosterUrl = prev.optString("posterUrl", "");
                    if (remoteBackdropUrl.isEmpty()) remoteBackdropUrl = prev.optString("backdropUrl", "");
                    if (remoteLandscapeUrl.isEmpty()) remoteLandscapeUrl = prev.optString("landscapeUrl", "");
                    if (remoteLogoUrl.isEmpty()) remoteLogoUrl = prev.optString("logoUrl", "");
                } catch (Exception ignored) {}
            }
        }

        // Resolve writable data dir on the USB HDD:
        // Tier 1 (<MovieFolder>) if writable, else Tier 2 (<UsbRoot>/Android/data/com.streamvault.tv/files/Content/<Rel>)
        File writeDir = UsbPackPaths.resolveWritableMovieDataDir(context, movieFolder);

        // 1. Poster -> folder.jpg (reuse existing on HDD, else download into writable USB data dir)
        String posterRel = "";
        File existingPoster = findArtworkAcrossDirs(context, movieFolder, "folder.jpg", "poster.jpg");
        if (existingPoster != null) {
            posterRel = existingPoster.getName();
            movie.setPosterUrl(Uri.fromFile(existingPoster).toString());
        } else if (!remotePosterUrl.isEmpty() && writeDir != null) {
            File posterTarget = new File(writeDir, "folder.jpg");
            if (MediaScanner.downloadUrlToFile(remotePosterUrl, posterTarget)) {
                posterRel = posterTarget.getName();
                movie.setPosterUrl(Uri.fromFile(posterTarget).toString());
            }
        }

        // 2. Backdrop -> backdrop.jpg
        String backdropRel = "";
        File existingBackdrop = findArtworkAcrossDirs(context, movieFolder, "backdrop.jpg", "fanart.jpg");
        if (existingBackdrop != null) {
            backdropRel = existingBackdrop.getName();
            movie.setBackdropUrl(Uri.fromFile(existingBackdrop).toString());
        } else if (!remoteBackdropUrl.isEmpty() && writeDir != null) {
            File backdropTarget = new File(writeDir, "backdrop.jpg");
            if (MediaScanner.downloadUrlToFile(remoteBackdropUrl, backdropTarget)) {
                backdropRel = backdropTarget.getName();
                movie.setBackdropUrl(Uri.fromFile(backdropTarget).toString());
            }
        }

        // 3. Landscape -> landscape.jpg
        String landscapeRel = "";
        File existingLandscape = findArtworkAcrossDirs(context, movieFolder, "landscape.jpg", "thumb.jpg");
        if (existingLandscape != null) {
            landscapeRel = existingLandscape.getName();
            movie.setLandscapeUrl(Uri.fromFile(existingLandscape).toString());
        } else {
            String srcLand = !remoteLandscapeUrl.isEmpty() ? remoteLandscapeUrl : remoteBackdropUrl;
            if (!srcLand.isEmpty() && writeDir != null) {
                File landscapeTarget = new File(writeDir, "landscape.jpg");
                if (MediaScanner.downloadUrlToFile(srcLand, landscapeTarget)) {
                    landscapeRel = landscapeTarget.getName();
                    movie.setLandscapeUrl(Uri.fromFile(landscapeTarget).toString());
                }
            } else if (existingBackdrop != null) {
                landscapeRel = existingBackdrop.getName();
                movie.setLandscapeUrl(Uri.fromFile(existingBackdrop).toString());
            }
        }

        // 4. ClearLogo -> logo.png
        String logoRel = "";
        File existingLogo = findArtworkAcrossDirs(context, movieFolder, "logo.png", "clearlogo.png");
        if (existingLogo != null) {
            logoRel = existingLogo.getName();
            movie.setLogoUrl(Uri.fromFile(existingLogo).toString());
        } else if (!remoteLogoUrl.isEmpty() && writeDir != null) {
            File logoTarget = new File(writeDir, "logo.png");
            if (MediaScanner.downloadUrlToFile(remoteLogoUrl, logoTarget)) {
                logoRel = logoTarget.getName();
                movie.setLogoUrl(Uri.fromFile(logoTarget).toString());
            }
        }

        // 5. Store / reuse ALL cast portraits in the ONE shared <ContentDir>/Cast/ folder!
        //    (Zero duplicate cast files inside individual movie folders!)
        File legacyCastDir = (movieFolder != null) ? new File(movieFolder, LEGACY_CAST_DIR_NAME) : null;
        JSONArray castJsonArr = new JSONArray();
        List<CastMember> castList = movie.getCast();
        if (castList != null) {
            for (int i = 0; i < castList.size(); i++) {
                CastMember member = castList.get(i);
                if (member == null || member.getName().trim().isEmpty()) continue;

                // Check if a legacy per-movie cast file exists so we migrate instead of re-downloading
                File legacyFile = findLegacyCastFile(legacyCastDir, i, member);

                SharedCastStore.StoredCastResult stored =
                        SharedCastStore.ensureCastMemberStored(context, movieFolder, member, legacyFile);

                try {
                    JSONObject cObj = new JSONObject();
                    if (stored != null && stored.personId > 0) {
                        cObj.put("id", stored.personId);
                    } else if (member.getPersonId() > 0) {
                        cObj.put("id", member.getPersonId());
                    }
                    cObj.put("name", member.getName());
                    if (!member.getCharacter().isEmpty()) {
                        cObj.put("character", member.getCharacter());
                    }
                    // Store only compact filename relative to Content/Cast/ (no bloated duplicated URLs!)
                    if (stored != null && stored.photoFileName != null && !stored.photoFileName.isEmpty()) {
                        cObj.put("photo", stored.photoFileName);
                    } else if (stored != null && stored.remoteUrl != null && !stored.remoteUrl.isEmpty()) {
                        cObj.put("profileUrl", stored.remoteUrl);
                    }
                    castJsonArr.put(cObj);
                } catch (Exception ignored) {}
            }
            SharedCastStore.flushIndex(context, movieFolder);
        }

        // Delete any legacy per-movie <MovieFolder>/cast/ folder after migrating into Content/Cast/
        if (legacyCastDir != null && legacyCastDir.exists() && legacyCastDir.isDirectory()) {
            deleteRecursive(legacyCastDir);
        }

        // 6. Write compact v3 metadata.json into <MovieFolder>/metadata.json
        try {
            JSONObject meta = new JSONObject();
            meta.put("schemaVersion", SCHEMA_VERSION);
            meta.put("savedAtMs", System.currentTimeMillis());
            if (movie.getTmdbId() > 0) meta.put("tmdbId", movie.getTmdbId());
            meta.put("title", movie.getTitle());
            meta.put("originalFileName", movie.getOriginalFileName() != null ? movie.getOriginalFileName() : "");
            meta.put("year", movie.getYear());
            meta.put("rating", movie.getRating());
            if (movie.getVoteCount() > 0) meta.put("voteCount", movie.getVoteCount());
            meta.put("runtime", movie.getRuntimeMinutes());
            meta.put("overview", movie.getOverview());
            if (!movie.getTagline().isEmpty()) meta.put("tagline", movie.getTagline());
            if (!movie.getDirector().isEmpty()) meta.put("director", movie.getDirector());
            meta.put("genres", movie.getGenres());
            meta.put("resolution", movie.getResolution());
            meta.put("category", movie.getCategory());
            meta.put("isTvShow", movie.isTvShow());
            if (movie.getRawLanguage() != null && !movie.getRawLanguage().isEmpty()) {
                meta.put("language", movie.getRawLanguage());
            } else {
                meta.put("language", movie.getLanguage());
            }
            if (!movie.getStudio().isEmpty()) meta.put("studio", movie.getStudio());
            if (!movie.getCollectionName().isEmpty()) meta.put("collectionName", movie.getCollectionName());
            if (movie.getRawOttProviders() != null && !movie.getRawOttProviders().isEmpty()) {
                meta.put("ottProviders", movie.getRawOttProviders());
            }

            if (!posterRel.isEmpty()) meta.put("posterFile", posterRel);
            if (!remotePosterUrl.isEmpty()) meta.put("posterUrl", remotePosterUrl);
            if (!backdropRel.isEmpty()) meta.put("backdropFile", backdropRel);
            if (!remoteBackdropUrl.isEmpty()) meta.put("backdropUrl", remoteBackdropUrl);
            if (!landscapeRel.isEmpty()) meta.put("landscapeFile", landscapeRel);
            if (!remoteLandscapeUrl.isEmpty()) meta.put("landscapeUrl", remoteLandscapeUrl);
            if (!logoRel.isEmpty()) meta.put("logoFile", logoRel);
            if (!remoteLogoUrl.isEmpty()) meta.put("logoUrl", remoteLogoUrl);
            meta.put("artworkChecked", true);
            meta.put("logoChecked", true);

            meta.put("cast", castJsonArr);

            // Compact JSON saves space across large movie libraries
            String jsonStr = meta.toString();

            boolean wrote = false;
            if (writeDir != null && (writeDir.exists() || writeDir.mkdirs())) {
                File targetMeta = new File(writeDir, METADATA_FILE_NAME);
                wrote = writeTextFileAtomic(targetMeta, jsonStr);
            }

            if (!wrote && context != null) {
                File fallbackDir = ensureInternalDir(context, movie.getTitle());
                File internalMeta = new File(fallbackDir, METADATA_FILE_NAME);
                writeTextFileAtomic(internalMeta, jsonStr);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed writing metadata.json for " + movie.getTitle() + ": " + e.getMessage());
        } finally {
            if (originalFolderMtime > 0 && movieFolder != null && movieFolder.exists()
                    && writeDir != null && movieFolder.equals(writeDir)) {
                try {
                    //noinspection ResultOfMethodCallIgnored
                    movieFolder.setLastModified(originalFolderMtime);
                } catch (Exception ignored) {}
            }
        }
    }

    private static File findLegacyCastFile(File legacyCastDir, int idx, CastMember member) {
        if (legacyCastDir == null || !legacyCastDir.exists() || !legacyCastDir.isDirectory()) return null;
        String safeActor = sanitizeFileSegment(member.getName(), "actor_" + idx);
        File exact = new File(legacyCastDir, String.format(java.util.Locale.US, "cast_%02d_%s.jpg", idx, safeActor));
        if (exact.exists() && exact.length() > 0) return exact;
        if (member.getProfileUrl() != null && member.getProfileUrl().startsWith("file://")) {
            try {
                String p = Uri.parse(member.getProfileUrl()).getPath();
                if (p != null) {
                    File f = new File(p);
                    if (f.exists() && f.length() > 0) return f;
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static File ensureInternalDir(Context context, String title) {
        String safeTitle = sanitizeFileSegment(title, "movie");
        File dir = new File(context.getFilesDir(), "metadata/" + safeTitle);
        if (!dir.exists()) dir.mkdirs();
        return dir;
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

    private static File firstExisting(File dir, String... names) {
        if (dir == null) return null;
        for (String name : names) {
            File f = new File(dir, name);
            if (f.exists() && f.isFile() && f.length() > 0) return f;
        }
        return null;
    }

    private static String resolveLocalOrRemote(Context context, File folder, String relativePath, String remoteUrl) {
        if (relativePath != null && !relativePath.isEmpty()) {
            for (File dir : UsbPackPaths.getReadableMovieDataDirs(context, folder)) {
                File local = new File(dir, relativePath);
                if (local.exists() && local.isFile() && local.length() > 100) {
                    return Uri.fromFile(local).toString();
                }
            }
        }
        if (remoteUrl != null && !remoteUrl.isEmpty() && !remoteUrl.toLowerCase().endsWith("null")) {
            return remoteUrl;
        }
        return null;
    }

    private static boolean isHttp(String s) {
        if (s == null) return false;
        String lower = s.trim().toLowerCase();
        if (lower.endsWith("null")) return false;
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String readTextFile(File file) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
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
