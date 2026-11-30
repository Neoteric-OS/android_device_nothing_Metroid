/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty.adapter;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.nothing.thirdparty.R;
import com.nothing.thirdparty.model.GlyphToyInfo;

import java.util.Collections;
import java.util.List;

public class GlyphToysAdapter extends RecyclerView.Adapter<GlyphToysAdapter.ToyViewHolder> {

    private final Context mContext;
    private final List<GlyphToyInfo> mToys;
    private final OnToyActionListener mListener;
    private boolean mToysEnabled = true;

    public interface OnToyActionListener {
        void onToySelected(GlyphToyInfo toy);
        void onToyActiveToggled(GlyphToyInfo toy, boolean active);
        void onToyOrderChanged();
    }

    public GlyphToysAdapter(Context context, List<GlyphToyInfo> toys, OnToyActionListener listener) {
        mContext = context;
        mToys = toys;
        mListener = listener;
        setHasStableIds(true);
    }

    public void updateToys(List<GlyphToyInfo> newToys) {
        mToys.clear();
        if (newToys != null) {
            mToys.addAll(newToys);
        }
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
        holder.bind(toy, mToysEnabled);
    }

    public void setToysEnabled(boolean enabled) {
        if (mToysEnabled != enabled) {
            mToysEnabled = enabled;
            notifyDataSetChanged();
        }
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

    /** Creates an ItemTouchHelper allowing horizontal drag-and-drop reordering. */
    public ItemTouchHelper createItemTouchHelper() {
        return new ItemTouchHelper(new ItemTouchHelper.Callback() {
            private boolean mOrderChanged;

            @Override
            public boolean isLongPressDragEnabled() {
                return true;
            }

            @Override
            public boolean isItemViewSwipeEnabled() {
                return false;
            }

            @Override
            public int getMovementFlags(@NonNull RecyclerView recyclerView,
                                        @NonNull RecyclerView.ViewHolder viewHolder) {
                int position = viewHolder.getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION || !canDragToyAt(position)) {
                    return 0;
                }
                return makeMovementFlags(ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT, 0);
            }

            @Override
            public boolean canDropOver(@NonNull RecyclerView recyclerView,
                                       @NonNull RecyclerView.ViewHolder current,
                                       @NonNull RecyclerView.ViewHolder target) {
                return current.getBindingAdapterPosition() != RecyclerView.NO_POSITION
                        && target.getBindingAdapterPosition() != RecyclerView.NO_POSITION;
            }

            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView,
                                  @NonNull RecyclerView.ViewHolder viewHolder,
                                  @NonNull RecyclerView.ViewHolder target) {
                int fromPos = viewHolder.getBindingAdapterPosition();
                int toPos = target.getBindingAdapterPosition();
                if (fromPos == RecyclerView.NO_POSITION || toPos == RecyclerView.NO_POSITION
                        || fromPos == toPos) {
                    return false;
                }
                if (fromPos < toPos) {
                    for (int i = fromPos; i < toPos; i++) {
                        Collections.swap(mToys, i, i + 1);
                    }
                } else {
                    for (int i = fromPos; i > toPos; i--) {
                        Collections.swap(mToys, i, i - 1);
                    }
                }
                notifyItemMoved(fromPos, toPos);
                mOrderChanged = true;
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
            }

            @Override
            public void onSelectedChanged(@Nullable RecyclerView.ViewHolder viewHolder,
                                          int actionState) {
                super.onSelectedChanged(viewHolder, actionState);
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    mOrderChanged = false;
                    View itemView = viewHolder.itemView;
                    // Disallow ancestors (e.g., parent Preference RecyclerView) from stealing drag.
                    ViewParent recyclerParent = itemView.getParent();
                    if (recyclerParent != null && recyclerParent.getParent() != null) {
                        recyclerParent.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    itemView.animate().scaleX(1.08f).scaleY(1.08f).alpha(0.92f)
                            .setDuration(150).start();
                    itemView.setTranslationZ(8f);
                }
            }

            @Override
            public void clearView(@NonNull RecyclerView recyclerView,
                                  @NonNull RecyclerView.ViewHolder viewHolder) {
                super.clearView(recyclerView, viewHolder);
                if (recyclerView.getParent() != null) {
                    recyclerView.getParent().requestDisallowInterceptTouchEvent(false);
                }
                View itemView = viewHolder.itemView;
                itemView.animate().cancel();
                itemView.setScaleX(1f);
                itemView.setScaleY(1f);
                itemView.setAlpha(1f);
                itemView.setTranslationZ(0f);
                if (mOrderChanged) {
                    mOrderChanged = false;
                    if (mListener != null) {
                        mListener.onToyOrderChanged();
                    }
                }
            }
        });
    }

    private boolean canDragToyAt(int position) {
        return mToysEnabled && position >= 0 && position < mToys.size() && mToys.size() > 1;
    }

    static class ToyViewHolder extends RecyclerView.ViewHolder {
        private final View mContainer;
        private final ImageView mIcon;
        private final ImageView mBadge;
        private GlyphToyInfo mBoundToy;
        private ComponentName mBoundComponent;
        private boolean mBoundSelected;
        private boolean mBoundActive;
        private boolean mBoundEnabled = true;

        public ToyViewHolder(View itemView, final OnToyActionListener listener) {
            super(itemView);
            mContainer = itemView.findViewById(R.id.toy_item_container);
            mIcon = itemView.findViewById(R.id.toy_icon);
            mBadge = itemView.findViewById(R.id.toy_badge);

            mBadge.setOnClickListener(v -> {
                if (mBoundEnabled && listener != null && mBoundToy != null) {
                    listener.onToyActiveToggled(mBoundToy, !mBoundToy.isActive());
                }
            });

            mContainer.setOnClickListener(v -> {
                if (mBoundEnabled && listener != null && mBoundToy != null) {
                    listener.onToySelected(mBoundToy);
                }
            });
        }

        public void bind(final GlyphToyInfo toy, boolean toysEnabled) {
            mBoundToy = toy;
            mBoundEnabled = toysEnabled;
            mContainer.setEnabled(toysEnabled);
            mContainer.setClickable(toysEnabled);
            mBadge.setEnabled(toysEnabled);
            mBadge.setClickable(toysEnabled);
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
