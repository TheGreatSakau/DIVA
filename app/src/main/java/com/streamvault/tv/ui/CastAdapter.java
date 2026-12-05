package com.streamvault.tv.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.CircleCrop;
import com.streamvault.tv.R;
import com.streamvault.tv.models.CastMember;

import java.util.List;

public class CastAdapter extends RecyclerView.Adapter<CastAdapter.ViewHolder> {

    private final Context context;
    private final List<CastMember> cast;

    public CastAdapter(Context context, List<CastMember> cast) {
        this.context = context;
        this.cast = cast;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_cast_card, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        CastMember member = cast.get(position);
        holder.txtName.setText(member.getName());
        holder.txtCharacter.setText(member.getCharacter());

        String profileUrl = member.getProfileUrl();
        if (profileUrl != null && !profileUrl.isEmpty() && !profileUrl.toLowerCase().endsWith("null")) {
            Glide.with(context)
                    .load(profileUrl)
                    .transform(new CircleCrop())
                    .placeholder(R.drawable.ic_launcher)
                    .error(R.drawable.ic_launcher)
                    .into(holder.imgAvatar);
        } else {
            holder.imgAvatar.setImageResource(R.drawable.ic_launcher);
        }

        holder.itemView.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                v.animate().scaleX(1.1f).scaleY(1.1f).setDuration(150).start();
            } else {
                v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(150).start();
            }
        });
    }

    @Override
    public int getItemCount() {
        return cast != null ? cast.size() : 0;
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {
        ImageView imgAvatar;
        TextView txtName;
        TextView txtCharacter;

        public ViewHolder(@NonNull View itemView) {
            super(itemView);
            imgAvatar = itemView.findViewById(R.id.imgCast);
            txtName = itemView.findViewById(R.id.txtCastName);
            txtCharacter = itemView.findViewById(R.id.txtCharacter);
        }
    }
}
