/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.app.Application;
import android.os.Build;

import com.facebook.drawee.backends.pipeline.Fresco;
import com.facebook.imagepipeline.core.ImagePipelineConfig;
import com.google.android.material.color.DynamicColors;

public class StickerApplication extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        // Android 12+: take the colors from the wallpaper; older versions keep the green theme.
        DynamicColors.applyToActivitiesIfAvailable(this);
        // Lets images be decoded at the size they are shown (ResizeOptions) instead of 512x512.
        final ImagePipelineConfig.Builder config = ImagePipelineConfig.newBuilder(this)
                .setDownsampleEnabled(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Only the 7TV search lets Fresco play animations, about 30 at once; every other image
            // is still (StickerImageLoader) or played by AnimatedStickerDrawable. By default Fresco
            // draws each frame into a new bitmap, and Android frees those slower than they are
            // made: the app grew by hundreds of MB a minute until it was closed. With this, an
            // animation keeps its next half second of frames in bitmaps it uses again and again,
            // and decodes them off the UI thread.
            // Not before Android 8: there bitmaps count against the app's small Java heap, which
            // the default way keeps within the limit of its cache and this one does not.
            config.experiment()
                    .setBalancedAnimationStrategy(true)
                    .setAnimationStrategyBufferLengthMilliseconds(500)
                    // Fresco keeps the frames of an emote that left the screen for 10 to 20 seconds,
                    // in case it comes back. If the same emote leaves twice in that time (a new
                    // search shows it while the old results fade out), this frees the older set at
                    // once instead of leaving it to the garbage collector.
                    .setEnableUnusedFrameLoaderCleanupSyncAndClear(true);
        }
        Fresco.initialize(this, config.build());
    }
}
