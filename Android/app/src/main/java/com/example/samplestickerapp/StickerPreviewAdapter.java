/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.facebook.drawee.view.SimpleDraweeView;

import java.util.List;

public class StickerPreviewAdapter extends ListAdapter<Sticker, StickerPreviewViewHolder> {

    private static final float COLLAPSED_STICKER_PREVIEW_BACKGROUND_ALPHA = 1f;
    private static final float EXPANDED_STICKER_PREVIEW_BACKGROUND_ALPHA = 0.2f;

    @NonNull
    private StickerPack stickerPack;

    private final int cellSize;
    private final int cellPadding;
    private final Drawable errorDrawable;
    private final SimpleDraweeView expandedStickerPreview;

    private final LayoutInflater layoutInflater;
    @Nullable
    private OnStickerLongClickedListener longClickListener;
    private RecyclerView recyclerView;
    private View clickedStickerPreview;
    float expandedViewLeftX;
    float expandedViewTopY;

    StickerPreviewAdapter(
            @NonNull final LayoutInflater layoutInflater,
            final int errorResource,
            final int cellSize,
            final int cellPadding,
            @NonNull final StickerPack stickerPack,
            final SimpleDraweeView expandedStickerView) {
        super(new StickerDiffCallback());
        this.cellSize = cellSize;
        this.cellPadding = cellPadding;
        this.layoutInflater = layoutInflater;
        this.errorDrawable = ContextCompat.getDrawable(layoutInflater.getContext(), errorResource);
        this.stickerPack = stickerPack;
        this.expandedStickerPreview = expandedStickerView;
        submitList(stickerPack.getStickers());
    }

    /** Shows the pack after it changed. Only the stickers that differ are bound again, so the grid stays where it was. */
    void setStickerPack(@NonNull final StickerPack stickerPack) {
        // The sticker being previewed may be the one that goes away.
        hideExpandedStickerPreview();
        this.stickerPack = stickerPack;
        submitList(stickerPack.getStickers());
    }

    @Override
    public void onCurrentListChanged(@NonNull List<Sticker> previousList, @NonNull List<Sticker> currentList) {
        super.onCurrentListChanged(previousList, currentList);
        // The lists are compared in the background, so a preview may have been opened since setStickerPack.
        hideExpandedStickerPreview();
    }

    interface OnStickerLongClickedListener {
        void onStickerLongClicked(Sticker sticker);
    }

    void setOnStickerLongClickedListener(@NonNull OnStickerLongClickedListener listener) {
        longClickListener = listener;
    }

    @NonNull
    @Override
    public StickerPreviewViewHolder onCreateViewHolder(@NonNull final ViewGroup viewGroup, final int i) {
        View itemView = layoutInflater.inflate(R.layout.sticker_image_item, viewGroup, false);
        StickerPreviewViewHolder vh = new StickerPreviewViewHolder(itemView);

        // The cell fills its grid column so the stickers are spread evenly across the row.
        ViewGroup.LayoutParams layoutParams = vh.stickerPreviewView.getLayoutParams();
        layoutParams.height = cellSize;
        layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
        vh.stickerPreviewView.setLayoutParams(layoutParams);
        vh.stickerPreviewView.setPadding(cellPadding, cellPadding, cellPadding, cellPadding);

        return vh;
    }

    @Override
    public void onBindViewHolder(@NonNull final StickerPreviewViewHolder stickerPreviewViewHolder, final int i) {
        Sticker sticker = getItem(i);
        // Decoded at cell size; animated stickers play right in the grid.
        final int imageSize = cellSize - 2 * cellPadding;
        if (stickerPack.animatedStickerPack) {
            stickerPreviewViewHolder.stickerPreviewView.setImageDrawable(createAnimatedDrawable(sticker, imageSize));
        } else {
            StickerImageLoader.load(stickerPreviewViewHolder.stickerPreviewView,
                    StickerPackLoader.getStickerAssetUri(stickerPack.identifier, sticker.imageFileName), imageSize);
        }
        stickerPreviewViewHolder.stickerPreviewView.setOnClickListener(v -> expandPreview(stickerPreviewViewHolder.getBindingAdapterPosition(), stickerPreviewViewHolder.stickerPreviewView));
        if (longClickListener != null) {
            stickerPreviewViewHolder.stickerPreviewView.setOnLongClickListener(v -> {
                longClickListener.onStickerLongClicked(sticker);
                return true;
            });
        }
    }

    @Override
    public void onViewRecycled(@NonNull final StickerPreviewViewHolder stickerPreviewViewHolder) {
        super.onViewRecycled(stickerPreviewViewHolder);
        if (stickerPreviewViewHolder.itemView == clickedStickerPreview) {
            // The cell will show another sticker, so the preview must not touch it when it closes.
            clickedStickerPreview = null;
        }
        if (stickerPack.animatedStickerPack) {
            stickerPreviewViewHolder.stickerPreviewView.setImageDrawable(null);
        }
    }

    private Drawable createAnimatedDrawable(@NonNull final Sticker sticker, final int sizePx) {
        return new AnimatedStickerDrawable(layoutInflater.getContext().getContentResolver(), stickerPack.identifier, sticker.imageFileName, sizePx, errorDrawable);
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        this.recyclerView = recyclerView;
        recyclerView.addOnScrollListener(hideExpandedViewScrollListener);
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onDetachedFromRecyclerView(recyclerView);
        // The preview is not part of the grid: left open, nothing could close it once the grid is gone.
        hideExpandedStickerPreview();
        recyclerView.removeOnScrollListener(hideExpandedViewScrollListener);
        this.recyclerView = null;
    }

