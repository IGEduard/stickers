/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.content.Context;
import android.content.Intent;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.facebook.drawee.view.SimpleDraweeView;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class StickerPackListAdapter extends RecyclerView.Adapter<StickerPackListItemViewHolder> {
    static final int FILTER_ALL = 0;
    static final int FILTER_STATIC = 1;
    static final int FILTER_ANIMATED = 2;

    /** Rebinds only the add button, so the row's images are not reloaded (no flicker). */
    private static final Object PAYLOAD_ADD_STATE = new Object();

    @NonNull
    private List<StickerPack> allStickerPacks;
    @NonNull
    private List<StickerPack> stickerPacks;
    @NonNull
    private final OnAddButtonClickedListener onAddButtonClickedListener;
    private int maxNumberOfStickersInARow;
    private int minMarginBetweenImages;

    StickerPackListAdapter(@NonNull List<StickerPack> stickerPacks, @NonNull OnAddButtonClickedListener onAddButtonClickedListener) {
        this.allStickerPacks = stickerPacks;
        this.stickerPacks = new ArrayList<>(stickerPacks);
        this.onAddButtonClickedListener = onAddButtonClickedListener;
        setHasStableIds(true);
    }

    @Override
    public long getItemId(int position) {
        return stickerPacks.get(position).identifier.hashCode();
    }

    /** Replaces the packs; call {@link #filter} afterwards to show them. */
    void setPacks(@NonNull List<StickerPack> stickerPacks) {
        allStickerPacks = stickerPacks;
    }

    @NonNull
    @Override
    public StickerPackListItemViewHolder onCreateViewHolder(@NonNull final ViewGroup viewGroup, final int i) {
        final View stickerPackRow = LayoutInflater.from(viewGroup.getContext()).inflate(R.layout.sticker_packs_list_item, viewGroup, false);
        return new StickerPackListItemViewHolder(stickerPackRow);
    }

    @Override
    public void onBindViewHolder(@NonNull StickerPackListItemViewHolder viewHolder, int position, @NonNull List<Object> payloads) {
        if (payloads.contains(PAYLOAD_ADD_STATE)) {
            setAddButtonAppearance(viewHolder.addButton, stickerPacks.get(position));
        } else {
            onBindViewHolder(viewHolder, position);
        }
    }

    @Override
    public void onBindViewHolder(@NonNull final StickerPackListItemViewHolder viewHolder, final int index) {
        final StickerPack pack = stickerPacks.get(index);
        final Context context = viewHolder.itemView.getContext();

        viewHolder.titleView.setText(pack.name);
        final String dot = " " + context.getString(R.string.dot) + " ";
        final int count = pack.getStickers().size();
        viewHolder.subtitleView.setText(pack.publisher + dot
                + context.getResources().getQuantityString(R.plurals.sticker_count, count, count) + dot
                + Formatter.formatShortFileSize(context, pack.getTotalSize()));
        viewHolder.animatedStickerPackIndicator.setVisibility(pack.animatedStickerPack ? View.VISIBLE : View.GONE);

        final int traySize = context.getResources().getDimensionPixelSize(R.dimen.sticker_pack_list_item_tray_size);
        StickerImageLoader.load(viewHolder.trayView, StickerPackLoader.getStickerAssetUri(pack.identifier, pack.trayImageFile), traySize);

        viewHolder.container.setOnClickListener(view -> {
            Intent intent = new Intent(view.getContext(), StickerPackDetailsActivity.class);
            intent.putExtra(StickerPackDetailsActivity.EXTRA_SHOW_UP_BUTTON, true);
            intent.putExtra(StickerPackDetailsActivity.EXTRA_STICKER_PACK_DATA, pack);
            view.getContext().startActivity(intent);
        });

        bindPreviews(viewHolder.imageRowView, pack);
        setAddButtonAppearance(viewHolder.addButton, pack);
    }

    /** Reuses the preview views of the recycled row instead of inflating new ones on every bind. */
    private void bindPreviews(LinearLayout row, StickerPack pack) {
        final Context context = row.getContext();
        final int previewSize = context.getResources().getDimensionPixelSize(R.dimen.sticker_pack_list_item_preview_image_size);
        final int count = Math.min(maxNumberOfStickersInARow, pack.getStickers().size());
        while (row.getChildCount() < count) {
            row.addView(LayoutInflater.from(context).inflate(R.layout.sticker_packs_list_image_item, row, false));
        }
        for (int i = 0; i < row.getChildCount(); i++) {
            final SimpleDraweeView rowImage = (SimpleDraweeView) row.getChildAt(i);
            if (i >= count) {
                rowImage.setVisibility(View.GONE);
                continue;
            }
            rowImage.setVisibility(View.VISIBLE);
            StickerImageLoader.load(rowImage, StickerPackLoader.getStickerAssetUri(pack.identifier, pack.getStickers().get(i).imageFileName), previewSize);
            final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) rowImage.getLayoutParams();
            final int rightMargin = i != count - 1 ? Math.max(minMarginBetweenImages, 0) : 0;
            if (lp.rightMargin != rightMargin) {
                lp.rightMargin = rightMargin;
                lp.setMarginEnd(rightMargin);
                rowImage.setLayoutParams(lp);
            }
        }
    }

    private void setAddButtonAppearance(MaterialButton addButton, StickerPack pack) {
        final Context context = addButton.getContext();
        if (pack.getIsWhitelisted()) {
            addButton.setIconResource(R.drawable.ic_check_24);
            addButton.setEnabled(false);
            addButton.setOnClickListener(null);
            addButton.setContentDescription(context.getString(R.string.pack_added_content_description));
        } else {
            addButton.setIconResource(R.drawable.ic_add_24);
            // WhatsApp refuses packs with too few stickers; only the user's own packs can be like that.
            addButton.setEnabled(UserPackStore.isComplete(pack));
            addButton.setOnClickListener(v -> onAddButtonClickedListener.onAddButtonClicked(pack));
            addButton.setContentDescription(context.getString(R.string.add_button_content_description));
        }
    }

    @Override
    public int getItemCount() {
        return stickerPacks.size();
    }

    void setImageRowSpec(int maxNumberOfStickersInARow, int minMarginBetweenImages) {
        final boolean changed = this.maxNumberOfStickersInARow != maxNumberOfStickersInARow
                || this.minMarginBetweenImages != minMarginBetweenImages;
        this.maxNumberOfStickersInARow = maxNumberOfStickersInARow;
        this.minMarginBetweenImages = minMarginBetweenImages;
        if (changed) {
            notifyItemRangeChanged(0, getItemCount());
        }
    }

    /**
     * Shows only the packs of the given type whose name, identifier or one of whose stickers
     * matches the query (so searching "catJAM" finds the pack that contains it).
     */
    void filter(@NonNull String query, int type) {
        final String needle = query.trim().toLowerCase(Locale.ROOT);
        final List<StickerPack> result = new ArrayList<>();
        for (StickerPack pack : allStickerPacks) {
            if (type == FILTER_STATIC && pack.animatedStickerPack || type == FILTER_ANIMATED && !pack.animatedStickerPack) {
                continue;
            }
            if (needle.isEmpty() || matches(pack, needle)) {
                result.add(pack);
            }
        }
        final List<StickerPack> old = stickerPacks;
        final DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return old.size();
            }

            @Override
            public int getNewListSize() {
                return result.size();
            }

            @Override
            public boolean areItemsTheSame(int oldPosition, int newPosition) {
                return old.get(oldPosition).identifier.equals(result.get(newPosition).identifier);
            }

            @Override
            public boolean areContentsTheSame(int oldPosition, int newPosition) {
                // A pack changed by the user is a new object.
                return old.get(oldPosition) == result.get(newPosition);
            }
        });
        stickerPacks = result;
        diff.dispatchUpdatesTo(this);
    }

    private static boolean matches(StickerPack pack, String needle) {
        if (pack.name.toLowerCase(Locale.ROOT).contains(needle) || pack.identifier.toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        for (Sticker sticker : pack.getStickers()) {
            if (sticker.imageFileName.toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    /** Call after a pack's whitelist state changed. */
    void notifyAddStateChanged(StickerPack pack) {
        final int position = stickerPacks.indexOf(pack);
        if (position >= 0) {
            notifyItemChanged(position, PAYLOAD_ADD_STATE);
        }
    }

    public interface OnAddButtonClickedListener {
        void onAddButtonClicked(StickerPack stickerPack);
    }
}
