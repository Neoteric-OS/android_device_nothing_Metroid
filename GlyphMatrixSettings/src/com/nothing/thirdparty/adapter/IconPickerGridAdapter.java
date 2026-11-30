/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.adapter;

import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.nothing.thirdparty.R;

import java.util.ArrayList;
import java.util.List;

/**
 * RecyclerView adapter displaying selectable circular Glyph Matrix notification icons in a grid.
 */
public final class IconPickerGridAdapter
        extends RecyclerView.Adapter<IconPickerGridAdapter.ViewHolder> {

    public static final class IconPickerOption {
        public final String value;
        public final CharSequence label;
        public final Drawable icon;
        public final boolean isCustom;

        public IconPickerOption(@Nullable String value, CharSequence label, Drawable icon) {
            this(value, label, icon, false);
        }

        public IconPickerOption(@Nullable String value, CharSequence label, Drawable icon,
                boolean isCustom) {
            this.value = value;
            this.label = label;
            this.icon = icon;
            this.isCustom = isCustom;
        }
    }

    public interface OnIconSelectedListener {
        void onIconSelected(IconPickerOption option);
    }

    public interface OnIconDeletedListener {
        void onIconDeleted(String value);
    }

    private final List<IconPickerOption> mOptions = new ArrayList<>();
    private String mSelectedValue;
    private final OnIconSelectedListener mListener;
    private final OnIconDeletedListener mDeleteListener;

    public IconPickerGridAdapter(OnIconSelectedListener listener) {
        this(listener, null);
    }

    public IconPickerGridAdapter(OnIconSelectedListener listener,
            @Nullable OnIconDeletedListener deleteListener) {
        mListener = listener;
        mDeleteListener = deleteListener;
    }

    public void setOptions(List<IconPickerOption> options, @Nullable String selectedValue) {
        mOptions.clear();
        mOptions.addAll(options);
        mSelectedValue = selectedValue;
        notifyDataSetChanged();
    }

    public void setSelectedValue(@Nullable String selectedValue) {
        String previous = mSelectedValue;
        mSelectedValue = selectedValue;
        for (int i = 0; i < mOptions.size(); i++) {
            String value = mOptions.get(i).value;
            if (value != null && (value.equals(previous) || value.equals(selectedValue))) {
                notifyItemChanged(i);
            }
        }
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_icon_picker_grid, parent, false);
        ViewHolder holder = new ViewHolder(view);
        holder.itemView.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos >= 0 && pos < mOptions.size()) {
                mListener.onIconSelected(mOptions.get(pos));
            }
        });
        if (mDeleteListener != null) {
            holder.deleteBadge.setOnClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos >= 0 && pos < mOptions.size()) {
                    mDeleteListener.onIconDeleted(mOptions.get(pos).value);
                }
            });
        }
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        IconPickerOption option = mOptions.get(position);
        holder.imageView.setImageDrawable(option.icon);
        holder.imageView.setContentDescription(option.label);
        boolean selected = option.value != null && option.value.equals(mSelectedValue);
        holder.imageView.setBackgroundResource(selected
                ? R.drawable.bg_toy_selected_ring
                : R.drawable.bg_toy_unselected);
        holder.deleteBadge.setVisibility(option.isCustom ? View.VISIBLE : View.GONE);
    }

    @Override
    public int getItemCount() {
        return mOptions.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final ImageView imageView;
        final ImageView deleteBadge;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            imageView = itemView.findViewById(R.id.icon_picker_image);
            deleteBadge = itemView.findViewById(R.id.icon_picker_delete_badge);
        }
    }
}
