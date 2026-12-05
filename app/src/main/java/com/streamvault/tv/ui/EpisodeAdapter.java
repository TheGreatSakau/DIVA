package com.streamvault.tv.ui;

import android.content.Context;
import android.net.Uri;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.streamvault.tv.R;
import com.streamvault.tv.models.Episode;

import java.io.File;
import java.util.List;

public class EpisodeAdapter extends RecyclerView.Adapter<EpisodeAdapter.EpisodeViewHolder> {

    public interface OnEpisodeClickListener {
        void onEpisodeClick(Episode episode);
    }

    private final Context context;
    private final List<Episode> episodes;
    private final String fallbackBackdropUrl;
    private final OnEpisodeClickListener listener;

    public EpisodeAdapter(Context context, List<Episode> episodes, String fallbackBackdropUrl, OnEpisodeClickListener listener) {
        this.context = context;
        this.episodes = episodes;
        this.fallbackBackdropUrl = fallbackBackdropUrl;
        this.listener = listener;
    }

    @NonNull
    @Override
    public EpisodeViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_episode_card, parent, false);
        return new EpisodeViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull EpisodeViewHolder holder, int position) {
        Episode ep = episodes.get(position);

        holder.txtEpisodeCode.setText(ep.getEpisodeCode());
        holder.txtEpisodeTitle.setText(ep.getTitle());

        String thumb = ep.getThumbnailPath();
        if (thumb != null && new File(thumb).exists()) {
            Glide.with(context)
                    .load(Uri.fromFile(new File(thumb)))
                    .placeholder(R.color.bg_card)
                    .into(holder.imgEpisodeThumb);
        } else if (fallbackBackdropUrl != null && !fallbackBackdropUrl.isEmpty()) {
            Glide.with(context)
                    .load(fallbackBackdropUrl)
                    .placeholder(R.color.bg_card)
                    .into(holder.imgEpisodeThumb);
        } else {
            holder.imgEpisodeThumb.setImageResource(R.color.bg_card);
        }

        int progress = ep.getWatchProgressPercent();
        if (progress > 0) {
            holder.progressBar.setVisibility(View.VISIBLE);
            holder.progressBar.setProgress(progress);
        } else {
            holder.progressBar.setVisibility(View.GONE);
        }

        holder.itemView.setOnClickListener(v -> {
            if (listener != null) listener.onEpisodeClick(ep);
        });

        // TV Remote Scale Animation on Focus
        holder.itemView.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                v.animate().scaleX(1.08f).scaleY(1.08f).translationZ(8f).setDuration(180).start();
            } else {
                v.animate().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(180).start();
            }
        });
    }

    @Override
    public int getItemCount() {
        return episodes != null ? episodes.size() : 0;
    }

    static class EpisodeViewHolder extends RecyclerView.ViewHolder {
        ImageView imgEpisodeThumb;
        TextView txtEpisodeCode;
        TextView txtEpisodeTitle;
        ProgressBar progressBar;

        public EpisodeViewHolder(@NonNull View itemView) {
            super(itemView);
            imgEpisodeThumb = itemView.findViewById(R.id.imgEpisodeThumb);
            txtEpisodeCode = itemView.findViewById(R.id.txtEpisodeCode);
            txtEpisodeTitle = itemView.findViewById(R.id.txtEpisodeTitle);
            progressBar = itemView.findViewById(R.id.episodeProgressBar);
        }
    }
}
