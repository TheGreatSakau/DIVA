package com.streamvault.tv;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.streamvault.tv.models.Movie;
import com.streamvault.tv.models.MovieSection;
import com.streamvault.tv.ui.MovieAdapter;

import java.util.ArrayList;
import java.util.List;

public class CategoryActivity extends AppCompatActivity implements MovieAdapter.OnMovieActionListener {

    private ImageView categoryBackdrop;
    private TextView txtCategoryTitle;
    private TextView txtCategoryCount;
    private TextView txtCategorySubtitle;
    private TextView txtFocusedMovieInfo;
    private Button btnCategoryBack;
    private RecyclerView recyclerCategoryGrid;
    private MovieAdapter movieAdapter;
    private List<Movie> movies = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_category);

        categoryBackdrop = findViewById(R.id.categoryBackdrop);
        txtCategoryTitle = findViewById(R.id.txtCategoryTitle);
        txtCategoryCount = findViewById(R.id.txtCategoryCount);
        txtCategorySubtitle = findViewById(R.id.txtCategorySubtitle);
        txtFocusedMovieInfo = findViewById(R.id.txtFocusedMovieInfo);
        btnCategoryBack = findViewById(R.id.btnCategoryBack);
        recyclerCategoryGrid = findViewById(R.id.recyclerCategoryGrid);

        btnCategoryBack.setOnClickListener(v -> finish());

        Intent intent = getIntent();
        String title = "Collection";
        String subtitle = "Browse collection";

        if (intent != null) {
            if (intent.hasExtra("section")) {
                MovieSection section = (MovieSection) intent.getSerializableExtra("section");
                if (section != null) {
                    title = section.getTitle();
                    subtitle = section.getSubtitle();
                    movies = section.getMovies();
                }
            } else if (intent.hasExtra("movies")) {
                title = intent.getStringExtra("title");
                subtitle = intent.getStringExtra("subtitle");
                List<Movie> list = (List<Movie>) intent.getSerializableExtra("movies");
                if (list != null) movies = list;
            }
        }

        txtCategoryTitle.setText(title);
        txtCategoryCount.setText(movies.size() + (movies.size() == 1 ? " TITLE" : " TITLES"));
        txtCategorySubtitle.setText(subtitle != null && !subtitle.isEmpty() ? subtitle : "All available titles in this collection");

        // TV 4-column landscape grid layout
        GridLayoutManager gridLayoutManager = new GridLayoutManager(this, 4);
        recyclerCategoryGrid.setLayoutManager(gridLayoutManager);
        recyclerCategoryGrid.setHasFixedSize(true);

        movieAdapter = new MovieAdapter(this, movies, this);
        recyclerCategoryGrid.setAdapter(movieAdapter);

        if (!movies.isEmpty()) {
            onMovieFocused(movies.get(0));
        }
    }

    @Override
    public void onMovieFocused(Movie movie) {
        if (movie == null) return;

        // Smooth backdrop transition
        if (movie.getBackdropUrl() != null && !movie.getBackdropUrl().isEmpty()) {
            Glide.with(this)
                    .load(movie.getBackdropUrl())
                    .transition(DrawableTransitionOptions.withCrossFade(300))
                    .placeholder(R.color.bg_dark)
                    .into(categoryBackdrop);
        }

        if (txtFocusedMovieInfo != null) {
            String rating = movie.getRating() > 0 ? ("⭐ " + movie.getRating() + "  •  ") : "";
            txtFocusedMovieInfo.setText(rating + movie.getYear() + "  •  " + movie.getResolution());
        }
    }

    @Override
    public void onMovieClicked(Movie movie) {
        if (movie == null) return;
        Intent intent = new Intent(this, DetailsActivity.class);
        intent.putExtra("movie", movie);
        startActivity(intent);
    }
}
