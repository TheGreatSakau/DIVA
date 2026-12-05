package com.streamvault.tv.models;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class Movie implements Serializable {
    private long id;
    private String title;
    private String originalFileName;
    private String filePath;
    private String streamUrl;
    private String year;
    private String posterUrl;
    private String backdropUrl;
    private String landscapeUrl;
    private String logoUrl;
    private String overview;
    private double rating;
    private int runtimeMinutes;
    private String genres;
    private String resolution;
    private long lastPositionMs;
    private long durationMs;
    private List<CastMember> cast = new ArrayList<>();
    private boolean isTvShow = false;
    private String category = "Movies";
    private String studio;
    private String collectionName;
    private String language;
    private String ottProviders;
    private int voteCount;
    private int tmdbId;
    private String director;
    private String tagline;
    private long addedAtMs;

    public Movie() {}

    public Movie(String title, String filePath, String streamUrl) {
        this.title = title;
        this.filePath = filePath;
        this.streamUrl = streamUrl;
        this.resolution = "1080p";
    }

    public long getId() { return id; }
    public void setId(long id) { this.id = id; }

    public String getTitle() { return title != null ? title : "Untitled"; }
    public void setTitle(String title) { this.title = title; }

    public String getOriginalFileName() { return originalFileName; }
    public void setOriginalFileName(String originalFileName) { this.originalFileName = originalFileName; }

    public String getFilePath() { return filePath; }
    public void setFilePath(String filePath) { this.filePath = filePath; }

    public String getStreamUrl() { return streamUrl != null ? streamUrl : filePath; }
    public void setStreamUrl(String streamUrl) { this.streamUrl = streamUrl; }

    public String getYear() { return year != null && !year.isEmpty() ? year : "2024"; }
    public void setYear(String year) { this.year = year; }

    public String getPosterUrl() { return posterUrl; }
    public void setPosterUrl(String posterUrl) { this.posterUrl = posterUrl; }

    public String getBackdropUrl() { return backdropUrl; }
    public void setBackdropUrl(String backdropUrl) { this.backdropUrl = backdropUrl; }

    public String getLandscapeUrl() { return landscapeUrl; }
    public void setLandscapeUrl(String landscapeUrl) { this.landscapeUrl = landscapeUrl; }

    public String getDisplayPosterUrl() {
        if (posterUrl != null && !posterUrl.isEmpty()) return posterUrl;
        if (backdropUrl != null && !backdropUrl.isEmpty()) return backdropUrl;
        return landscapeUrl;
    }

    public String getLogoUrl() { return logoUrl; }
    public void setLogoUrl(String logoUrl) { this.logoUrl = logoUrl; }

    public String getOverview() { return overview != null && !overview.isEmpty() ? overview : "No description available."; }
    public void setOverview(String overview) { this.overview = overview; }

    public double getRating() { return rating; }
    public void setRating(double rating) { this.rating = rating; }

    public int getRuntimeMinutes() { return runtimeMinutes; }
    public void setRuntimeMinutes(int runtimeMinutes) { this.runtimeMinutes = runtimeMinutes; }

    public String getFormattedRuntime() {
        if (runtimeMinutes <= 0) return "";
        int h = runtimeMinutes / 60;
        int m = runtimeMinutes % 60;
        return h > 0 ? (h + "h " + m + "m") : (m + "m");
    }

    public String getAgeRating() {
        if (genres == null) return "13+";
        String g = genres.toLowerCase();
        if (g.contains("animation") || g.contains("family")) return "All";
        if (g.contains("horror") || g.contains("crime") || rating >= 8.2) return "16+";
        if (g.contains("action") || g.contains("thriller") || g.contains("sci-fi")) return "13+";
        return "13+";
    }

    public String getGenres() { return genres != null ? genres : "Movies"; }
    public void setGenres(String genres) { this.genres = genres; }

    public String getResolution() { return resolution != null ? resolution : "1080p"; }
    public void setResolution(String resolution) { this.resolution = resolution; }

    public long getLastPositionMs() { return lastPositionMs; }
    public void setLastPositionMs(long lastPositionMs) { this.lastPositionMs = lastPositionMs; }

    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }

    public int getWatchProgressPercent() {
        if (durationMs <= 0 || lastPositionMs <= 0) return 0;
        int p = (int) ((lastPositionMs * 100) / durationMs);
        return Math.min(100, Math.max(0, p));
    }

    public List<CastMember> getCast() { return cast; }
    public void setCast(List<CastMember> cast) { this.cast = cast != null ? cast : new ArrayList<>(); }

    public boolean isTvShow() { return isTvShow; }
    public void setIsTvShow(boolean tvShow) { this.isTvShow = tvShow; }

    public String getCategory() { return category != null ? category : "Movies"; }
    public void setCategory(String category) { this.category = category; }

    public String getStudio() { return studio != null ? studio : ""; }
    public void setStudio(String studio) { this.studio = studio; }

    public String getCollectionName() { return collectionName != null ? collectionName : ""; }
    public void setCollectionName(String collectionName) { this.collectionName = collectionName; }

    public String getLanguage() { return language != null ? language : "English"; }
    public String getRawLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }

    public String getOttProviders() { return ottProviders != null ? ottProviders : ""; }
    public String getRawOttProviders() { return ottProviders; }
    public void setOttProviders(String ottProviders) { this.ottProviders = ottProviders; }

    public boolean isOnOtt(String ottKey) {
        if (ottKey == null || ottKey.isEmpty() || ottProviders == null || ottProviders.isEmpty()) {
            return false;
        }
        String needle = ottKey.trim().toLowerCase();
        String[] parts = ottProviders.toLowerCase().split(",");
        for (String p : parts) {
            if (p.trim().equals(needle)) return true;
        }
        return false;
    }

    public int getVoteCount() { return voteCount; }
    public void setVoteCount(int voteCount) { this.voteCount = voteCount; }

    public int getTmdbId() { return tmdbId; }
    public void setTmdbId(int tmdbId) { this.tmdbId = tmdbId; }

    public String getDirector() { return director != null ? director : ""; }
    public void setDirector(String director) { this.director = director; }

    public String getTagline() { return tagline != null ? tagline : ""; }
    public void setTagline(String tagline) { this.tagline = tagline; }

    public long getAddedAtMs() { return addedAtMs; }
    public void setAddedAtMs(long addedAtMs) { this.addedAtMs = addedAtMs; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Movie movie = (Movie) o;
        if (id > 0 && movie.id > 0) return id == movie.id;
        if (originalFileName != null && movie.originalFileName != null) {
            return originalFileName.equalsIgnoreCase(movie.originalFileName);
        }
        return title != null && title.equalsIgnoreCase(movie.title);
    }

    @Override
    public int hashCode() {
        if (id > 0) return Long.hashCode(id);
        if (originalFileName != null) return originalFileName.toLowerCase().hashCode();
        return title != null ? title.toLowerCase().hashCode() : 0;
    }
}