    private final RecyclerView.OnScrollListener hideExpandedViewScrollListener =
            new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                    super.onScrolled(recyclerView, dx, dy);
                    if (dx != 0 || dy != 0) {
                        hideExpandedStickerPreview();
                    }
                }
            };

    /** Returns false if the sticker is no longer on screen, in which case there is nothing to expand from. */
    private boolean positionExpandedStickerPreview(int selectedPosition) {
        if (expandedStickerPreview != null) {
            // Calculate the view's center (x, y), then use expandedStickerPreview's height and
            // width to
            // figure out what where to position it.
            final ViewGroup.MarginLayoutParams recyclerViewLayoutParams =
                    ((ViewGroup.MarginLayoutParams) recyclerView.getLayoutParams());
            final int recyclerViewLeftMargin = recyclerViewLayoutParams.leftMargin;
            final int recyclerViewRightMargin = recyclerViewLayoutParams.rightMargin;
            final int recyclerViewWidth = recyclerView.getWidth();
            final int recyclerViewHeight = recyclerView.getHeight();

            final StickerPreviewViewHolder clickedViewHolder =
                    (StickerPreviewViewHolder)
                            recyclerView.findViewHolderForAdapterPosition(selectedPosition);
            if (clickedViewHolder == null) {
                hideExpandedStickerPreview();
                return false;
            }
            clickedStickerPreview = clickedViewHolder.itemView;
            final float clickedViewCenterX =
                    clickedStickerPreview.getX()
                            + recyclerViewLeftMargin
                            + clickedStickerPreview.getWidth() / 2f;
            final float clickedViewCenterY =
                    clickedStickerPreview.getY() + clickedStickerPreview.getHeight() / 2f;

            expandedViewLeftX = clickedViewCenterX - expandedStickerPreview.getWidth() / 2f;
            expandedViewTopY = clickedViewCenterY - expandedStickerPreview.getHeight() / 2f;

            // If the new x or y positions are negative, anchor them to 0 to avoid clipping
            // the left side of the device and the top of the recycler view.
            expandedViewLeftX = Math.max(expandedViewLeftX, 0);
            expandedViewTopY = Math.max(expandedViewTopY, 0);

            // If the bottom or right sides are clipped, we need to move the top left positions
            // so that those sides are no longer clipped.
            final float adjustmentX =
                    Math.max(
                            expandedViewLeftX
                                    + expandedStickerPreview.getWidth()
                                    - recyclerViewWidth
                                    - recyclerViewRightMargin,
                            0);
            final float adjustmentY =
                    Math.max(expandedViewTopY + expandedStickerPreview.getHeight() - recyclerViewHeight, 0);

            expandedViewLeftX -= adjustmentX;
            expandedViewTopY -= adjustmentY;


            expandedStickerPreview.setX(expandedViewLeftX);
            expandedStickerPreview.setY(expandedViewTopY);
        }
        return true;
    }

    private void expandPreview(int position, View clickedStickerPreview) {
        // A cell can still be tapped while it is being removed, or after the grid let go of the adapter.
        if (position == RecyclerView.NO_POSITION || recyclerView == null) {
            return;
        }
        if (isStickerPreviewExpanded()) {
            hideExpandedStickerPreview();
            return;
        }

        this.clickedStickerPreview = clickedStickerPreview;
        if (expandedStickerPreview != null) {
            if (!positionExpandedStickerPreview(position)) {
                this.clickedStickerPreview = null;
                return;
            }

            final Sticker sticker = getItem(position);
            if (stickerPack.animatedStickerPack) {
                expandedStickerPreview.setImageDrawable(createAnimatedDrawable(sticker, expandedStickerPreview.getWidth()));
            } else {
                StickerImageLoader.load(expandedStickerPreview,
                        StickerPackLoader.getStickerAssetUri(stickerPack.identifier, sticker.imageFileName), expandedStickerPreview.getWidth());
            }

            expandedStickerPreview.setVisibility(View.VISIBLE);
            recyclerView.setAlpha(EXPANDED_STICKER_PREVIEW_BACKGROUND_ALPHA);

            expandedStickerPreview.setOnClickListener(v -> hideExpandedStickerPreview());
        }
    }

    public void hideExpandedStickerPreview() {
        if (isStickerPreviewExpanded() && expandedStickerPreview != null) {
            // The cell may have been recycled and the grid detached since the preview was opened.
            if (clickedStickerPreview != null) {
                clickedStickerPreview.setVisibility(View.VISIBLE);
                clickedStickerPreview = null;
            }
            expandedStickerPreview.setVisibility(View.INVISIBLE);
            if (stickerPack.animatedStickerPack) {
                expandedStickerPreview.setImageDrawable(null);
            }
            if (recyclerView != null) {
                recyclerView.setAlpha(COLLAPSED_STICKER_PREVIEW_BACKGROUND_ALPHA);
            }
        }
    }

    private boolean isStickerPreviewExpanded() {
        return expandedStickerPreview != null && expandedStickerPreview.getVisibility() == View.VISIBLE;
    }

    static class StickerDiffCallback extends DiffUtil.ItemCallback<Sticker> {
        @Override
        public boolean areItemsTheSame(@NonNull Sticker oldItem, @NonNull Sticker newItem) {
            return oldItem.imageFileName.equals(newItem.imageFileName);
        }

        @Override
        public boolean areContentsTheSame(@NonNull Sticker oldItem, @NonNull Sticker newItem) {
            return oldItem.emojis.equals(newItem.emojis) && oldItem.size == newItem.size;
        }
    }
}
