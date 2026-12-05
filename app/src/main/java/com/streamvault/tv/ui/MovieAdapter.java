package com.streamvault.tv.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.CenterCrop;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.streamvault.tv.R;
import com.streamvault.tv.models.Movie;

import java.util.List;

public class MovieAdapter extends RecyclerView.Adapter<MovieAdapter.ViewHolder> {

    public interface OnMovieActionListener {
        void onMovieFocused(Movie movie);
        void onMovieClicked(Movie movie);
    }

    private final Context context;
    private List<Movie> movies;
    private final OnMovieActionListener listener;
    private int nextFocusUpId = View.NO_ID;

    public MovieAdapter(Context context, List<Movie> movies, OnMovieActionListener listener) {
        this.context = context;
        this.movies = movies;
        this.listener = listener;
    }

    public void setNextFocusUpId(int nextFocusUpId) {
        this.nextFocusUpId = nextFocusUpId;
    }

    public void updateMovies(List<Movie> newMovies) {
        this.movies = newMovies;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_movie_card, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Movie movie = movies.get(position);
        if (holder.txtTitle != null) {
            holder.txtTitle.setText(movie.getTitle());
        }

        String imgUrl = movie.getDisplayPosterUrl();
        if (imgUrl != null && !imgUrl.isEmpty()) {
            if (holder.txtTitle != null) holder.txtTitle.setVisibility(View.GONE);
            Glide.with(context)
                    .load(imgUrl)
                    .transform(new CenterCrop(), new RoundedCorners(14))
                    .placeholder(R.color.bg_card)
                    .error(R.color.bg_card)
                    .listener(new com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>() {
                        @Override
                        public boolean onLoadFailed(com.bumptech.glide.load.engine.GlideException e, Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, boolean isFirstResource) {
                            if (holder.txtTitle != null) holder.txtTitle.setVisibility(View.VISIBLE);
                            return false;
                        }

                        @Override
                        public boolean onResourceReady(android.graphics.drawable.Drawable resource, Object model, com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, com.bumptech.glide.load.DataSource dataSource, boolean isFirstResource) {
                            if (holder.txtTitle != null) holder.txtTitle.setVisibility(View.GONE);
                            return false;
                        }
                    })
                    .into(holder.imgPoster);
        } else {
            holder.imgPoster.setImageResource(R.color.bg_card);
            if (holder.txtTitle != null) holder.txtTitle.setVisibility(View.VISIBLE);
        }

        int progress = movie.getWatchProgressPercent();
        if (progress > 0) {
            holder.progressBar.setVisibility(View.VISIBLE);
            holder.progressBar.setProgress(progress);
        } else {
            holder.progressBar.setVisibility(View.GONE);
        }

        holder.itemView.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                v.setPivotX(v.getWidth() * 0.5f);
                v.setPivotY(v.getHeight() * 0.7f);
                v.animate().scaleX(1.08f).scaleY(1.08f).translationZ(24f).setDuration(150).start();
                if (listener != null) listener.onMovieFocused(movie);
            } else {
                v.animate().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(150).start();
            }
        });

        holder.itemView.setNextFocusUpId(nextFocusUpId);
        holder.itemView.setOnClickListener(v -> {
            if (listener != null) listener.onMovieClicked(movie);
        });
    }

    @Override
    public int getItemCount() {
        return movies != null ? movies.size() : 0;
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {
        ImageView imgPoster;
        TextView txtTitle;
        ProgressBar progressBar;

        public ViewHolder(@NonNull View itemView) {
            super(itemView);
            imgPoster = itemView.findViewById(R.id.imgPoster);
            txtTitle = itemView.findViewById(R.id.txtCardTitle);
            progressBar = itemView.findViewById(R.id.cardProgressBar);
        }
    }
}
