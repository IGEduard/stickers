package com.example.samplestickerapp;

import android.net.Uri;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.recyclerview.widget.RecyclerView;

import com.facebook.drawee.backends.pipeline.Fresco;
import com.facebook.drawee.view.SimpleDraweeView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Grid of 7TV search results. Emotes that are already in a pack have a check mark. */
final class EmoteSearchAdapter extends RecyclerView.Adapter<EmoteSearchAdapter.EmoteViewHolder> {
    /** Rebinds only the mark, so the animation does not start over. */
    private static final Object PAYLOAD_STATE = new Object();

    interface OnEmoteClickedListener {
        void onEmoteClicked(SevenTvApi.Emote emote);
    }

    interface AddedCheck {
        boolean isAdded(SevenTvApi.Emote emote);
    }

    static final class EmoteViewHolder extends RecyclerView.ViewHolder {
        final SimpleDraweeView imageView;
        final TextView nameView;
        final View addedView;
        final View progressView;

        EmoteViewHolder(View itemView) {
            super(itemView);
            imageView = itemView.findViewById(R.id.emote_image);
            nameView = itemView.findViewById(R.id.emote_name);
            addedView = itemView.findViewById(R.id.emote_added);
            progressView = itemView.findViewById(R.id.emote_progress);
        }
    }

    private final List<SevenTvApi.Emote> emotes = new ArrayList<>();
    private final Set<String> ids = new HashSet<>();
    private final OnEmoteClickedListener clickListener;
    private final AddedCheck addedCheck;

    EmoteSearchAdapter(@NonNull OnEmoteClickedListener clickListener, @NonNull AddedCheck addedCheck) {
        this.clickListener = clickListener;
        this.addedCheck = addedCheck;
    }

    void clear() {
        final int count = emotes.size();
        emotes.clear();
        ids.clear();
        notifyItemRangeRemoved(0, count);
    }

    /** The order can shift on 7TV between two pages, so an emote may come twice. */
    void append(@NonNull List<SevenTvApi.Emote> page) {
        final int start = emotes.size();
        for (SevenTvApi.Emote emote : page) {
            if (ids.add(emote.id)) {
                emotes.add(emote);
            }
        }
        notifyItemRangeInserted(start, emotes.size() - start);
    }

    void refreshStates() {
        notifyItemRangeChanged(0, emotes.size(), PAYLOAD_STATE);
    }

    @NonNull
    @Override
    public EmoteViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new EmoteViewHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.emote_search_item, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull EmoteViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (payloads.contains(PAYLOAD_STATE)) {
            bindState(holder, emotes.get(position));
        } else {
            onBindViewHolder(holder, position);
        }
    }

    @Override
    public void onBindViewHolder(@NonNull EmoteViewHolder holder, int position) {
        final SevenTvApi.Emote emote = emotes.get(position);
        holder.nameView.setText(emote.name);
        holder.imageView.setController(Fresco.newDraweeControllerBuilder()
                .setUri(Uri.parse(emote.previewUrl()))
                .setAutoPlayAnimations(true)
                .setOldController(holder.imageView.getController())
                .build());
        holder.itemView.setOnClickListener(v -> clickListener.onEmoteClicked(emote));
        bindState(holder, emote);
    }

    private void bindState(EmoteViewHolder holder, SevenTvApi.Emote emote) {
        final boolean inProgress = EmoteImporter.isInProgress(emote.id);
        holder.progressView.setVisibility(inProgress ? View.VISIBLE : View.GONE);
        holder.addedView.setVisibility(!inProgress && addedCheck.isAdded(emote) ? View.VISIBLE : View.GONE);
    }

    @Override
    public int getItemCount() {
        return emotes.size();
    }

    /**
     * The row that follows the emotes when the next page could not be loaded: what went wrong and a
     * button that tries again. It is a row of the list, not something drawn over it, so it hides no
     * emote and stays above the keyboard and the navigation bar the same way the emotes do.
     */
    static final class RetryRowAdapter extends RecyclerView.Adapter<RetryRowAdapter.RowViewHolder> {
        /** Rebinds the row where it is, instead of fading to a new one. */
        private static final Object PAYLOAD_CHANGED = new Object();

        static final class RowViewHolder extends RecyclerView.ViewHolder {
            final View contentView;
            final TextView messageView;
            final View progressView;

            RowViewHolder(View itemView, View contentView, TextView messageView, View progressView) {
                super(itemView);
                this.contentView = contentView;
                this.messageView = messageView;
                this.progressView = progressView;
            }
        }

        private final Runnable onRetry;
        private boolean shown;
        private boolean loading;
        @StringRes
        private int message;

        RetryRowAdapter(@NonNull Runnable onRetry) {
            this.onRetry = onRetry;
        }

        void showFailure(@StringRes int message) {
            this.message = message;
            loading = false;
            if (shown) {
                notifyItemChanged(0, PAYLOAD_CHANGED);
            } else {
                shown = true;
                notifyItemInserted(0);
            }
        }

        /** The row keeps its place while the page is asked for again, so the list does not jump. */
        void showLoading() {
            if (shown) {
                loading = true;
                notifyItemChanged(0, PAYLOAD_CHANGED);
            }
        }

        void hide() {
            if (shown) {
                shown = false;
                notifyItemRemoved(0);
            }
        }

        @NonNull
        @Override
        public RowViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final View row = LayoutInflater.from(parent.getContext()).inflate(R.layout.emote_search_retry_row, parent, false);
            row.findViewById(R.id.retry_row_button).setOnClickListener(v -> onRetry.run());
            return new RowViewHolder(row, row.findViewById(R.id.retry_row_content),
                    row.findViewById(R.id.retry_row_message), row.findViewById(R.id.retry_row_progress));
        }

        @Override
        public void onBindViewHolder(@NonNull RowViewHolder holder, int position) {
            holder.messageView.setText(message);
            // Hidden but still there while loading, so the row keeps its height.
            holder.contentView.setVisibility(loading ? View.INVISIBLE : View.VISIBLE);
            holder.progressView.setVisibility(loading ? View.VISIBLE : View.GONE);
        }

        @Override
        public int getItemCount() {
            return shown ? 1 : 0;
        }
    }
}
