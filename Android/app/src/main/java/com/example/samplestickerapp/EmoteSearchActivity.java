package com.example.samplestickerapp;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.widget.SearchView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Searches 7TV. Opened from a pack, a tap adds the emote to that pack; otherwise it asks which
 * packs to add it to.
 */
public class EmoteSearchActivity extends BaseActivity {
    /** Identifier of the pack to add to. Without it, the user chooses for every emote. */
    public static final String EXTRA_PACK_IDENTIFIER = "pack_identifier";
    private static final String TAG = "EmoteSearchActivity";
    private static final String STATE_QUERY = "query";
    private static final long TYPING_DELAY_MS = 400;
    /** The next page is loaded when fewer rows than this are left below the screen. */
    private static final int ROWS_AHEAD = 4;
    /** How many pages in a row may bring nothing to show before the search stops asking for more. */
    private static final int MAX_EMPTY_PAGES = 5;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable startSearch = this::startSearch;
    private final EmoteImporter.Listener importListener = this::refreshPacks;

    private UserPackStore store;
    @Nullable
    private String packIdentifier;
    private List<StickerPack> packs = Collections.emptyList();
    private EmoteSearchAdapter adapter;
    private EmoteSearchAdapter.RetryRowAdapter retryRow;
    private RecyclerView list;
    private GridLayoutManager layoutManager;
    private View progressView;
    private TextView messageView;
    private View retryButton;

