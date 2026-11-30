/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty.adapter;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.recyclerview.widget.RecyclerView;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.model.GlyphToyInfo;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public class GlyphToysAdapter extends RecyclerView.Adapter<GlyphToysAdapter.ToyViewHolder> {

    private final Context mContext;
    private final List<GlyphToyInfo> mToys;
    private final OnToyActionListener mListener;

    public interface OnToyActionListener {
        void onToySelected(GlyphToyInfo toy);
        void onToyActiveToggled(GlyphToyInfo toy, boolean active);
    }

    public GlyphToysAdapter(Context context, List<GlyphToyInfo> toys, OnToyActionListener listener) {
        mContext = context;
        mToys = toys;
        mListener = listener;
        setHasStableIds(true);
        sortToys();
    }

    /**
     * Sorts toys so enabled (active) toys remain in the start, and disabled ones follow.
     */
    public void sortToys() {
        Collections.sort(mToys, new Comparator<GlyphToyInfo>() {
            @Override
            public int compare(GlyphToyInfo t1, GlyphToyInfo t2) {
                if (t1.isActive() != t2.isActive()) {
                    return t1.isActive() ? -1 : 1; // Active first
                }
                return 0;
            }
        });
    }

    public void updateToys(List<GlyphToyInfo> newToys) {
        mToys.clear();
        if (newToys != null) {
            mToys.addAll(newToys);
        }
        sortToys();
        notifyDataSetChanged();
    }

    @Override
    public long getItemId(int position) {
        return mToys.get(position).getComponent().flattenToString().hashCode();
    }

    @Override
    public ToyViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(mContext).inflate(R.layout.item_glyph_toy_horizontal, parent, false);
        return new ToyViewHolder(view, mListener);
    }

    @Override
    public void onBindViewHolder(ToyViewHolder holder, int position) {
        GlyphToyInfo toy = mToys.get(position);
        holder.bind(toy);
    }

    @Override
    public int getItemCount() {
        return mToys.size();
    }

    public void setSelectedComponent(ComponentName component) {
        if (component == null) return;
        for (int position = 0; position < mToys.size(); position++) {
            GlyphToyInfo toy = mToys.get(position);
            boolean selected = component.equals(toy.getComponent());
            if (toy.isSelected() != selected) {
                toy.setSelected(selected);
                notifyItemChanged(position);
            }
        }
    }

    static class ToyViewHolder extends RecyclerView.ViewHolder {
        private final View mContainer;
        private final ImageView mIcon;
        private final ImageView mBadge;
        private GlyphToyInfo mBoundToy;
        private ComponentName mBoundComponent;
        private boolean mBoundSelected;
        private boolean mBoundActive;

        public ToyViewHolder(View itemView, final OnToyActionListener listener) {
            super(itemView);
            mContainer = itemView.findViewById(R.id.toy_item_container);
            mIcon = itemView.findViewById(R.id.toy_icon);
            mBadge = itemView.findViewById(R.id.toy_badge);

            mBadge.setOnClickListener(v -> {
                if (listener != null && mBoundToy != null) {
                    listener.onToyActiveToggled(mBoundToy, !mBoundToy.isActive());
                }
            });

            mContainer.setOnClickListener(v -> {
                if (listener != null && mBoundToy != null) {
                    listener.onToySelected(mBoundToy);
                }
            });
        }

        public void bind(final GlyphToyInfo toy) {
            mBoundToy = toy;
            ComponentName component = toy.getComponent();
            boolean componentChanged = !java.util.Objects.equals(component, mBoundComponent);

            if (componentChanged) {
                Drawable rawIcon = toy.getIcon();
                if (rawIcon instanceof BitmapDrawable) {
                    mIcon.setImageDrawable(rawIcon);
                } else if (rawIcon != null) {
                    Drawable icon = (rawIcon.getConstantState() != null)
                            ? rawIcon.getConstantState().newDrawable().mutate()
                            : rawIcon;
                    mIcon.setImageDrawable(icon);
                } else {
                    mIcon.setImageResource(R.drawable.ic_default_toy);
                }
            }

            boolean isSelected = toy.isSelected();
            if (componentChanged || isSelected != mBoundSelected) {
                mIcon.setBackgroundResource(isSelected ? R.drawable.bg_toy_selected_ring : R.drawable.bg_toy_unselected);
                mBoundSelected = isSelected;
            }

            boolean isActive = toy.isActive();
            if (componentChanged || isActive != mBoundActive) {
                mBadge.setImageResource(isActive ? R.drawable.ic_toy_badge_minus : R.drawable.ic_toy_badge_plus);
                mBoundActive = isActive;
            }

            mBoundComponent = component;
        }
    }
}
