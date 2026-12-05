package com.streamvault.tv.models;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class MovieSection implements Serializable {
    private String id;
    private String title;
    private String subtitle;
    private String type; // "GENRE", "STUDIO", "FRANCHISE", "LANGUAGE", "FEATURED", "RATING"
    private List<Movie> movies = new ArrayList<>();

    public MovieSection() {}

    public MovieSection(String id, String title, String subtitle, String type, List<Movie> movies) {
        this.id = id;
        this.title = title;
        this.subtitle = subtitle;
        this.type = type;
        if (movies != null) {
            this.movies = movies;
        }
    }

    public String getId() { return id != null ? id : title; }
    public void setId(String id) { this.id = id; }

    public String getTitle() { return title != null ? title : "Collection"; }
    public void setTitle(String title) { this.title = title; }

    public String getSubtitle() { return subtitle != null ? subtitle : ""; }
    public void setSubtitle(String subtitle) { this.subtitle = subtitle; }

    public String getType() { return type != null ? type : "GENRE"; }
    public void setType(String type) { this.type = type; }

    public List<Movie> getMovies() { return movies; }
    public void setMovies(List<Movie> movies) { this.movies = movies != null ? movies : new ArrayList<>(); }

    public int getCount() { return movies != null ? movies.size() : 0; }
}
