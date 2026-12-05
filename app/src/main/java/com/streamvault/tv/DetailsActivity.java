package com.streamvault.tv;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.streamvault.tv.models.Episode;
import com.streamvault.tv.models.Movie;
import com.streamvault.tv.storage.MovieDatabaseHelper;
import com.streamvault.tv.ui.CastAdapter;
import com.streamvault.tv.ui.EpisodeAdapter;

import java.util.Locale;

public class DetailsActivity extends AppCompatActivity {

    private Movie movie;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_details);

        movie = (Movie) getIntent().getSerializableExtra("movie");
        if (movie == null) {
            finish();
            return;
        }

        initViews();
    }

    private void initViews() {
        ImageView backdrop = findViewById(R.id.detailBackdrop);
        ImageView logo = findViewById(R.id.detailLogo);
        TextView title = findViewById(R.id.detailTitle);
        TextView rating = findViewById(R.id.detailRating);
        TextView year = findViewById(R.id.detailYear);
        TextView runtime = findViewById(R.id.detailRuntime);
        TextView quality = findViewById(R.id.detailQuality);
        TextView genres = findViewById(R.id.detailGenres);
        TextView overview = findViewById(R.id.detailOverview);

        Button btnPlay = findViewById(R.id.btnPlay);
        Button btnRestart = findViewById(R.id.btnRestart);
        RecyclerView recyclerCast = findViewById(R.id.recyclerCast);

        // Load 4K Backdrop (bounded decode prevents OOM on 1.9 GB TVs while staying crisp at 1080p UI)
        if (movie.getBackdropUrl() != null && !movie.getBackdropUrl().isEmpty()) {
            Glide.with(this)
                    .load(movie.getBackdropUrl())
                    .override(1280, 720)
                    .centerCrop()
                    .into(backdrop);
        }

        // Official Title Logo or bold title
        title.setVisibility(View.VISIBLE);
        title.setText(movie.getTitle());
        logo.setVisibility(View.GONE);

        if (movie.getLogoUrl() != null && !movie.getLogoUrl().isEmpty()) {
            Glide.with(this).load(movie.getLogoUrl())
                    .override(640, 200)
                    .fitCenter()
                    .listener(new com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>() {
                        @Override
                        public boolean onLoadFailed(com.bumptech.glide.load.engine.GlideException e, Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, boolean isFirstResource) {
                            title.setVisibility(View.VISIBLE);
                            logo.setVisibility(View.GONE);
                            return false;
                        }

                        @Override
                        public boolean onResourceReady(android.graphics.drawable.Drawable resource, Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, com.bumptech.glide.load.DataSource dataSource, boolean isFirstResource) {
                            title.setVisibility(View.GONE);
                            logo.setVisibility(View.VISIBLE);
                            return false;
                        }
                    })
                    .into(logo);
        }

        rating.setText(String.format(Locale.getDefault(), "%.1f", movie.getRating()));
        year.setText(movie.getYear());
        runtime.setText(movie.getFormattedRuntime());
        quality.setText(movie.getResolution() + " • Direct Play");
        genres.setText(movie.getGenres());
        overview.setText(movie.getOverview());

        // Episodes section for TV Shows
        View episodesSection = findViewById(R.id.episodesSection);
        RecyclerView recyclerEpisodes = findViewById(R.id.recyclerEpisodes);

        if (movie.isTvShow()) {
            MovieDatabaseHelper db = MovieDatabaseHelper.getInstance(this);
            java.util.List<Episode> rawEpisodes = db.getEpisodesForShowName(movie.getTitle());
            if (rawEpisodes.isEmpty()) {
                rawEpisodes = db.getEpisodesForShow(movie.getId());
            }
            java.util.List<Episode> episodes = new java.util.ArrayList<>();
            for (Episode ep : rawEpisodes) {
                String epPath = ep.getFilePath();
                if (epPath == null || epPath.trim().isEmpty()) {
                    db.deleteEpisodeById(ep.getId());
                    continue;
                }
                if (epPath.startsWith("http://") || epPath.startsWith("https://")) {
                    episodes.add(ep);
                } else {
                    java.io.File ef = new java.io.File(epPath);
                    if (ef.exists() && ef.isFile() && ef.length() > 0) {
                        episodes.add(ep);
                    } else {
                        db.deleteEpisodeById(ep.getId());
                    }
                }
            }

            if (!episodes.isEmpty()) {
                episodesSection.setVisibility(View.VISIBLE);
                recyclerEpisodes.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
                recyclerEpisodes.setAdapter(new EpisodeAdapter(this, episodes, movie.getBackdropUrl(), this::launchPlayerForEpisode));

                final Episode firstEp = episodes.get(0);
                btnPlay.setText("▶ Play " + firstEp.getEpisodeCode());
                btnPlay.setOnClickListener(v -> launchPlayerForEpisode(firstEp));
            } else {
                episodesSection.setVisibility(View.GONE);
                btnPlay.setText("▶ Play Show");
                btnPlay.setOnClickListener(v -> launchPlayer(movie.getLastPositionMs()));
            }
        } else {
            episodesSection.setVisibility(View.GONE);
            // Resume support for movies
            if (movie.getLastPositionMs() > 30000) {
                int minutes = (int) (movie.getLastPositionMs() / 60000);
                btnPlay.setText("RESUME (" + minutes + "m)");
                btnRestart.setVisibility(View.VISIBLE);
                btnRestart.setOnClickListener(v -> launchPlayer(0));
            } else {
                btnPlay.setText("PLAY MOVIE");
                btnRestart.setVisibility(View.GONE);
            }
            btnPlay.setOnClickListener(v -> launchPlayer(movie.getLastPositionMs()));
        }
        applyPopFocus(btnPlay, 1.10f);
        applyPopFocus(btnRestart, 1.10f);
        btnPlay.requestFocus();
        btnPlay.post(() -> {
            if (btnPlay.hasFocus()) {
                btnPlay.setScaleX(1.10f);
                btnPlay.setScaleY(1.10f);
                btnPlay.setTranslationZ(20f);
            }
        });

        // Cast Carousel (resolves portraits from shared Content/Cast/ seamlessly even across USB remounts!)
        if (movie.getCast() == null || movie.getCast().isEmpty()) {
            MovieDatabaseHelper db = MovieDatabaseHelper.getInstance(this);
            movie.setCast(db.loadCastForMovie(movie.getId()));
        }
        java.io.File movieFolder = com.streamvault.tv.storage.LocalMetadataManager.getMovieFolderForMovie(movie);
        if ((movie.getCast() == null || movie.getCast().isEmpty()) && movieFolder != null) {
            com.streamvault.tv.storage.LocalMetadataManager.loadCompleteMetadataPack(this, movieFolder, movie);
        }
        if (movie.getCast() != null && !movie.getCast().isEmpty()) {
            for (com.streamvault.tv.models.CastMember cm : movie.getCast()) {
                String pUrl = cm.getProfileUrl();
                if (pUrl != null && pUrl.toLowerCase().endsWith("null")) {
                    cm.setProfileUrl(null);
                    pUrl = null;
                }
                boolean needsSharedLookup = (pUrl == null || pUrl.isEmpty());
                String fileHint = null;
                if (!needsSharedLookup && pUrl.startsWith("file://")) {
                    String p = android.net.Uri.parse(pUrl).getPath();
                    if (p != null) {
                        java.io.File f = new java.io.File(p);
                        if (!f.exists() || f.length() <= 0) {
                            needsSharedLookup = true;
                            fileHint = f.getName();
                        }
                    }
                }
                if (needsSharedLookup) {
                    java.io.File shared = com.streamvault.tv.storage.SharedCastStore.resolveLocalPhotoFile(
                            this, movieFolder, cm.getPersonId(), cm.getName(), fileHint);
                    if (shared != null) {
                        cm.setProfileUrl(android.net.Uri.fromFile(shared).toString());
                    }
                }
            }
            recyclerCast.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
            recyclerCast.setAdapter(new CastAdapter(this, movie.getCast()));
        }
    }

    private void launchPlayerForEpisode(Episode episode) {
        if (episode == null) return;
        String epPath = episode.getFilePath();
        if (epPath != null && !epPath.startsWith("http://") && !epPath.startsWith("https://")) {
            java.io.File ef = new java.io.File(epPath);
            if (!ef.exists() || !ef.isFile() || ef.length() <= 0) {
                MovieDatabaseHelper.getInstance(this).deleteEpisodeById(episode.getId());
                android.widget.Toast.makeText(this, "This episode file was deleted or is no longer connected.", android.widget.Toast.LENGTH_LONG).show();
                finish();
                return;
            }
        }
        Movie epMovie = new Movie(episode.getTitle(), episode.getFilePath(), episode.getStreamUrl());
        epMovie.setId(episode.getId());
        epMovie.setPosterUrl(movie.getPosterUrl());
        epMovie.setBackdropUrl(movie.getBackdropUrl());
        epMovie.setLogoUrl(movie.getLogoUrl());
        if (movie.getRawLanguage() != null) {
            epMovie.setLanguage(movie.getRawLanguage());
        }
        epMovie.setLastPositionMs(episode.getLastPositionMs());

        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("movie", epMovie);
        intent.putExtra("is_episode", true);
        intent.putExtra("episode_id", episode.getId());
        intent.putExtra("start_position", episode.getLastPositionMs());
        startActivity(intent);
    }

    private void applyPopFocus(View view, float popScale) {
        if (view == null) return;
        view.setOnFocusChangeListener((v, hasFocus) -> v.animate()
                .scaleX(hasFocus ? popScale : 1.0f)
                .scaleY(hasFocus ? popScale : 1.0f)
                .translationZ(hasFocus ? 20f : 0f)
                .setDuration(140)
                .setInterpolator(hasFocus
                        ? new android.view.animation.OvershootInterpolator(1.3f)
                        : new android.view.animation.DecelerateInterpolator())
                .start());
    }

    private void launchPlayer(long startPositionMs) {
        String path = movie.getFilePath();
        if (path != null && !path.isEmpty() && !path.startsWith("http://") && !path.startsWith("https://")) {
            java.io.File f = new java.io.File(path);
            if (!f.exists() || !f.isFile() || f.length() <= 0) {
                MovieDatabaseHelper.getInstance(this).deleteMovieById(movie.getId());
                android.widget.Toast.makeText(this, "This file was deleted or the USB drive is disconnected.", android.widget.Toast.LENGTH_LONG).show();
                finish();
                return;
            }
        }
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("movie", movie);
        intent.putExtra("start_position", startPositionMs);
        startActivity(intent);
    }
}
