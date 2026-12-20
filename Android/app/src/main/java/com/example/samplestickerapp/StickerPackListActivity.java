/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the BSD-style license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.example.samplestickerapp;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.SearchView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.chip.ChipGroup;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class StickerPackListActivity extends AddStickerPackActivity {
    public static final String EXTRA_STICKER_PACK_LIST_DATA = "sticker_pack_list";
    private static final int STICKER_PREVIEW_DISPLAY_LIMIT = 6;
    private static final String STATE_QUERY = "query";
    private static final String STATE_MY_PACKS = "my_packs";
    private static final String TAG = "StickerPackListActivity";

    private LinearLayoutManager packLayoutManager;
    private RecyclerView packRecyclerView;
    private TextView emptyView;
    private View filterBar;
    private View searchButton;
    private ChipGroup filterChips;
    private StickerPackListAdapter allStickerPacksListAdapter;
    private ArrayList<StickerPack> stickerPackList;
    private List<StickerPack> userPacks = new ArrayList<>();
    private String query = "";
    /** Which tab is shown: the user's packs or the ones that come with the app. */
    private boolean showMyPacks;

    private final EmoteImporter.Listener importListener = this::reloadUserPacks;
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
        filterBar = findViewById(R.id.filter_bar);
        searchButton = findViewById(R.id.search_7tv_button);
        searchButton.setOnClickListener(v -> startActivity(new Intent(this, EmoteSearchActivity.class)));

        // Edge to edge: the app bar pads itself below the status bar, the bottom bar above the navigation bar.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.app_bar), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            return insets;
        });
        final int listPaddingBottom = getResources().getDimensionPixelSize(R.dimen.pack_list_bottom_padding);
        ViewCompat.setOnApplyWindowInsetsListener(packRecyclerView, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, v.getPaddingTop(), bars.right, listPaddingBottom);
            return insets;
        });

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            stickerPackList = getIntent().getParcelableArrayListExtra(EXTRA_STICKER_PACK_LIST_DATA, StickerPack.class);
        } else {
            stickerPackList = getIntent().getParcelableArrayListExtra(EXTRA_STICKER_PACK_LIST_DATA);
        }
        if (savedInstanceState != null) {
            query = savedInstanceState.getString(STATE_QUERY, "");
            showMyPacks = savedInstanceState.getBoolean(STATE_MY_PACKS);
        }
        showStickerPackList(stickerPackList);
        filterChips.setOnCheckedStateChangeListener((group, checkedIds) -> applyFilter());
        final BottomNavigationView tabs = findViewById(R.id.bottom_navigation);
        tabs.setSelectedItemId(showMyPacks ? R.id.tab_my_packs : R.id.tab_packs);
        tabs.setOnItemSelectedListener(item -> {
            final boolean myPacks = item.getItemId() == R.id.tab_my_packs;
            if (myPacks != showMyPacks) {
                showMyPacks = myPacks;
                query = "";
                showTab();
                packRecyclerView.scrollToPosition(0);
            }
            return true;
        });
        showTab();
    }

    private void showTab() {
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(showMyPacks ? getString(R.string.tab_my_packs)
                    : getResources().getQuantityString(R.plurals.title_activity_sticker_packs_list, stickerPackList.size()));
        }
        filterBar.setVisibility(showMyPacks ? View.GONE : View.VISIBLE);
        searchButton.setVisibility(showMyPacks ? View.VISIBLE : View.GONE);
        emptyView.setText(showMyPacks ? R.string.no_user_packs : R.string.no_packs_found);
        allStickerPacksListAdapter.setPacks(showMyPacks ? userPacks : stickerPackList);
        applyFilter();
        invalidateOptionsMenu();
    }

    private void reloadUserPacks() {
        userPacks = UserPackStore.get(this).getPacks();
        if (showMyPacks) {
            allStickerPacksListAdapter.setPacks(userPacks);
            applyFilter();
        }
    }

    private void createPack() {
        PackNameDialog.show(this, R.string.new_pack, "", name -> {
            try {
                final StickerPack pack = UserPackStore.get(this).create(name);
                final Intent intent = new Intent(this, EmoteSearchActivity.class);
                intent.putExtra(EmoteSearchActivity.EXTRA_PACK_IDENTIFIER, pack.identifier);
                startActivity(intent);
            } catch (IOException e) {
                Log.e(TAG, "cannot create a pack", e);
                Toast.makeText(this, R.string.pack_not_saved, Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == R.id.action_new_pack) {
            createPack();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.pack_list, menu);
        menu.findItem(R.id.action_new_pack).setVisible(showMyPacks);
        menu.findItem(R.id.action_search).setVisible(!showMyPacks);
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
        outState.putBoolean(STATE_MY_PACKS, showMyPacks);
    }

    private void applyFilter() {
        final int checked = filterChips.getCheckedChipId();
        final int type = checked == R.id.filter_static ? StickerPackListAdapter.FILTER_STATIC
                : checked == R.id.filter_animated ? StickerPackListAdapter.FILTER_ANIMATED
                : StickerPackListAdapter.FILTER_ALL;
        allStickerPacksListAdapter.filter(query, showMyPacks ? StickerPackListAdapter.FILTER_ALL : type);
        emptyView.setVisibility(allStickerPacksListAdapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onStart() {
        super.onStart();
        EmoteImporter.addListener(importListener);
        reloadUserPacks();
    }

    @Override
    protected void onStop() {
        super.onStop();
        EmoteImporter.removeListener(importListener);
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkWhiteListStatus(userPacks);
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
