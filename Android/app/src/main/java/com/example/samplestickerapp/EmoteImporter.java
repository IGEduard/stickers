package com.example.samplestickerapp;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Downloads 7TV emotes, converts them and puts them in the user's packs, one after another in the
 * background. Not tied to a screen, so leaving the search does not cancel what was already tapped.
 */
@MainThread
final class EmoteImporter {
    private static final String TAG = "EmoteImporter";

    interface Listener {
        /** An emote started or finished being added. */
        void onImportsChanged();
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Set<String> IN_PROGRESS = new HashSet<>();
    private static final List<Listener> LISTENERS = new ArrayList<>();

    private EmoteImporter() {
    }

    static void addListener(@NonNull Listener listener) {
        LISTENERS.add(listener);
    }

    static void removeListener(@NonNull Listener listener) {
        LISTENERS.remove(listener);
    }

    static boolean isInProgress(@NonNull String emoteId) {
        return IN_PROGRESS.contains(emoteId);
    }

    static void add(@NonNull Context anyContext, @NonNull SevenTvApi.Emote emote, @NonNull List<String> packIdentifiers) {
        if (!IN_PROGRESS.add(emote.id)) {
            return;
        }
        notifyListeners();
        final Context context = anyContext.getApplicationContext();
        EXECUTOR.execute(() -> {
            final String message = download(context, emote, packIdentifiers);
            UI.post(() -> {
                IN_PROGRESS.remove(emote.id);
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
                notifyListeners();
            });
        });
    }

    /** Returns what to tell the user. */
    private static String download(Context context, SevenTvApi.Emote emote, List<String> packIdentifiers) {
        try {
            final byte[] sticker = StickerConverter.convert(SevenTvApi.download(emote));
            boolean added = false;
            for (String identifier : packIdentifiers) {
                added |= UserPackStore.get(context).addSticker(identifier, emote, sticker);
            }
            return context.getString(added ? R.string.emote_added : R.string.emote_not_added_full, emote.name);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "cannot add emote " + emote.id, e);
            return context.getString(R.string.emote_not_added, emote.name);
        }
    }

    private static void notifyListeners() {
        for (Listener listener : new ArrayList<>(LISTENERS)) {
            listener.onImportsChanged();
        }
    }
}
