package com.example.samplestickerapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import androidx.test.platform.app.InstrumentationRegistry;

import com.facebook.animated.webp.WebPImage;
import com.facebook.imagepipeline.common.ImageDecodeOptions;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Packs made by the user must pass the same checks as the bundled ones. Does not need a network. */
public class UserPackTest {
    private Context context;
    private UserPackStore store;
    private String identifier;

    @Before
    public void createPack() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        store = UserPackStore.get(context);
        identifier = store.create(" Test ").identifier;
    }

    @After
    public void deletePack() throws Exception {
        if (store.getPack(identifier) != null) {
            store.delete(identifier);
        }
    }

    @Test
    public void stillAndAnimatedEmotesMakeAValidPack() throws Exception {
        assertTrue(store.addSticker(identifier, new SevenTvApi.Emote("still", "Still"), StickerConverter.convert(emote(96, 32, 1, 0, false))));
        assertTrue(store.addSticker(identifier, new SevenTvApi.Emote("moving", "Moving"), StickerConverter.convert(emote(32, 128, 12, 50, false))));
        assertFalse(isListedForWhatsApp());
        assertTrue(store.addSticker(identifier, new SevenTvApi.Emote("long", "Long"), StickerConverter.convert(emote(128, 128, 150, 100, true))));
        assertTrue(isListedForWhatsApp());

        final StickerPack pack = store.getPack(identifier);
        assertNotNull(pack);
        assertEquals("Test", pack.name);
        StickerPackValidator.verifyStickerPackValidity(context, pack);
    }

    @Test
    public void speedIsKeptWhenFramesAreDropped() throws Exception {
        final WebPImage sticker = WebPImage.createFromByteArray(StickerConverter.convert(emote(64, 64, 40, 20, false)), ImageDecodeOptions.defaults());
        assertEquals(20, sticker.getFrameCount());
        assertEquals(800, sticker.getDuration());
    }

    @Test
    public void changesGiveWhatsAppANewVersion() throws Exception {
        final byte[] sticker = StickerConverter.convert(emote(64, 64, 1, 0, false));
        assertTrue(store.addSticker(identifier, new SevenTvApi.Emote("a", "A"), sticker));
        assertFalse(store.addSticker(identifier, new SevenTvApi.Emote("a", "A"), sticker));
        assertTrue(store.addSticker(identifier, new SevenTvApi.Emote("b", "B"), sticker));
        final String before = store.getPack(identifier).imageDataVersion;
        store.removeSticker(identifier, "a.webp");
        final StickerPack after = store.getPack(identifier);
        assertTrue(Integer.parseInt(after.imageDataVersion) > Integer.parseInt(before));
        assertEquals(1, after.getStickers().size());
        assertNull(store.getFile(identifier, "a.webp"));
        assertNull(store.getFile(identifier, "../packs.json"));
        assertNotNull(store.getFile(identifier, UserPackStore.TRAY_FILE));
    }

    @Test
    public void packsStopAtThirtyStickers() throws Exception {
        final byte[] sticker = StickerConverter.convert(emote(64, 64, 1, 0, false));
        for (int i = 0; i < 30; i++) {
            assertTrue(store.addSticker(identifier, new SevenTvApi.Emote("e" + i, "E"), sticker));
        }
        assertFalse(store.addSticker(identifier, new SevenTvApi.Emote("e30", "E"), sticker));
    }

    private boolean isListedForWhatsApp() {
        try (android.database.Cursor cursor = context.getContentResolver().query(StickerContentProvider.AUTHORITY_URI, null, null, null, null)) {
            while (cursor.moveToNext()) {
                if (cursor.getString(0).equals(identifier)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A circle that moves; with noise, which compresses badly, frames have to be dropped to fit. */
    private static byte[] emote(int width, int height, int frameCount, int durationMs, boolean noise) {
        final Random random = new Random(1);
        final List<AnimatedWebpWriter.Frame> frames = new ArrayList<>();
        final List<Integer> durations = new ArrayList<>();
        byte[] still = null;
        for (int i = 0; i < frameCount; i++) {
            final Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Color.rgb(200, 40 + i, 60));
            final int radius = Math.min(width, height) / 3;
            new Canvas(bitmap).drawCircle(radius + (float) i * (width - 2 * radius) / frameCount, height / 2f, radius, paint);
            for (int y = 0; noise && y < height; y++) {
                for (int x = 0; x < width; x++) {
                    bitmap.setPixel(x, y, 0xff000000 | random.nextInt(0x1000000));
                }
            }
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.WEBP, 90, out);
            still = out.toByteArray();
            frames.add(new AnimatedWebpWriter.Frame(0, 0, width, height, AnimatedWebpWriter.imageChunks(still)));
            durations.add(durationMs);
        }
        return frameCount == 1 ? still : AnimatedWebpWriter.write(width, height, frames, durations);
    }
}
