package com.streamvault.tv.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.streamvault.tv.R;

import java.util.List;

public class GenreAdapter extends RecyclerView.Adapter<GenreAdapter.ViewHolder> {

    public interface OnGenreClickListener {
        void onGenreSelected(String genre);
    }

    private final Context context;
    private final List<String> genres;
    private final OnGenreClickListener listener;
    private int selectedPosition = 0;

    public GenreAdapter(Context context, List<String> genres, OnGenreClickListener listener) {
        this.context = context;
        this.genres = genres;
        this.listener = listener;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_genre_chip, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        String genre = genres.get(position);
        holder.btnChip.setText(genre.toUpperCase());

        boolean isSelected = (position == selectedPosition);
        if (isSelected) {
            holder.btnChip.setBackgroundResource(R.drawable.button_pill_active);
            holder.btnChip.setTextColor(ContextCompat.getColor(context, R.color.pill_active_text));
        } else {
            holder.btnChip.setBackgroundResource(R.drawable.button_pill_inactive);
            holder.btnChip.setTextColor(ContextCompat.getColor(context, R.color.pill_inactive_text));
        }

        holder.btnChip.setOnClickListener(v -> {
            int prev = selectedPosition;
            selectedPosition = holder.getAdapterPosition();
            notifyItemChanged(prev);
            notifyItemChanged(selectedPosition);
            if (listener != null) listener.onGenreSelected(genre);
        });

        holder.btnChip.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                int prev = selectedPosition;
                selectedPosition = holder.getAdapterPosition();
                notifyItemChanged(prev);
                notifyItemChanged(selectedPosition);
                if (listener != null) listener.onGenreSelected(genre);
            }
        });
    }

    @Override
    public int getItemCount() {
        return genres != null ? genres.size() : 0;
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {
        Button btnChip;
        public ViewHolder(@NonNull View itemView) {
            super(itemView);
            btnChip = (Button) itemView;
        }
    }
}
