/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.facebook.drawee.view.SimpleDraweeView;
import com.google.android.material.button.MaterialButton;

class StickerPackListItemViewHolder extends RecyclerView.ViewHolder {

    final View container;
    final SimpleDraweeView trayView;
    final TextView titleView;
    final TextView subtitleView;
    final MaterialButton addButton;
    final ImageView animatedStickerPackIndicator;
    final LinearLayout imageRowView;

    StickerPackListItemViewHolder(final View itemView) {
        super(itemView);
        container = itemView;
        trayView = itemView.findViewById(R.id.sticker_pack_tray);
        titleView = itemView.findViewById(R.id.sticker_pack_title);
        subtitleView = itemView.findViewById(R.id.sticker_pack_subtitle);
        addButton = itemView.findViewById(R.id.add_button_on_list);
        imageRowView = itemView.findViewById(R.id.sticker_packs_list_item_image_list);
        animatedStickerPackIndicator = itemView.findViewById(R.id.sticker_pack_animation_indicator);
    }
}
