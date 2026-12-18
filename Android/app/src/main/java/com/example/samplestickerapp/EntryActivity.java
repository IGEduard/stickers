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
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.splashscreen.SplashScreen;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class EntryActivity extends BaseActivity {
    private static final String TAG = "EntryActivity";
    private static final String PREFS_NAME = "entry";
    private static final String KEY_VALIDATED_VERSION_CODE = "validated_version_code";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean loading = true;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        // The system splash screen stays up while the packs load, instead of a separate progress screen.
        final SplashScreen splashScreen = SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
        splashScreen.setKeepOnScreenCondition(() -> loading);
        setContentView(R.layout.activity_entry);
        executor.execute(this::loadStickerPacks);
    }

    private void loadStickerPacks() {
        final Context context = getApplicationContext();
        ArrayList<StickerPack> stickerPackList = null;
        String error = null;
        try {
            stickerPackList = StickerPackLoader.fetchStickerPacks(context);
            if (stickerPackList.isEmpty()) {
                error = "could not find any packs";
            } else if (shouldValidate(context)) {
                for (StickerPack stickerPack : stickerPackList) {
                    StickerPackValidator.verifyStickerPackValidity(context, stickerPack);
                }
                markValidated(context);
            }
        } catch (Exception e) {
            Log.e(TAG, "error fetching sticker packs", e);
            error = e.getMessage();
        }
        final ArrayList<StickerPack> packs = stickerPackList;
        final String errorMessage = error;
        mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (errorMessage != null) {
                showErrorMessage(errorMessage);
            } else {
                showStickerPack(packs);
            }
            loading = false;
        });
    }

    /**
     * Checking every sticker reads the whole asset folder (tens of MB), which made every launch slow.
     * The stickers cannot change without a new app version, so release builds check once per version
     * (they are also checked before the build with tools/7tv_pack.py validate). Debug builds always check.
     */
    private static boolean shouldValidate(Context context) {
        return BuildConfig.DEBUG || prefs(context).getInt(KEY_VALIDATED_VERSION_CODE, -1) != BuildConfig.VERSION_CODE;
    }

    private static void markValidated(Context context) {
        prefs(context).edit().putInt(KEY_VALIDATED_VERSION_CODE, BuildConfig.VERSION_CODE).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private void showStickerPack(ArrayList<StickerPack> stickerPackList) {
        final Intent intent;
        if (stickerPackList.size() > 1) {
            intent = new Intent(this, StickerPackListActivity.class);
            intent.putParcelableArrayListExtra(StickerPackListActivity.EXTRA_STICKER_PACK_LIST_DATA, stickerPackList);
        } else {
            intent = new Intent(this, StickerPackDetailsActivity.class);
            intent.putExtra(StickerPackDetailsActivity.EXTRA_SHOW_UP_BUTTON, false);
            intent.putExtra(StickerPackDetailsActivity.EXTRA_STICKER_PACK_DATA, stickerPackList.get(0));
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(intent);
        finish();
    }

    private void showErrorMessage(String errorMessage) {
        Log.e(TAG, "error fetching sticker packs, " + errorMessage);
        final TextView errorMessageTV = findViewById(R.id.error_message);
        errorMessageTV.setText(getString(R.string.error_message, errorMessage));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
