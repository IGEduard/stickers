/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.facebook.drawee.view.SimpleDraweeView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class StickerPackDetailsActivity extends AddStickerPackActivity {

    /**
     * Do not change below values of below 3 lines as this is also used by WhatsApp
     */
    public static final String EXTRA_STICKER_PACK_ID = "sticker_pack_id";
    public static final String EXTRA_STICKER_PACK_AUTHORITY = "sticker_pack_authority";
    public static final String EXTRA_STICKER_PACK_NAME = "sticker_pack_name";

    public static final String EXTRA_STICKER_PACK_WEBSITE = "sticker_pack_website";
    public static final String EXTRA_STICKER_PACK_EMAIL = "sticker_pack_email";
    public static final String EXTRA_STICKER_PACK_PRIVACY_POLICY = "sticker_pack_privacy_policy";
    public static final String EXTRA_STICKER_PACK_LICENSE_AGREEMENT = "sticker_pack_license_agreement";
    public static final String EXTRA_STICKER_PACK_TRAY_ICON = "sticker_pack_tray_icon";
    public static final String EXTRA_SHOW_UP_BUTTON = "show_up_button";
    public static final String EXTRA_STICKER_PACK_DATA = "sticker_pack";


    private static final String TAG = "StickerPackDetails";
    /** Not tied to the screen, so that leaving it does not cancel a change. */
    private static final ExecutorService PACK_CHANGES = Executors.newSingleThreadExecutor();

    private RecyclerView recyclerView;
    private GridLayoutManager layoutManager;
    private MaterialButton addButton;
    private TextView alreadyAddedText;
    private View addContainer;
    private StickerPack stickerPack;
    private View divider;
    private SimpleDraweeView expandedStickerView;
    /** Null until the number of columns is known. */
    private StickerPreviewAdapter adapter;
    /** Whether a WhatsApp app uses the pack, in which case it must keep enough stickers. */
    private boolean inWhatsApp;

    private final EmoteImporter.Listener importListener = this::reloadUserPack;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_sticker_pack_details);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);

        // Edge to edge: pad the app bar below the status bar and the add button above the navigation bar.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.app_bar), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            return insets;
        });
        final View bottomBar = findViewById(R.id.bottom_bar);
        final int bottomBarPadding = bottomBar.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(bottomBar, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), bottomBarPadding + bars.bottom);
            return insets;
        });

        boolean showUpButton = getIntent().getBooleanExtra(EXTRA_SHOW_UP_BUTTON, false);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            stickerPack = getIntent().getParcelableExtra(EXTRA_STICKER_PACK_DATA, StickerPack.class);
        } else {
            stickerPack = getIntent().getParcelableExtra(EXTRA_STICKER_PACK_DATA);
        }
        if (isUserPack()) {
            // The copy in the intent may be older than the last change.
            stickerPack = UserPackStore.get(this).getPack(stickerPack.identifier);
            if (stickerPack == null) {
                finish();
                return;
            }
        }
        expandedStickerView = findViewById(R.id.sticker_details_expanded_sticker);

        addButton = findViewById(R.id.add_to_whatsapp_button);
        alreadyAddedText = findViewById(R.id.already_added_text);
        addContainer = findViewById(R.id.add_container);
        layoutManager = new GridLayoutManager(this, 1);
        recyclerView = findViewById(R.id.sticker_list);
        recyclerView.setLayoutManager(layoutManager);
        final int imageSize = getResources().getDimensionPixelSize(R.dimen.sticker_pack_details_image_size);
        recyclerView.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                recyclerView.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                // The adapter is set only once the number of columns is known, so every sticker is loaded once.
                layoutManager.setSpanCount(Math.max(1, recyclerView.getWidth() / imageSize));
                showStickers();
            }
        });
        recyclerView.addOnScrollListener(dividerScrollListener);
        divider = findViewById(R.id.divider);
        addButton.setOnClickListener(v -> addStickerPackToWhatsApp(stickerPack.identifier, stickerPack.name));
        if (isUserPack()) {
            final TextView hint = findViewById(R.id.sticker_pack_details_tap_to_preview);
            hint.setText(R.string.user_pack_hint);
            alreadyAddedText.setText(getString(R.string.details_pack_already_added) + "\n" + getString(R.string.user_pack_hint));
        }
        showPackInfo();
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(showUpButton);
            getSupportActionBar().setTitle(showUpButton ? getResources().getString(R.string.title_activity_sticker_pack_details_multiple_pack) : getResources().getQuantityString(R.plurals.title_activity_sticker_packs_list, 1));
        }
        findViewById(R.id.sticker_pack_animation_indicator).setVisibility(stickerPack.animatedStickerPack ? View.VISIBLE : View.GONE);
    }

    private boolean isUserPack() {
        return UserPackStore.isUserPack(stickerPack.identifier);
    }

    private void showPackInfo() {
        final TextView packNameTextView = findViewById(R.id.pack_name);
        final TextView packPublisherTextView = findViewById(R.id.author);
        final TextView packSizeTextView = findViewById(R.id.pack_size);
        packNameTextView.setText(stickerPack.name);
        packPublisherTextView.setText(stickerPack.publisher);
        packSizeTextView.setText(Formatter.formatFileSize(this, stickerPack.getTotalSize()));
        if (!stickerPack.getStickers().isEmpty()) {
            StickerImageLoader.load(findViewById(R.id.tray_image), StickerPackLoader.getStickerAssetUri(stickerPack.identifier, stickerPack.trayImageFile),
                    getResources().getDimensionPixelSize(R.dimen.sticker_pack_details_tray_size));
        }
        final int missing = StickerPackValidator.STICKER_SIZE_MIN - stickerPack.getStickers().size();
        addButton.setEnabled(missing <= 0);
        addButton.setText(missing <= 0 ? getString(R.string.add_to_whatsapp)
                : getResources().getQuantityString(R.plurals.add_more_emotes, missing, missing));
    }

    private void showStickers() {
        adapter = new StickerPreviewAdapter(getLayoutInflater(), R.drawable.sticker_error,
                getResources().getDimensionPixelSize(R.dimen.sticker_pack_details_image_size),
                getResources().getDimensionPixelSize(R.dimen.sticker_pack_details_image_padding), stickerPack, expandedStickerView);
        if (isUserPack()) {
            adapter.setOnStickerLongClickedListener(this::confirmRemoveSticker);
        }
        recyclerView.setAdapter(adapter);
    }

    /** Shows the pack again if it was changed, here or on the search screen. */
    private void reloadUserPack() {
        final StickerPack current = UserPackStore.get(this).getPack(stickerPack.identifier);
        if (current == null) {
            finish();
        } else if (current != stickerPack) {
            stickerPack = current;
            showPackInfo();
            // The same adapter is kept: a new one would scroll the grid back to the top and
            // would not know about the sticker preview that may be open.
            if (adapter != null) {
                adapter.setStickerPack(stickerPack);
            }
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (stickerPack != null && isUserPack()) {
            getMenuInflater().inflate(R.menu.user_pack, menu);
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        final int id = item.getItemId();
        if (id == R.id.action_add_emotes) {
            final Intent intent = new Intent(this, EmoteSearchActivity.class);
            intent.putExtra(EmoteSearchActivity.EXTRA_PACK_IDENTIFIER, stickerPack.identifier);
            startActivity(intent);
        } else if (id == R.id.action_rename) {
            PackNameDialog.show(this, R.string.rename_pack, stickerPack.name,
                    name -> changePack(() -> UserPackStore.get(this).rename(stickerPack.identifier, name)));
        } else if (id == R.id.action_delete) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.delete_pack)
                    .setMessage(getString(R.string.delete_pack_message, stickerPack.name))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (dialog, which) -> changePack(() -> UserPackStore.get(this).delete(stickerPack.identifier)))
                    .show();
        } else {
            return super.onOptionsItemSelected(item);
        }
        return true;
    }

    private void confirmRemoveSticker(Sticker sticker) {
        if (inWhatsApp && stickerPack.getStickers().size() <= StickerPackValidator.STICKER_SIZE_MIN) {
            Toast.makeText(this, getString(R.string.pack_needs_stickers, StickerPackValidator.STICKER_SIZE_MIN), Toast.LENGTH_LONG).show();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.remove_sticker_message, sticker.accessibilityText))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.remove, (dialog, which) ->
                        changePack(() -> UserPackStore.get(this).removeSticker(stickerPack.identifier, sticker.imageFileName)))
                .show();
    }

    private interface PackChange {
        void run() throws IOException;
    }

    private void changePack(PackChange change) {
        PACK_CHANGES.execute(() -> {
            boolean saved = true;
            try {
                change.run();
            } catch (IOException e) {
                Log.e(TAG, "cannot change the pack", e);
                saved = false;
            }
            final boolean success = saved;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!success) {
                    Toast.makeText(this, R.string.pack_not_saved, Toast.LENGTH_LONG).show();
                }
                reloadUserPack();
            });
        });
    }

    private final RecyclerView.OnScrollListener dividerScrollListener = new RecyclerView.OnScrollListener() {
        @Override
        public void onScrollStateChanged(@NonNull final RecyclerView recyclerView, final int newState) {
            super.onScrollStateChanged(recyclerView, newState);
            updateDivider(recyclerView);
        }

        @Override
        public void onScrolled(@NonNull final RecyclerView recyclerView, final int dx, final int dy) {
            super.onScrolled(recyclerView, dx, dy);
            updateDivider(recyclerView);
        }

        private void updateDivider(RecyclerView recyclerView) {
            boolean showDivider = recyclerView.computeVerticalScrollOffset() > 0;
            if (divider != null) {
                divider.setVisibility(showDivider ? View.VISIBLE : View.INVISIBLE);
            }
        }
    };

    @Override
    protected void onStart() {
        super.onStart();
        if (isUserPack()) {
            EmoteImporter.addListener(importListener);
            reloadUserPack();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        EmoteImporter.removeListener(importListener);
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkIfPackIsAdded(stickerPack);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private void checkIfPackIsAdded(StickerPack stickerPack) {
        executor.execute(() -> {
            final boolean isWhitelisted = WhitelistCheck.isWhitelisted(StickerPackDetailsActivity.this, stickerPack.identifier);
            final boolean isInAnyWhatsApp = WhitelistCheck.isInAnyWhatsApp(StickerPackDetailsActivity.this, stickerPack.identifier);
            handler.post(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    inWhatsApp = isInAnyWhatsApp;
                    updateAddUI(isWhitelisted);
                }
            });
        });
    }

    private void updateAddUI(Boolean isWhitelisted) {
        addContainer.setVisibility(isWhitelisted ? View.GONE : View.VISIBLE);
        alreadyAddedText.setVisibility(isWhitelisted ? View.VISIBLE : View.GONE);
    }
}
