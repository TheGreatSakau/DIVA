package com.streamvault.tv.models;

import java.io.Serializable;

public class Episode implements Serializable {
    private long id;
    private long showId;
    private String seriesName;
    private String title;
    private String episodeCode; // e.g. "S01E01"
    private String filePath;
    private String streamUrl;
    private String thumbnailPath;
    private long durationMs;
    private long lastPositionMs;

    public Episode() {}

    public Episode(long showId, String seriesName, String title, String episodeCode, String filePath) {
        this.showId = showId;
        this.seriesName = seriesName;
        this.title = title;
        this.episodeCode = episodeCode;
        this.filePath = filePath;
        this.streamUrl = filePath;
    }

    public long getId() { return id; }
    public void setId(long id) { this.id = id; }

    public long getShowId() { return showId; }
    public void setShowId(long showId) { this.showId = showId; }

    public String getSeriesName() { return seriesName; }
    public void setSeriesName(String seriesName) { this.seriesName = seriesName; }

    public String getTitle() { return title != null ? title : (episodeCode != null ? episodeCode : "Episode"); }
    public void setTitle(String title) { this.title = title; }

    public String getEpisodeCode() { return episodeCode != null ? episodeCode : ""; }
    public void setEpisodeCode(String episodeCode) { this.episodeCode = episodeCode; }

    public String getFilePath() { return filePath; }
    public void setFilePath(String filePath) { this.filePath = filePath; }

    public String getStreamUrl() { return streamUrl != null ? streamUrl : filePath; }
    public void setStreamUrl(String streamUrl) { this.streamUrl = streamUrl; }

    public String getThumbnailPath() { return thumbnailPath; }
    public void setThumbnailPath(String thumbnailPath) { this.thumbnailPath = thumbnailPath; }

    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }

    public long getLastPositionMs() { return lastPositionMs; }
    public void setLastPositionMs(long lastPositionMs) { this.lastPositionMs = lastPositionMs; }

    public int getWatchProgressPercent() {
        if (durationMs <= 0 || lastPositionMs <= 0) return 0;
        int p = (int) ((lastPositionMs * 100) / durationMs);
        return Math.min(100, Math.max(0, p));
    }
}
