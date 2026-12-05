package com.streamvault.tv.storage;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.streamvault.tv.models.CastMember;
import com.streamvault.tv.models.Episode;
import com.streamvault.tv.models.Movie;

import java.util.ArrayList;
import java.util.List;

public class MovieDatabaseHelper extends SQLiteOpenHelper {

    private static final String DATABASE_NAME = "streamvault.db";
    private static final int DATABASE_VERSION = 9;

    private static final String TABLE_MOVIES = "movies";
    private static final String TABLE_CAST = "cast";
    private static final String TABLE_EPISODES = "episodes";

    private static volatile MovieDatabaseHelper instance;

    public static MovieDatabaseHelper getInstance(Context context) {
        if (instance == null) {
            synchronized (MovieDatabaseHelper.class) {
                if (instance == null) {
                    instance = new MovieDatabaseHelper(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    public MovieDatabaseHelper(Context context) {
        super(context.getApplicationContext(), DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        String createMovies = "CREATE TABLE " + TABLE_MOVIES + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "title TEXT, " +
                "original_filename TEXT UNIQUE, " +
                "file_path TEXT, " +
                "stream_url TEXT, " +
                "year TEXT, " +
                "poster_url TEXT, " +
                "backdrop_url TEXT, " +
                "logo_url TEXT, " +
                "landscape_url TEXT, " +
                "overview TEXT, " +
                "rating REAL, " +
                "runtime INTEGER, " +
                "genres TEXT, " +
                "resolution TEXT, " +
                "category TEXT DEFAULT 'Movies', " +
                "studio TEXT, " +
                "collection_name TEXT, " +
                "language TEXT, " +
                "ott_providers TEXT, " +
                "last_position_ms INTEGER DEFAULT 0, " +
                "duration_ms INTEGER DEFAULT 0, " +
                "added_at INTEGER DEFAULT 0)";
        db.execSQL(createMovies);

        String createCast = "CREATE TABLE " + TABLE_CAST + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "movie_id INTEGER, " +
                "name TEXT, " +
                "character TEXT, " +
                "profile_url TEXT)";
        db.execSQL(createCast);

        String createEpisodes = "CREATE TABLE " + TABLE_EPISODES + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "show_id INTEGER, " +
                "series_name TEXT, " +
                "title TEXT, " +
                "episode_code TEXT, " +
                "file_path TEXT UNIQUE, " +
                "stream_url TEXT, " +
                "thumbnail_path TEXT, " +
                "duration_ms INTEGER DEFAULT 0, " +
                "last_position_ms INTEGER DEFAULT 0)";
        db.execSQL(createEpisodes);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Safe upgrade without dropping tables if possible, or recreate
        try {
            db.execSQL("ALTER TABLE " + TABLE_MOVIES + " ADD COLUMN landscape_url TEXT");
        } catch (Exception ignored) {}
        try {
            db.execSQL("ALTER TABLE " + TABLE_MOVIES + " ADD COLUMN studio TEXT");
        } catch (Exception ignored) {}
        try {
            db.execSQL("ALTER TABLE " + TABLE_MOVIES + " ADD COLUMN collection_name TEXT");
        } catch (Exception ignored) {}
        try {
            db.execSQL("ALTER TABLE " + TABLE_MOVIES + " ADD COLUMN language TEXT");
        } catch (Exception ignored) {}
        try {
            db.execSQL("ALTER TABLE " + TABLE_MOVIES + " ADD COLUMN ott_providers TEXT");
        } catch (Exception ignored) {}
        if (oldVersion < 8) {
            try {
                db.execSQL("UPDATE " + TABLE_MOVIES + " SET ott_providers = NULL WHERE ott_providers = ''");
            } catch (Exception ignored) {}
        }
        try {
            db.execSQL("ALTER TABLE " + TABLE_MOVIES + " ADD COLUMN added_at INTEGER DEFAULT 0");
        } catch (Exception ignored) {}
    }

    @Override
    public void onDowngrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Prevent crash on downgrade
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        if (!db.isReadOnly()) {
            try {
                // Clean any legacy TMDB null-path URLs (e.g. https://image.tmdb.org/t/p/w185null)
                db.execSQL("UPDATE " + TABLE_CAST + " SET profile_url = NULL WHERE profile_url LIKE '%null'");
            } catch (Exception ignored) {}
        }
    }

    private static String sanitizeNullableUrl(String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        if (trimmed.isEmpty() || trimmed.toLowerCase().endsWith("null")) {
            return null;
        }
        return trimmed;
    }

    public synchronized long insertOrUpdateMovie(Movie movie) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("title", movie.getTitle());
        cv.put("original_filename", movie.getOriginalFileName());
        cv.put("file_path", movie.getFilePath());
        cv.put("stream_url", movie.getStreamUrl());
        cv.put("year", movie.getYear());
        cv.put("poster_url", sanitizeNullableUrl(movie.getPosterUrl()));
        cv.put("backdrop_url", sanitizeNullableUrl(movie.getBackdropUrl()));
        cv.put("logo_url", sanitizeNullableUrl(movie.getLogoUrl()));
        String landUrl = sanitizeNullableUrl(movie.getLandscapeUrl());
        if (landUrl != null) {
            cv.put("landscape_url", landUrl);
        }
        cv.put("overview", movie.getOverview());
        cv.put("rating", movie.getRating());
        cv.put("runtime", movie.getRuntimeMinutes());
        cv.put("genres", movie.getGenres());
        cv.put("resolution", movie.getResolution());
        cv.put("category", movie.getCategory());
        if (movie.getRawLanguage() != null && !movie.getRawLanguage().isEmpty()) {
            cv.put("language", movie.getRawLanguage());
        }
        if (movie.getRawOttProviders() != null) {
            cv.put("ott_providers", movie.getRawOttProviders());
        }
        if (movie.getAddedAtMs() > 0) {
            cv.put("added_at", movie.getAddedAtMs());
        }

        // Preserve existing row ID & watch progress when rescanning the same file
        long rowId = -1;
        String origName = movie.getOriginalFileName();
        if (origName != null && !origName.isEmpty()) {
            try (Cursor existing = db.query(TABLE_MOVIES, new String[]{"id"},
                    "original_filename = ?", new String[]{origName}, null, null, null)) {
                if (existing != null && existing.moveToFirst()) {
                    rowId = existing.getLong(0);
                }
            } catch (Exception ignored) {}
        }

        if (rowId > 0) {
            db.update(TABLE_MOVIES, cv, "id = ?", new String[]{String.valueOf(rowId)});
        } else {
            rowId = db.insertWithOnConflict(TABLE_MOVIES, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }

        if (rowId > 0 && movie.getCast() != null && !movie.getCast().isEmpty()) {
            db.delete(TABLE_CAST, "movie_id = ?", new String[]{String.valueOf(rowId)});
            for (CastMember c : movie.getCast()) {
                ContentValues castCv = new ContentValues();
                castCv.put("movie_id", rowId);
                castCv.put("name", c.getName());
                castCv.put("character", c.getCharacter());
                castCv.put("profile_url", sanitizeNullableUrl(c.getProfileUrl()));
                db.insert(TABLE_CAST, null, castCv);
            }
        }
        return rowId;
    }

    public synchronized void updateWatchProgress(long movieId, long positionMs, long durationMs) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("last_position_ms", positionMs);
        cv.put("duration_ms", durationMs);
        db.update(TABLE_MOVIES, cv, "id = ?", new String[]{String.valueOf(movieId)});
    }

    public synchronized void updateMovieOttProviders(long movieId, String ottProviders) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("ott_providers", ottProviders != null ? ottProviders : "");
        db.update(TABLE_MOVIES, cv, "id = ?", new String[]{String.valueOf(movieId)});
    }

    public synchronized void updateMovieLanguage(long movieId, String language) {
        if (movieId <= 0 || language == null || language.trim().isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("language", language.trim());
        db.update(TABLE_MOVIES, cv, "id = ?", new String[]{String.valueOf(movieId)});
    }

    public synchronized void updateMovieAddedAt(long movieId, long addedAtMs) {
        if (movieId <= 0 || addedAtMs <= 0) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("added_at", addedAtMs);
        db.update(TABLE_MOVIES, cv, "id = ?", new String[]{String.valueOf(movieId)});
    }

    public synchronized List<Movie> getAllMovies() {
        List<Movie> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.query(TABLE_MOVIES, null, null, null, null, null, "title ASC")) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    list.add(cursorToMovie(cursor));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized List<Movie> getRecentlyAddedMovies() {
        List<Movie> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.query(TABLE_MOVIES, null, null, null, null, null, "added_at DESC, id DESC")) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    list.add(cursorToMovie(cursor));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized List<Movie> getTopRatedMovies(int limit) {
        List<Movie> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.query(TABLE_MOVIES, null, null, null, null, null, "rating DESC, id DESC LIMIT " + limit)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    list.add(cursorToMovie(cursor));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized List<Movie> getContinueWatching() {
        List<Movie> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String selection = "last_position_ms > 10000 AND (duration_ms <= 0 OR (last_position_ms * 1.0 / duration_ms) < 0.95)";
        try (Cursor cursor = db.query(TABLE_MOVIES, null, selection, null, null, null, "last_position_ms DESC LIMIT 15")) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    list.add(cursorToMovie(cursor));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized List<Movie> getMoviesByCategory(String category) {
        if (category == null || category.equalsIgnoreCase("All")) {
            return getAllMovies();
        }
        List<Movie> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.query(TABLE_MOVIES, null, "category = ?", new String[]{category}, null, null, "title ASC")) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    list.add(cursorToMovie(cursor));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized int getCountByCategory(String category) {
        SQLiteDatabase db = getReadableDatabase();
        String query = (category == null || category.equalsIgnoreCase("All"))
                ? "SELECT COUNT(*) FROM " + TABLE_MOVIES
                : "SELECT COUNT(*) FROM " + TABLE_MOVIES + " WHERE category = ?";
        String[] args = (category == null || category.equalsIgnoreCase("All")) ? null : new String[]{category};
        try (Cursor c = db.rawQuery(query, args)) {
            if (c != null && c.moveToFirst()) {
                return c.getInt(0);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return 0;
    }

    private Movie cursorToMovie(Cursor c) {
        Movie m = new Movie();
        m.setId(c.getLong(c.getColumnIndexOrThrow("id")));
        m.setTitle(c.getString(c.getColumnIndexOrThrow("title")));
        m.setOriginalFileName(c.getString(c.getColumnIndexOrThrow("original_filename")));
        m.setFilePath(c.getString(c.getColumnIndexOrThrow("file_path")));
        m.setStreamUrl(c.getString(c.getColumnIndexOrThrow("stream_url")));
        m.setYear(c.getString(c.getColumnIndexOrThrow("year")));
        m.setPosterUrl(c.getString(c.getColumnIndexOrThrow("poster_url")));
        m.setBackdropUrl(c.getString(c.getColumnIndexOrThrow("backdrop_url")));
        m.setLogoUrl(c.getString(c.getColumnIndexOrThrow("logo_url")));
        int landCol = c.getColumnIndex("landscape_url");
        if (landCol >= 0 && !c.isNull(landCol)) {
            m.setLandscapeUrl(c.getString(landCol));
        }
        m.setOverview(c.getString(c.getColumnIndexOrThrow("overview")));
        m.setRating(c.getDouble(c.getColumnIndexOrThrow("rating")));
        m.setRuntimeMinutes(c.getInt(c.getColumnIndexOrThrow("runtime")));
        m.setGenres(c.getString(c.getColumnIndexOrThrow("genres")));
        m.setResolution(c.getString(c.getColumnIndexOrThrow("resolution")));
        m.setLastPositionMs(c.getLong(c.getColumnIndexOrThrow("last_position_ms")));
        m.setDurationMs(c.getLong(c.getColumnIndexOrThrow("duration_ms")));

        int catCol = c.getColumnIndex("category");
        if (catCol >= 0) {
            m.setCategory(c.getString(catCol));
        } else {
            m.setCategory("Movies");
        }
        int langCol = c.getColumnIndex("language");
        if (langCol >= 0) {
            String lang = c.getString(langCol);
            if (lang != null && !lang.trim().isEmpty()) {
                m.setLanguage(lang.trim());
            }
        }
        int ottCol = c.getColumnIndex("ott_providers");
        if (ottCol >= 0 && !c.isNull(ottCol)) {
            String ott = c.getString(ottCol);
            if (ott != null) {
                m.setOttProviders(ott.trim());
            }
        }
        int addedCol = c.getColumnIndex("added_at");
        if (addedCol >= 0 && !c.isNull(addedCol)) {
            m.setAddedAtMs(c.getLong(addedCol));
        }
        return m;
    }

    public synchronized long insertOrUpdateEpisode(Episode ep) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("show_id", ep.getShowId());
        cv.put("series_name", ep.getSeriesName());
        cv.put("title", ep.getTitle());
        cv.put("episode_code", ep.getEpisodeCode());
        cv.put("file_path", ep.getFilePath());
        cv.put("stream_url", ep.getStreamUrl());
        cv.put("thumbnail_path", ep.getThumbnailPath());

        // Preserve existing episode watch progress when rescanning
        if (ep.getFilePath() != null && !ep.getFilePath().isEmpty()) {
            try (Cursor existing = db.query(TABLE_EPISODES, new String[]{"id"},
                    "file_path = ?", new String[]{ep.getFilePath()}, null, null, null)) {
                if (existing != null && existing.moveToFirst()) {
                    long existingId = existing.getLong(0);
                    db.update(TABLE_EPISODES, cv, "id = ?", new String[]{String.valueOf(existingId)});
                    return existingId;
                }
            } catch (Exception ignored) {}
        }
        return db.insertWithOnConflict(TABLE_EPISODES, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized List<Episode> getEpisodesForShow(long showId) {
        List<Episode> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.query(TABLE_EPISODES, null, "show_id = ?", new String[]{String.valueOf(showId)}, null, null, "episode_code ASC, id ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    Episode ep = new Episode();
                    ep.setId(c.getLong(c.getColumnIndexOrThrow("id")));
                    ep.setShowId(c.getLong(c.getColumnIndexOrThrow("show_id")));
                    ep.setSeriesName(c.getString(c.getColumnIndexOrThrow("series_name")));
                    ep.setTitle(c.getString(c.getColumnIndexOrThrow("title")));
                    ep.setEpisodeCode(c.getString(c.getColumnIndexOrThrow("episode_code")));
                    ep.setFilePath(c.getString(c.getColumnIndexOrThrow("file_path")));
                    ep.setStreamUrl(c.getString(c.getColumnIndexOrThrow("stream_url")));
                    ep.setThumbnailPath(c.getString(c.getColumnIndexOrThrow("thumbnail_path")));
                    ep.setDurationMs(c.getLong(c.getColumnIndexOrThrow("duration_ms")));
                    ep.setLastPositionMs(c.getLong(c.getColumnIndexOrThrow("last_position_ms")));
                    list.add(ep);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized List<Episode> getEpisodesForShowName(String seriesName) {
        List<Episode> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.query(TABLE_EPISODES, null, "series_name = ?", new String[]{seriesName}, null, null, "episode_code ASC, id ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    Episode ep = new Episode();
                    ep.setId(c.getLong(c.getColumnIndexOrThrow("id")));
                    ep.setShowId(c.getLong(c.getColumnIndexOrThrow("show_id")));
                    ep.setSeriesName(c.getString(c.getColumnIndexOrThrow("series_name")));
                    ep.setTitle(c.getString(c.getColumnIndexOrThrow("title")));
                    ep.setEpisodeCode(c.getString(c.getColumnIndexOrThrow("episode_code")));
                    ep.setFilePath(c.getString(c.getColumnIndexOrThrow("file_path")));
                    ep.setStreamUrl(c.getString(c.getColumnIndexOrThrow("stream_url")));
                    ep.setThumbnailPath(c.getString(c.getColumnIndexOrThrow("thumbnail_path")));
                    ep.setDurationMs(c.getLong(c.getColumnIndexOrThrow("duration_ms")));
                    ep.setLastPositionMs(c.getLong(c.getColumnIndexOrThrow("last_position_ms")));
                    list.add(ep);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized void updateEpisodeWatchProgress(long epId, long positionMs, long durationMs) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("last_position_ms", positionMs);
        cv.put("duration_ms", durationMs);
        db.update(TABLE_EPISODES, cv, "id = ?", new String[]{String.valueOf(epId)});
    }

    public synchronized void updateMovieStreamUrl(long movieId, String newStreamUrl, String newFilePath) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        if (newStreamUrl != null) cv.put("stream_url", newStreamUrl);
        if (newFilePath != null) cv.put("file_path", newFilePath);
        db.update(TABLE_MOVIES, cv, "id = ?", new String[]{String.valueOf(movieId)});
    }

    public synchronized List<Episode> getAllEpisodes() {
        List<Episode> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.query(TABLE_EPISODES, null, null, null, null, null, "id ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    Episode ep = new Episode();
                    ep.setId(c.getLong(c.getColumnIndexOrThrow("id")));
                    ep.setShowId(c.getLong(c.getColumnIndexOrThrow("show_id")));
                    ep.setSeriesName(c.getString(c.getColumnIndexOrThrow("series_name")));
                    ep.setTitle(c.getString(c.getColumnIndexOrThrow("title")));
                    ep.setEpisodeCode(c.getString(c.getColumnIndexOrThrow("episode_code")));
                    ep.setFilePath(c.getString(c.getColumnIndexOrThrow("file_path")));
                    ep.setStreamUrl(c.getString(c.getColumnIndexOrThrow("stream_url")));
                    ep.setThumbnailPath(c.getString(c.getColumnIndexOrThrow("thumbnail_path")));
                    ep.setDurationMs(c.getLong(c.getColumnIndexOrThrow("duration_ms")));
                    ep.setLastPositionMs(c.getLong(c.getColumnIndexOrThrow("last_position_ms")));
                    list.add(ep);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized void updateMoviePathsAndArtwork(long movieId, String newFilePath, String newStreamUrl,
                                                        String posterUrl, String backdropUrl, String logoUrl) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        if (newFilePath != null) cv.put("file_path", newFilePath);
        if (newStreamUrl != null) cv.put("stream_url", newStreamUrl);
        if (posterUrl != null) cv.put("poster_url", posterUrl);
        if (backdropUrl != null) cv.put("backdrop_url", backdropUrl);
        if (logoUrl != null) cv.put("logo_url", logoUrl);
        db.update(TABLE_MOVIES, cv, "id = ?", new String[]{String.valueOf(movieId)});
    }

    public synchronized void updateEpisodePath(long epId, String newFilePath, String newStreamUrl, String newThumbPath) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        if (newFilePath != null) cv.put("file_path", newFilePath);
        if (newStreamUrl != null) cv.put("stream_url", newStreamUrl);
        if (newThumbPath != null) cv.put("thumbnail_path", newThumbPath);
        db.update(TABLE_EPISODES, cv, "id = ?", new String[]{String.valueOf(epId)});
    }

    public synchronized void deleteMovieById(long movieId) {
        SQLiteDatabase db = getWritableDatabase();
        String[] args = new String[]{String.valueOf(movieId)};
        db.delete(TABLE_CAST, "movie_id = ?", args);
        db.delete(TABLE_EPISODES, "show_id = ?", args);
        db.delete(TABLE_MOVIES, "id = ?", args);
    }

    public synchronized void deleteEpisodeById(long epId) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TABLE_EPISODES, "id = ?", new String[]{String.valueOf(epId)});
    }

    public synchronized void clearAllMedia() {
        SQLiteDatabase db = getWritableDatabase();
        try {
            db.delete(TABLE_CAST, null, null);
            db.delete(TABLE_EPISODES, null, null);
            db.delete(TABLE_MOVIES, null, null);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public synchronized void pruneOrphanRows() {
        SQLiteDatabase db = getWritableDatabase();
        try {
            db.execSQL("DELETE FROM " + TABLE_CAST + " WHERE movie_id NOT IN (SELECT id FROM " + TABLE_MOVIES + ")");
            db.execSQL("DELETE FROM " + TABLE_EPISODES + " WHERE show_id NOT IN (SELECT id FROM " + TABLE_MOVIES + ")");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public synchronized void pruneStaleMedia(java.util.Set<String> validOriginalNames, java.util.Set<String> validEpPaths) {
        SQLiteDatabase db = getWritableDatabase();
        try {
            if (validOriginalNames == null || validOriginalNames.isEmpty()) {
                db.delete(TABLE_MOVIES, null, null);
            } else {
                StringBuilder sb = new StringBuilder();
                // Explicitly include NULL / empty original_filename so zombie sample rows are always removed!
                sb.append("DELETE FROM ").append(TABLE_MOVIES)
                        .append(" WHERE original_filename IS NULL OR original_filename = '' OR original_filename NOT IN (");
                List<String> args = new ArrayList<>(validOriginalNames);
                for (int i = 0; i < args.size(); i++) {
                    sb.append("?");
                    if (i < args.size() - 1) sb.append(",");
                }
                sb.append(")");
                db.execSQL(sb.toString(), args.toArray(new String[0]));
            }

            if (validEpPaths == null || validEpPaths.isEmpty()) {
                db.delete(TABLE_EPISODES, null, null);
            } else {
                StringBuilder sb = new StringBuilder();
                sb.append("DELETE FROM ").append(TABLE_EPISODES)
                        .append(" WHERE file_path IS NULL OR file_path = '' OR file_path NOT IN (");
                List<String> args = new ArrayList<>(validEpPaths);
                for (int i = 0; i < args.size(); i++) {
                    sb.append("?");
                    if (i < args.size() - 1) sb.append(",");
                }
                sb.append(")");
                db.execSQL(sb.toString(), args.toArray(new String[0]));
            }

            // Clean up any orphan episodes & cast rows whose movie/show was removed
            db.execSQL("DELETE FROM " + TABLE_EPISODES + " WHERE show_id NOT IN (SELECT id FROM " + TABLE_MOVIES + ")");
            db.execSQL("DELETE FROM " + TABLE_CAST + " WHERE movie_id NOT IN (SELECT id FROM " + TABLE_MOVIES + ")");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public synchronized List<String> getDistinctGenres() {
        List<String> result = new ArrayList<>();
        java.util.Set<String> set = new java.util.TreeSet<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT DISTINCT genres FROM " + TABLE_MOVIES + " WHERE genres IS NOT NULL AND genres != ''", null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String raw = c.getString(0);
                    if (raw != null) {
                        String[] parts = raw.split("[•,]");
                        for (String p : parts) {
                            String trimmed = p.trim();
                            if (!trimmed.isEmpty()) {
                                set.add(trimmed);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        result.addAll(set);
        return result;
    }

    public synchronized List<Movie> getMoviesByGenre(String genre) {
        List<Movie> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String selection = "genres LIKE ?";
        String[] args = new String[]{"%" + genre + "%"};
        try (Cursor cursor = db.query(TABLE_MOVIES, null, selection, args, null, null, "rating DESC, title ASC")) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    list.add(cursorToMovie(cursor));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    public synchronized List<CastMember> loadCastForMovie(long movieId) {
        List<CastMember> cast = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.query(TABLE_CAST, null, "movie_id = ?", new String[]{String.valueOf(movieId)}, null, null, "id ASC LIMIT 15")) {
            if (c != null) {
                while (c.moveToNext()) {
                    cast.add(new CastMember(
                            c.getString(c.getColumnIndexOrThrow("name")),
                            c.getString(c.getColumnIndexOrThrow("character")),
                            sanitizeNullableUrl(c.getString(c.getColumnIndexOrThrow("profile_url")))
                    ));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return cast;
    }
}
