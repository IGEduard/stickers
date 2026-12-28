package com.example.samplestickerapp;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
    /** For each pack identifier, the emotes that are waiting or being added to it. */
    private static final Map<String, Set<String>> PENDING = new HashMap<>();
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

    /**
     * How many emotes are on their way into the pack. The pack only changes when each one is done,
     * so they have to be counted towards its 30 stickers before that.
     */
    static int pendingFor(@NonNull StickerPack pack) {
        final Set<String> emoteIds = PENDING.get(pack.identifier);
        int count = 0;
        if (emoteIds != null) {
            for (String emoteId : emoteIds) {
                // One that was saved a moment ago is still here until finish() runs. Not counted twice.
                if (!UserPackStore.contains(pack, emoteId)) {
                    count++;
                }
            }
        }
        return count;
    }

    static void add(@NonNull Context anyContext, @NonNull SevenTvApi.Emote emote, @NonNull List<String> packIdentifiers) {
        if (!IN_PROGRESS.add(emote.id)) {
            return;
        }
        // A copy, so that exactly what is counted now is taken back when the import ends.
        final List<String> identifiers = new ArrayList<>(packIdentifiers);
        for (String identifier : identifiers) {
            Set<String> emoteIds = PENDING.get(identifier);
            if (emoteIds == null) {
                emoteIds = new HashSet<>();
                PENDING.put(identifier, emoteIds);
            }
            emoteIds.add(emote.id);
        }
        notifyListeners();
        final Context context = anyContext.getApplicationContext();
        EXECUTOR.execute(() -> {
            String message = null;
            try {
                message = download(context, emote, identifiers);
            } finally {
                // Always, or the emote would stay in progress and keep its place in the packs.
                final String result = message;
                UI.post(() -> finish(context, emote, identifiers, result));
            }
        });
    }

    private static void finish(Context context, SevenTvApi.Emote emote, List<String> packIdentifiers, @Nullable String message) {
        IN_PROGRESS.remove(emote.id);
        for (String identifier : packIdentifiers) {
            final Set<String> emoteIds = PENDING.get(identifier);
            if (emoteIds != null && emoteIds.remove(emote.id) && emoteIds.isEmpty()) {
                PENDING.remove(identifier);
            }
        }
        if (message != null) {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
        }
        notifyListeners();
    }

    /**
     * Returns what to tell the user. The steps fail for different reasons, so each one has its own
     * message instead of blaming the connection for everything.
     */
    private static String download(Context context, SevenTvApi.Emote emote, List<String> packIdentifiers) {
        final UserPackStore store = UserPackStore.get(context);
        // The emotes tapped before this one are in their packs by now. Look again, so that nothing is
        // downloaded and converted when there is nowhere to put it.
        final List<String> withRoom = new ArrayList<>();
        int gone = 0;
        for (String identifier : packIdentifiers) {
            final StickerPack pack = store.getPack(identifier);
            if (pack == null) {
                gone++;
            } else if (!UserPackStore.isFull(pack) && !UserPackStore.contains(pack, emote.id)) {
                withRoom.add(identifier);
            }
        }
        if (withRoom.isEmpty()) {
            return notAdded(context, emote, gone == packIdentifiers.size());
        }

        final byte[] emoteWebp;
        try {
            emoteWebp = SevenTvApi.download(emote);
        } catch (SevenTvApi.ServerException e) {
            Log.e(TAG, "7TV did not send emote " + emote.id, e);
            return context.getString(R.string.emote_not_added_server, emote.name);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "cannot download emote " + emote.id, e);
            return context.getString(R.string.emote_not_added, emote.name);
        }

        final byte[] sticker;
        try {
            sticker = StickerConverter.convert(emoteWebp);
        } catch (IOException | RuntimeException e) {
            // Converting uses neither the network nor the storage, so whatever fails here is about the
            // picture: not a WebP that can be read, or too big for WhatsApp however it is squeezed.
            Log.e(TAG, "cannot convert emote " + emote.id, e);
            return context.getString(R.string.emote_not_converted, emote.name);
        }

        boolean added = false;
        boolean notSaved = false;
        for (String identifier : withRoom) {
            try {
                added |= store.addSticker(identifier, emote, sticker);
            } catch (UserPackStore.PackGoneException e) {
                gone++;
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "cannot save emote " + emote.id + " in " + identifier, e);
                notSaved = true;
            }
        }
        if (added) {
            return context.getString(R.string.emote_added, emote.name);
        }
        return notSaved ? context.getString(R.string.pack_not_saved) : notAdded(context, emote, gone == packIdentifiers.size());
    }

    private static String notAdded(Context context, SevenTvApi.Emote emote, boolean packsGone) {
        return context.getString(packsGone ? R.string.emote_not_added_pack_deleted : R.string.emote_not_added_full, emote.name);
    }

    private static void notifyListeners() {
        for (Listener listener : new ArrayList<>(LISTENERS)) {
            listener.onImportsChanged();
        }
    }
}
