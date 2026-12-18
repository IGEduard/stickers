/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.View;
import android.view.ViewTreeObserver;

import androidx.appcompat.widget.SearchView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.chip.ChipGroup;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class StickerPackListActivity extends AddStickerPackActivity {
    public static final String EXTRA_STICKER_PACK_LIST_DATA = "sticker_pack_list";
    private static final int STICKER_PREVIEW_DISPLAY_LIMIT = 6;
    private static final String STATE_QUERY = "query";

    private LinearLayoutManager packLayoutManager;
    private RecyclerView packRecyclerView;
    private View emptyView;
    private ChipGroup filterChips;
    private StickerPackListAdapter allStickerPacksListAdapter;
    private ArrayList<StickerPack> stickerPackList;
    private String query = "";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_sticker_pack_list);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        packRecyclerView = findViewById(R.id.sticker_pack_list);
        emptyView = findViewById(R.id.empty_view);
        filterChips = findViewById(R.id.filter_chips);

        // Edge to edge: the app bar pads itself below the status bar, the list scrolls behind the navigation bar.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.app_bar), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            return insets;
        });
        final int listPaddingBottom = packRecyclerView.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(packRecyclerView, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, v.getPaddingTop(), bars.right, listPaddingBottom + bars.bottom);
            return insets;
        });

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            stickerPackList = getIntent().getParcelableArrayListExtra(EXTRA_STICKER_PACK_LIST_DATA, StickerPack.class);
        } else {
            stickerPackList = getIntent().getParcelableArrayListExtra(EXTRA_STICKER_PACK_LIST_DATA);
        }
        if (savedInstanceState != null) {
            query = savedInstanceState.getString(STATE_QUERY, "");
        }
        showStickerPackList(stickerPackList);
        filterChips.setOnCheckedStateChangeListener((group, checkedIds) -> applyFilter());
        applyFilter();
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(getResources().getQuantityString(R.plurals.title_activity_sticker_packs_list, stickerPackList.size()));
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.pack_list, menu);
        final SearchView searchView = (SearchView) menu.findItem(R.id.action_search).getActionView();
        if (searchView != null) {
            searchView.setQueryHint(getString(R.string.search_packs));
            searchView.setMaxWidth(Integer.MAX_VALUE);
            if (!query.isEmpty()) {
                menu.findItem(R.id.action_search).expandActionView();
                searchView.setQuery(query, false);
            }
            searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
                @Override
                public boolean onQueryTextSubmit(String text) {
                    searchView.clearFocus();
                    return true;
                }

                @Override
                public boolean onQueryTextChange(String text) {
                    query = text;
                    applyFilter();
                    return true;
                }
            });
        }
        return true;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_QUERY, query);
    }

    private void applyFilter() {
        final int checked = filterChips.getCheckedChipId();
        final int type = checked == R.id.filter_static ? StickerPackListAdapter.FILTER_STATIC
                : checked == R.id.filter_animated ? StickerPackListAdapter.FILTER_ANIMATED
                : StickerPackListAdapter.FILTER_ALL;
        allStickerPacksListAdapter.filter(query, type);
        emptyView.setVisibility(allStickerPacksListAdapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkWhiteListStatus(stickerPackList);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    /** Asks WhatsApp which packs are added and refreshes only the rows whose state changed. */
    private void checkWhiteListStatus(List<StickerPack> stickerPackList) {
        executor.execute(() -> {
            final boolean[] whitelisted = new boolean[stickerPackList.size()];
            for (int i = 0; i < whitelisted.length; i++) {
                whitelisted[i] = WhitelistCheck.isWhitelisted(StickerPackListActivity.this, stickerPackList.get(i).identifier);
            }
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                for (int i = 0; i < whitelisted.length; i++) {
                    final StickerPack pack = stickerPackList.get(i);
                    if (pack.getIsWhitelisted() != whitelisted[i]) {
                        pack.setIsWhitelisted(whitelisted[i]);
                        allStickerPacksListAdapter.notifyAddStateChanged(pack);
                    }
                }
            });
        });
    }

    private void showStickerPackList(List<StickerPack> stickerPackList) {
        allStickerPacksListAdapter = new StickerPackListAdapter(stickerPackList, onAddButtonClickedListener);
        packLayoutManager = new LinearLayoutManager(this);
        packRecyclerView.setLayoutManager(packLayoutManager);
        packRecyclerView.setHasFixedSize(true);
        packRecyclerView.setAdapter(allStickerPacksListAdapter);
        packRecyclerView.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                if (recalculateColumnCount()) {
                    packRecyclerView.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                }
            }
        });
    }

    private final StickerPackListAdapter.OnAddButtonClickedListener onAddButtonClickedListener = pack -> addStickerPackToWhatsApp(pack.identifier, pack.name);

    /** Fits as many previews as the row width allows, evenly spaced. Returns false until a row is laid out. */
    private boolean recalculateColumnCount() {
        final int previewSize = getResources().getDimensionPixelSize(R.dimen.sticker_pack_list_item_preview_image_size);
        final int firstVisibleItemPosition = packLayoutManager.findFirstVisibleItemPosition();
        final StickerPackListItemViewHolder viewHolder = (StickerPackListItemViewHolder) packRecyclerView.findViewHolderForAdapterPosition(firstVisibleItemPosition);
        if (viewHolder == null || viewHolder.imageRowView.getMeasuredWidth() == 0) {
            return false;
        }
        final int widthOfImageRow = viewHolder.imageRowView.getMeasuredWidth();
        final int maxNumberOfImagesInARow = Math.min(STICKER_PREVIEW_DISPLAY_LIMIT, Math.max(widthOfImageRow / previewSize, 1));
        final int minMarginBetweenImages = maxNumberOfImagesInARow > 1
                ? (widthOfImageRow - maxNumberOfImagesInARow * previewSize) / (maxNumberOfImagesInARow - 1)
                : 0;
        allStickerPacksListAdapter.setImageRowSpec(maxNumberOfImagesInARow, minMarginBetweenImages);
        return true;
    }
}
