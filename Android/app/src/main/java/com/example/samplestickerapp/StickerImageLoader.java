/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.net.Uri;

import androidx.annotation.NonNull;

import com.facebook.drawee.backends.pipeline.Fresco;
import com.facebook.drawee.view.SimpleDraweeView;
import com.facebook.imagepipeline.common.ResizeOptions;
import com.facebook.imagepipeline.request.ImageRequest;
import com.facebook.imagepipeline.request.ImageRequestBuilder;

/**
 * Loads sticker images at the size they are displayed. Stickers are 512x512; decoding them at
 * full size for 50dp previews wastes memory and makes scrolling stutter.
 */
final class StickerImageLoader {
    private StickerImageLoader() {
    }

    static void load(@NonNull SimpleDraweeView view, @NonNull Uri uri, int sizePx, boolean autoPlayAnimations) {
        final ImageRequest request = ImageRequestBuilder.newBuilderWithSource(uri)
                .setResizeOptions(new ResizeOptions(sizePx, sizePx))
                .build();
        view.setController(Fresco.newDraweeControllerBuilder()
                .setImageRequest(request)
                .setOldController(view.getController())
                .setAutoPlayAnimations(autoPlayAnimations)
                .build());
    }
}
