/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.app.Application;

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
        Fresco.initialize(this, ImagePipelineConfig.newBuilder(this)
                .setDownsampleEnabled(true)
                .build());
    }
}