    private String query = "";
    private int nextPage;
    private boolean hasMore;
    private boolean loading;
    /** The last page asked for did not arrive. Nothing more is loaded until the user asks for it. */
    private boolean pageFailed;
    /** Pages in a row that had nothing new to show. */
    private int emptyPages;
    /** Changes with every new search, so that late answers to older ones are ignored. */
    private int searchNumber;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_emote_search);
        store = UserPackStore.get(this);
        packIdentifier = getIntent().getStringExtra(EXTRA_PACK_IDENTIFIER);

        final MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            final StickerPack pack = packIdentifier == null ? null : store.getPack(packIdentifier);
            getSupportActionBar().setTitle(pack == null ? getString(R.string.search_7tv) : getString(R.string.add_emotes_to, pack.name));
        }
        progressView = findViewById(R.id.search_progress);
        messageView = findViewById(R.id.search_message);
        retryButton = findViewById(R.id.search_retry);
        retryButton.setOnClickListener(v -> startSearch());

        list = findViewById(R.id.emote_list);
        applyInsets(list);
        adapter = new EmoteSearchAdapter(this::onEmoteClicked, this::isAdded);
        retryRow = new EmoteSearchAdapter.RetryRowAdapter(this::retryPage);
        final int columns = getResources().getConfiguration().screenWidthDp / getResources().getInteger(R.integer.emote_search_column_dp);
        layoutManager = new GridLayoutManager(this, Math.max(3, columns));
        layoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                // The row that offers to try again comes after the emotes and is as wide as the list.
                return position < adapter.getItemCount() ? 1 : layoutManager.getSpanCount();
            }
        });
        list.setLayoutManager(layoutManager);
        list.setAdapter(new ConcatAdapter(adapter, retryRow));
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                final int ahead = adapter.getItemCount() - 1 - layoutManager.findLastVisibleItemPosition();
                if (hasMore && !loading && !pageFailed && ahead < ROWS_AHEAD * layoutManager.getSpanCount()) {
                    loadNextPage();
                }
            }
        });

        if (savedInstanceState != null) {
            query = savedInstanceState.getString(STATE_QUERY, "");
        }
        final SearchView searchView = findViewById(R.id.emote_search);
        searchView.setQuery(query, false);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String text) {
                searchView.clearFocus();
                return true;
            }

            @Override
            public boolean onQueryTextChange(String text) {
                if (!text.trim().equals(query)) {
                    query = text.trim();
                    handler.removeCallbacks(startSearch);
                    handler.postDelayed(startSearch, TYPING_DELAY_MS);
                }
                return true;
            }
        });
        startSearch();
    }

    private void applyInsets(RecyclerView list) {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.app_bar), (v, insets) -> {
            final Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            return insets;
        });
        final int padding = list.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(list, (v, insets) -> {
            final Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(padding + bars.left, padding, padding + bars.right, padding + bars.bottom);
            return insets;
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        EmoteImporter.addListener(importListener);
        refreshPacks();
    }

    @Override
    protected void onStop() {
        super.onStop();
        EmoteImporter.removeListener(importListener);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_QUERY, query);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    private void refreshPacks() {
        packs = store.getPacks();
        adapter.refreshStates();
    }

    /** In the pack being filled, or in any pack when there isn't one. */
    private boolean isAdded(SevenTvApi.Emote emote) {
        for (StickerPack pack : packs) {
            if ((packIdentifier == null || packIdentifier.equals(pack.identifier)) && UserPackStore.contains(pack, emote.id)) {
                return true;
            }
        }
        return false;
    }

    private void startSearch() {
        handler.removeCallbacks(startSearch);
        searchNumber++;
        adapter.clear();
        retryRow.hide();
        nextPage = 1;
        hasMore = false;
        pageFailed = false;
        emptyPages = 0;
        loadNextPage();
    }

    /** The button of the row under the emotes. */
    private void retryPage() {
        if (pageFailed && !loading) {
            pageFailed = false;
            retryRow.showLoading();
            loadNextPage();
        }
    }

    private void loadNextPage() {
        loading = true;
        // Not only for the first page: the pages so far may have had nothing to show.
        progressView.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
        messageView.setVisibility(View.GONE);
        retryButton.setVisibility(View.GONE);
        final int number = searchNumber;
        final int page = nextPage;
        final String searched = query;
        executor.execute(() -> {
            SevenTvApi.Page result = null;
            int error = R.string.search_failed;
            try {
                result = SevenTvApi.search(searched, page);
            } catch (SevenTvApi.ServerException e) {
                Log.e(TAG, "7TV could not answer the search", e);
                error = R.string.search_failed_server;
            } catch (IOException e) {
                Log.e(TAG, "search failed", e);
            }
            final SevenTvApi.Page answer = result;
            final int message = error;
            handler.post(() -> {
                if (number == searchNumber && !isDestroyed()) {
                    showPage(answer, message);
                }
            });
        });
    }

    /** error says why there is no page; it is not used when there is one. */
    private void showPage(@Nullable SevenTvApi.Page page, @StringRes int error) {
        loading = false;
        progressView.setVisibility(View.GONE);
        if (page == null) {
            // Not tried again on its own: without a connection every scroll would fail the same way.
            pageFailed = true;
            if (adapter.getItemCount() == 0) {
                messageView.setText(error);
                messageView.setVisibility(View.VISIBLE);
                retryButton.setVisibility(View.VISIBLE);
            } else {
                // At the end of the list the new row would be just below the screen, where it is not seen.
                final boolean atEnd = !list.canScrollVertically(1);
                retryRow.showFailure(error);
                if (atEnd) {
                    list.scrollToPosition(adapter.getItemCount());
                }
            }
            return;
        }
        nextPage++;
        hasMore = page.hasMore;
        retryRow.hide();
        final int shown = adapter.getItemCount();
        adapter.append(page.emotes);
        if (adapter.getItemCount() > shown) {
            emptyPages = 0;
        } else if (hasMore) {
            // Every emote on the page was hidden or already shown. Nothing moved on the screen, so no
            // scroll is going to ask for the next page: ask now, but not forever.
            if (++emptyPages <= MAX_EMPTY_PAGES) {
                loadNextPage();
                return;
            }
            hasMore = false;
        }
        if (adapter.getItemCount() == 0) {
            messageView.setText(R.string.no_emotes_found);
            messageView.setVisibility(View.VISIBLE);
        }
    }

    private void onEmoteClicked(SevenTvApi.Emote emote) {
        if (EmoteImporter.isInProgress(emote.id)) {
            return;
        }
        if (packIdentifier == null) {
            choosePacks(emote);
            return;
        }
        final StickerPack pack = store.getPack(packIdentifier);
        if (pack == null) {
            finish();
        } else if (UserPackStore.contains(pack, emote.id)) {
            Toast.makeText(this, getString(R.string.emote_already_in_pack, emote.name), Toast.LENGTH_SHORT).show();
        } else if (!hasRoom(pack)) {
            Toast.makeText(this, R.string.pack_full, Toast.LENGTH_SHORT).show();
        } else {
            EmoteImporter.add(this, emote, Collections.singletonList(packIdentifier));
        }
    }

    /**
     * Emotes that are still being added take room too. Without them, quick taps would send more
     * emotes to a pack than it can hold.
     */
    private static boolean hasRoom(StickerPack pack) {
        return stickersWithPending(pack) < StickerPackValidator.STICKER_SIZE_MAX;
    }

    private static int stickersWithPending(StickerPack pack) {
        return pack.getStickers().size() + EmoteImporter.pendingFor(pack);
    }

    /** Offers the packs that have room and don't have the emote yet. */
    private void choosePacks(SevenTvApi.Emote emote) {
        final List<StickerPack> available = new ArrayList<>();
        for (StickerPack pack : store.getPacks()) {
            if (hasRoom(pack) && !UserPackStore.contains(pack, emote.id)) {
                available.add(pack);
            }
        }
        if (available.isEmpty()) {
            addToNewPack(emote);
            return;
        }
        final String[] labels = new String[available.size()];
        for (int i = 0; i < labels.length; i++) {
            final StickerPack pack = available.get(i);
            labels[i] = getString(R.string.pack_with_count, pack.name, stickersWithPending(pack), StickerPackValidator.STICKER_SIZE_MAX);
        }
        final boolean[] checked = new boolean[labels.length];
        checked[0] = labels.length == 1;
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.add_emote_to, emote.name))
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                .setNeutralButton(R.string.new_pack, (dialog, which) -> addToNewPack(emote))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.add, (dialog, which) -> {
                    final List<String> chosen = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) {
                        if (checked[i]) {
                            chosen.add(available.get(i).identifier);
                        }
                    }
                    if (!chosen.isEmpty()) {
                        EmoteImporter.add(this, emote, chosen);
                    }
                })
                .show();
    }

    private void addToNewPack(SevenTvApi.Emote emote) {
        PackNameDialog.show(this, R.string.new_pack, "", name -> {
            try {
                final StickerPack pack = store.create(name);
                EmoteImporter.add(this, emote, Collections.singletonList(pack.identifier));
            } catch (IOException e) {
                Log.e(TAG, "cannot create a pack", e);
                Toast.makeText(this, R.string.pack_not_saved, Toast.LENGTH_LONG).show();
            }
        });
    }
}
