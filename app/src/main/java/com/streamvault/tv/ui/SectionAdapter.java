package com.streamvault.tv.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.streamvault.tv.R;
import com.streamvault.tv.models.Movie;
import com.streamvault.tv.models.MovieSection;

import java.util.ArrayList;
import java.util.List;

public class SectionAdapter extends RecyclerView.Adapter<SectionAdapter.ViewHolder> {

    public interface OnSectionActionListener {
        void onMovieFocused(Movie movie);
        default void onSectionMovieFocused(int sectionIndex, MovieSection section, Movie movie) {
            onMovieFocused(movie);
        }
        void onMovieClicked(Movie movie);
        default void onSectionMovieClicked(MovieSection section, Movie movie, int positionInRow) {
            onMovieClicked(movie);
        }
        void onViewAllClicked(MovieSection section);
    }

    private final Context context;
    private List<MovieSection> sections = new ArrayList<>();
    private final OnSectionActionListener listener;
    private final RecyclerView.RecycledViewPool sharedPool = new RecyclerView.RecycledViewPool();
    private int pendingScrollSectionIdx = -1;
    private int pendingScrollItemIdx = -1;
    private int firstRowNextFocusUpId = R.id.heroCard;

    public SectionAdapter(Context context, List<MovieSection> sections, OnSectionActionListener listener) {
        this.context = context;
        if (sections != null) {
            this.sections = sections;
        }
        this.listener = listener;
        sharedPool.setMaxRecycledViews(0, 25);
    }

    public void setFirstRowNextFocusUpId(int viewId) {
        this.firstRowNextFocusUpId = viewId;
    }

    public void updateSections(List<MovieSection> newSections) {
        this.sections = newSections != null ? newSections : new ArrayList<>();
        notifyDataSetChanged();
    }

    public void setPendingHorizontalScroll(int sectionIdx, int itemIdx) {
        this.pendingScrollSectionIdx = sectionIdx;
        this.pendingScrollItemIdx = itemIdx;
    }

    public int findSectionIndexById(String sectionId) {
        if (sectionId == null || sections == null) return -1;
        for (int i = 0; i < sections.size(); i++) {
            MovieSection s = sections.get(i);
            if (s != null && sectionId.equals(s.getId())) {
                return i;
            }
        }
        return -1;
    }

    public int findMovieIndexInSection(int sectionIdx, long movieId, String fallbackTitle, int fallbackPos) {
        if (sections == null || sectionIdx < 0 || sectionIdx >= sections.size()) return 0;
        List<Movie> movies = sections.get(sectionIdx).getMovies();
        if (movies == null || movies.isEmpty()) return 0;
        if (movieId > 0) {
            for (int i = 0; i < movies.size(); i++) {
                if (movies.get(i).getId() == movieId) return i;
            }
        }
        if (fallbackTitle != null && !fallbackTitle.isEmpty()) {
            for (int i = 0; i < movies.size(); i++) {
                if (fallbackTitle.equalsIgnoreCase(movies.get(i).getTitle())) return i;
            }
        }
        return Math.max(0, Math.min(fallbackPos, movies.size() - 1));
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_movie_section, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        MovieSection section = sections.get(position);

        holder.txtTitle.setText(section.getTitle());
        if (holder.txtBadge != null) holder.txtBadge.setVisibility(View.GONE);
        if (holder.txtSubtitle != null) holder.txtSubtitle.setVisibility(View.GONE);
        if (holder.btnViewAll != null) holder.btnViewAll.setVisibility(View.GONE);

        // Horizontal Row setup with Shared ViewPool
        LinearLayoutManager layoutManager = new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false);
        layoutManager.setInitialPrefetchItemCount(6);
        holder.recyclerMovies.setLayoutManager(layoutManager);
        holder.recyclerMovies.setRecycledViewPool(sharedPool);
        holder.recyclerMovies.setHasFixedSize(true);
        holder.recyclerMovies.setFocusable(false);

        MovieAdapter movieAdapter = new MovieAdapter(context, section.getMovies(), new MovieAdapter.OnMovieActionListener() {
            @Override
            public void onMovieFocused(Movie movie) {
                if (listener != null) {
                    int secPos = holder.getBindingAdapterPosition();
                    if (secPos == RecyclerView.NO_POSITION) secPos = position;
                    listener.onSectionMovieFocused(secPos, section, movie);
                }
            }

            @Override
            public void onMovieClicked(Movie movie) {
                if (listener != null) {
                    int idx = section.getMovies() != null ? section.getMovies().indexOf(movie) : 0;
                    listener.onSectionMovieClicked(section, movie, Math.max(0, idx));
                }
            }
        });
        if (position == 0) {
            movieAdapter.setNextFocusUpId(firstRowNextFocusUpId);
        }

        holder.recyclerMovies.setAdapter(movieAdapter);

        if (position == pendingScrollSectionIdx && pendingScrollItemIdx >= 0) {
            int scrollTarget = Math.min(pendingScrollItemIdx, Math.max(0, movieAdapter.getItemCount() - 1));
            // Only scroll horizontally if the target card would be offscreen on the right (0..5 already fit cleanly)
            if (scrollTarget >= 6) {
                layoutManager.scrollToPositionWithOffset(Math.max(0, scrollTarget - 3), 0);
            }
            pendingScrollSectionIdx = -1;
            pendingScrollItemIdx = -1;
        }
    }

    @Override
    public int getItemCount() {
        return sections != null ? sections.size() : 0;
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {
        TextView txtTitle;
        TextView txtBadge;
        TextView txtSubtitle;
        Button btnViewAll;
        public RecyclerView recyclerMovies;

        public ViewHolder(@NonNull View itemView) {
            super(itemView);
            txtTitle = itemView.findViewById(R.id.txtSectionTitle);
            txtBadge = itemView.findViewById(R.id.txtSectionBadge);
            txtSubtitle = itemView.findViewById(R.id.txtSectionSubtitle);
            btnViewAll = itemView.findViewById(R.id.btnViewAll);
            recyclerMovies = itemView.findViewById(R.id.recyclerSectionMovies);
        }
    }
}
