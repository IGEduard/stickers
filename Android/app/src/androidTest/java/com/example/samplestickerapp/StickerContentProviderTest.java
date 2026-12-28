package com.example.samplestickerapp;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Before;
import org.junit.Test;

/** Other apps may only read the stickers, and only with WhatsApp's permission. Does not need a network. */
public class StickerContentProviderTest {
    private ContentResolver resolver;

    @Before
    public void getResolver() {
        resolver = InstrumentationRegistry.getInstrumentation().getTargetContext().getContentResolver();
    }

    /** The system does not ask for the read permission when a file is opened for writing, so the provider has to refuse. */
    @Test
    public void stickersCanOnlyBeOpenedForReading() throws Exception {
        final Uri sticker = firstBundledSticker();
        try (AssetFileDescriptor file = resolver.openAssetFileDescriptor(sticker, "r")) {
            assertNotNull(file);
            assertTrue(file.getLength() > 0);
        }
        for (String mode : new String[]{"w", "rw"}) {
            try (AssetFileDescriptor file = resolver.openAssetFileDescriptor(sticker, mode)) {
                fail("opened a sticker with mode " + mode + ": " + file);
            } catch (SecurityException expected) {
                // The provider is read-only.
            }
        }
    }

    private Uri firstBundledSticker() {
        final String identifier;
        try (Cursor packs = resolver.query(StickerContentProvider.AUTHORITY_URI, null, null, null, null)) {
            assertNotNull(packs);
            assertTrue(packs.moveToFirst());
            identifier = packs.getString(packs.getColumnIndexOrThrow(StickerContentProvider.STICKER_PACK_IDENTIFIER_IN_QUERY));
        }
        // The bundled packs are listed before the ones made by the user.
        assertFalse(UserPackStore.isUserPack(identifier));
        final Uri stickers = new Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(BuildConfig.CONTENT_PROVIDER_AUTHORITY)
                .appendPath(StickerContentProvider.STICKERS).appendPath(identifier).build();
        try (Cursor files = resolver.query(stickers, null, null, null, null)) {
            assertNotNull(files);
            assertTrue(files.moveToFirst());
            return StickerPackLoader.getStickerAssetUri(identifier, files.getString(files.getColumnIndexOrThrow(StickerContentProvider.STICKER_FILE_NAME_IN_QUERY)));
        }
    }
}
