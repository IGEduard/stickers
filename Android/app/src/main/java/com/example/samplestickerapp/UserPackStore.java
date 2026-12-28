package com.example.samplestickerapp;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.util.AtomicFile;

import com.facebook.drawee.backends.pipeline.Fresco;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * The packs made by the user, kept in the app's private storage: one folder of stickers per pack
 * and one JSON file that lists them. {@link StickerContentProvider} serves them to WhatsApp together
 * with the bundled ones.
 *
 * <p>Sticker files are written before the list mentions them and deleted after it stops doing so,
 * so whatever gets interrupted, a listed sticker always exists. StickerPack objects are replaced,
 * never changed, when a pack changes.
 */
final class UserPackStore {
    private static final String TAG = "UserPackStore";
    private static final String IDENTIFIER_PREFIX = "User_";
    static final String TRAY_FILE = "tray_image.png";
    private static final String DEFAULT_EMOJI = "😀";

    /**
     * The pack was deleted in the meantime. It has a type of its own because a file that cannot be
     * written is a FileNotFoundException too.
     */
    static final class PackGoneException extends FileNotFoundException {
        PackGoneException(String message) {
            super(message);
        }
    }

    private static UserPackStore instance;

    private final File folder;
    private final AtomicFile listFile;
    private final String publisher;
    private List<StickerPack> packs;

    @NonNull
    static synchronized UserPackStore get(@NonNull Context context) {
        if (instance == null) {
            instance = new UserPackStore(new File(context.getFilesDir(), "user_packs"), context.getString(R.string.app_name));
        }
        return instance;
    }

    private UserPackStore(File folder, String publisher) {
        this.folder = folder;
        this.listFile = new AtomicFile(new File(folder, "packs.json"));
        this.publisher = publisher;
    }

    static boolean isUserPack(@NonNull String identifier) {
        return identifier.startsWith(IDENTIFIER_PREFIX);
    }

    /** WhatsApp only takes packs of 3 to 30 stickers. */
    static boolean isComplete(@NonNull StickerPack pack) {
        return pack.getStickers().size() >= StickerPackValidator.STICKER_SIZE_MIN;
    }

    static boolean isFull(@NonNull StickerPack pack) {
        return pack.getStickers().size() >= StickerPackValidator.STICKER_SIZE_MAX;
    }

    static boolean contains(@NonNull StickerPack pack, @NonNull String emoteId) {
        return indexOfSticker(pack, stickerFileName(emoteId)) >= 0;
    }

    @NonNull
    synchronized List<StickerPack> getPacks() {
        return new ArrayList<>(load());
    }

    @Nullable
    synchronized StickerPack getPack(@NonNull String identifier) {
        for (StickerPack pack : load()) {
            if (pack.identifier.equals(identifier)) {
                return pack;
            }
        }
        return null;
    }

    @NonNull
    synchronized StickerPack create(@NonNull String name) throws IOException {
        final String identifier = IDENTIFIER_PREFIX + UUID.randomUUID().toString().replace("-", "");
        final StickerPack pack = newPack(identifier, cleanName(name), 1, Collections.emptyList());
        final List<StickerPack> changed = getPacks();
        changed.add(pack);
        save(changed);
        return pack;
    }

    synchronized void rename(@NonNull String identifier, @NonNull String name) throws IOException {
        final StickerPack pack = require(identifier);
        replace(pack, cleanName(name), pack.getStickers());
    }

    synchronized void delete(@NonNull String identifier) throws IOException {
        final StickerPack pack = require(identifier);
        final List<StickerPack> changed = getPacks();
        changed.remove(pack);
        save(changed);
        for (Sticker sticker : pack.getStickers()) {
            deleteFile(fileOf(identifier, sticker.imageFileName));
        }
        deleteFile(fileOf(identifier, TRAY_FILE));
        deleteFile(new File(folder, identifier));
    }

    /** Returns false if the pack is full or already has the emote. */
    synchronized boolean addSticker(@NonNull String identifier, @NonNull SevenTvApi.Emote emote, @NonNull byte[] webp) throws IOException {
        final StickerPack pack = require(identifier);
        if (isFull(pack) || contains(pack, emote.id)) {
            return false;
        }
        final String fileName = stickerFileName(emote.id);
        write(fileOf(identifier, fileName), webp);
        if (pack.getStickers().isEmpty()) {
            writeTrayImage(identifier, webp);
        }
        final int maxLength = StickerPackValidator.MAX_ANIMATED_STICKER_A11Y_TEXT_CHAR_LIMIT;
        final String description = emote.name.substring(0, Math.min(emote.name.length(), maxLength));
        final List<Sticker> stickers = new ArrayList<>(pack.getStickers());
        stickers.add(newSticker(fileName, description, webp.length));
        replace(pack, pack.name, stickers);
        return true;
    }

    synchronized void removeSticker(@NonNull String identifier, @NonNull String fileName) throws IOException {
        final StickerPack pack = require(identifier);
        final int index = indexOfSticker(pack, fileName);
        if (index < 0) {
            return;
        }
        final List<Sticker> stickers = new ArrayList<>(pack.getStickers());
        stickers.remove(index);
        if (index == 0 && !stickers.isEmpty()) {
            // The pack's icon was made from the sticker that goes away.
            final byte[] first = new AtomicFile(fileOf(identifier, stickers.get(0).imageFileName)).readFully();
            writeTrayImage(identifier, first);
        }
        replace(pack, pack.name, stickers);
        deleteFile(fileOf(identifier, fileName));
    }

    /** The file of a listed sticker or pack icon, else null: names come from other apps through the provider. */
    @Nullable
    synchronized File getFile(@NonNull String identifier, @NonNull String fileName) {
        final StickerPack pack = getPack(identifier);
        if (pack == null || !fileName.equals(TRAY_FILE) && indexOfSticker(pack, fileName) < 0) {
            return null;
        }
        return fileOf(identifier, fileName);
    }

    private void writeTrayImage(String identifier, byte[] sticker) throws IOException {
        write(fileOf(identifier, TRAY_FILE), StickerConverter.createTrayImage(sticker));
        // The icon always has the same name, so the app would keep showing the old one.
        Fresco.getImagePipeline().evictFromCache(StickerPackLoader.getStickerAssetUri(identifier, TRAY_FILE));
    }

    private StickerPack require(String identifier) throws IOException {
        final StickerPack pack = getPack(identifier);
        if (pack == null) {
            throw new PackGoneException("the pack no longer exists: " + identifier);
        }
        return pack;
    }

    /** Saves the pack with a new version number, which is how WhatsApp knows to load it again. */
    private void replace(StickerPack pack, String name, List<Sticker> stickers) throws IOException {
        final StickerPack changedPack = newPack(pack.identifier, name, Integer.parseInt(pack.imageDataVersion) + 1, stickers);
        changedPack.setIsWhitelisted(pack.getIsWhitelisted());
        final List<StickerPack> changed = getPacks();
        changed.set(changed.indexOf(pack), changedPack);
        save(changed);
    }

    private StickerPack newPack(String identifier, String name, int version, List<Sticker> stickers) {
        final StickerPack pack = new StickerPack(identifier, name, publisher, TRAY_FILE, "", "", "", "", String.valueOf(version), false, true);
        pack.setStickers(stickers);
        return pack;
    }

    private static Sticker newSticker(String fileName, String description, long size) {
        final Sticker sticker = new Sticker(fileName, Collections.singletonList(DEFAULT_EMOJI), description);
        sticker.setSize(size);
        return sticker;
    }

    private static String cleanName(String name) {
        final String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("the pack needs a name");
        }
        return trimmed.substring(0, Math.min(trimmed.length(), StickerPackValidator.CHAR_COUNT_MAX));
    }

    private static String stickerFileName(String emoteId) {
        return emoteId + ".webp";
    }

    private static int indexOfSticker(StickerPack pack, String fileName) {
        for (int i = 0; i < pack.getStickers().size(); i++) {
            if (pack.getStickers().get(i).imageFileName.equals(fileName)) {
                return i;
            }
        }
        return -1;
    }

    private File fileOf(String identifier, String fileName) {
        return new File(new File(folder, identifier), fileName);
    }

    private static void write(File file, byte[] data) throws IOException {
        final File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create " + parent);
        }
        final AtomicFile atomicFile = new AtomicFile(file);
        final FileOutputStream out = atomicFile.startWrite();
        try {
            out.write(data);
        } catch (IOException e) {
            atomicFile.failWrite(out);
            throw e;
        }
        atomicFile.finishWrite(out);
    }

    private static void deleteFile(File file) {
        if (file.exists() && !file.delete()) {
            Log.w(TAG, "cannot delete " + file);
        }
    }

    private List<StickerPack> load() {
        if (packs == null) {
            try {
                packs = parse(new String(listFile.readFully(), StandardCharsets.UTF_8));
            } catch (FileNotFoundException e) {
                packs = new ArrayList<>();
            } catch (IOException | JSONException e) {
                Log.e(TAG, "cannot read the user's packs", e);
                // Keep the unreadable list aside instead of overwriting it with the next change.
                final File list = listFile.getBaseFile();
                if (!list.renameTo(new File(folder, list.getName() + ".unreadable"))) {
                    Log.w(TAG, "cannot keep a copy of the unreadable list");
                }
                packs = new ArrayList<>();
            }
        }
        return packs;
    }

    private void save(List<StickerPack> changed) throws IOException {
        try {
            write(listFile.getBaseFile(), toJson(changed).getBytes(StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        packs = changed;
    }

    private static String toJson(List<StickerPack> packs) throws JSONException {
        final JSONArray list = new JSONArray();
        for (StickerPack pack : packs) {
            final JSONArray stickers = new JSONArray();
            for (Sticker sticker : pack.getStickers()) {
                stickers.put(new JSONObject().put("file", sticker.imageFileName).put("name", sticker.accessibilityText).put("size", sticker.size));
            }
            list.put(new JSONObject().put("identifier", pack.identifier).put("name", pack.name)
                    .put("version", Integer.parseInt(pack.imageDataVersion)).put("stickers", stickers));
        }
        return new JSONObject().put("packs", list).toString();
    }

    private List<StickerPack> parse(String json) throws JSONException {
        final JSONArray list = new JSONObject(json).getJSONArray("packs");
        final List<StickerPack> result = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            final JSONObject pack = list.getJSONObject(i);
            final JSONArray stickerList = pack.getJSONArray("stickers");
            final List<Sticker> stickers = new ArrayList<>();
            for (int j = 0; j < stickerList.length(); j++) {
                final JSONObject sticker = stickerList.getJSONObject(j);
                stickers.add(newSticker(sticker.getString("file"), sticker.getString("name"), sticker.getLong("size")));
            }
            result.add(newPack(pack.getString("identifier"), pack.getString("name"), pack.getInt("version"), stickers));
        }
        return result;
    }
}
