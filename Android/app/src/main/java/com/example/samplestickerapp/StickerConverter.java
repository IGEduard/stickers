package com.example.samplestickerapp;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;

import androidx.annotation.NonNull;

import com.facebook.animated.webp.WebPFrame;
import com.facebook.animated.webp.WebPImage;
import com.facebook.imagepipeline.common.ImageDecodeOptions;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Turns a 7TV emote (a small WebP of any shape, still or animated) into a sticker WhatsApp accepts:
 * 512x512, under 500 KB, at most 10 seconds. Does on the phone what tools/7tv_pack.py does for the
 * bundled packs.
 *
 * <p>The result always has at least two frames. WhatsApp does not allow still and animated stickers
 * in the same pack, so a still emote becomes an animation in which nothing moves.
 */
final class StickerConverter {
    private static final int STICKER_SIZE = 512;
    private static final int MARGIN = 16;
    private static final int MAX_BYTES = 500 * 1024;
    private static final int TRAY_SIZE = 96;
    private static final int MAX_DURATION_MS = 10_000;
    private static final int MIN_FRAME_MS = 8;
    private static final int DEFAULT_FRAME_MS = 100;
    private static final int STILL_FRAME_MS = 1000;
    /** Animations faster than ~33 fps keep every second frame; they still play at 16 fps or more. */
    private static final int FAST_FRAME_MS = 30;
    /** More frames than this rarely fit in 500 KB, and they would take a lot of memory. */
    private static final int MAX_FRAMES = 100;
    private static final int STILL_QUALITY = 75;
    /** Tried in this order before dropping frames. */
    private static final int[] QUALITIES = {50, 35};
    private static final int ENCODER_THREADS = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));

    private StickerConverter() {
    }

    @NonNull
    static byte[] convert(@NonNull byte[] emoteWebp) throws IOException {
        final Animation source = decode(emoteWebp);
        final Rect visible = visibleArea(source.frames);
        if (source.frames.size() == 1) {
            final AnimatedWebpWriter.Frame frame = encodeFrame(source.frames.get(0), visible, STILL_QUALITY);
            final List<AnimatedWebpWriter.Frame> frames = Arrays.asList(frame, frame);
            if (size(frames, 1) > MAX_BYTES) {
                throw tooBig();
            }
            return AnimatedWebpWriter.write(STICKER_SIZE, STICKER_SIZE, frames, Arrays.asList(STILL_FRAME_MS, STILL_FRAME_MS));
        }
        final List<List<AnimatedWebpWriter.Frame>> encoded = new ArrayList<>();
        for (int quality : QUALITIES) {
            final List<AnimatedWebpWriter.Frame> frames = encodeFrames(source.frames, visible, quality);
            if (size(frames, 1) <= MAX_BYTES) {
                return AnimatedWebpWriter.write(STICKER_SIZE, STICKER_SIZE, frames, source.durations);
            }
            encoded.add(frames);
        }
        // Too big even at the lowest quality: keep every 2nd frame, then every 3rd... Frames don't
        // depend on each other, so nothing has to be encoded again.
        for (int step = 2; step < source.frames.size(); step++) {
            for (List<AnimatedWebpWriter.Frame> frames : encoded) {
                if (size(frames, step) <= MAX_BYTES) {
                    return AnimatedWebpWriter.write(STICKER_SIZE, STICKER_SIZE, everyNth(frames, step), mergeDurations(source.durations, step));
                }
            }
        }
        throw tooBig();
    }

    /** The small PNG that stands for the pack in WhatsApp: the first frame of a sticker. */
    @NonNull
    static byte[] createTrayImage(@NonNull byte[] stickerWebp) throws IOException {
        final WebPImage image = open(stickerWebp);
        final Bitmap full = Bitmap.createBitmap(image.getWidth(), image.getHeight(), Bitmap.Config.ARGB_8888);
        drawFrame(image, 0, new Canvas(full), new Rect());
        // 96x96 is 36 KB of raw pixels, so the PNG always stays under WhatsApp's 50 KB.
        return compress(Bitmap.createScaledBitmap(full, TRAY_SIZE, TRAY_SIZE, true), Bitmap.CompressFormat.PNG, 100);
    }

    private static final class Animation {
        final List<Bitmap> frames = new ArrayList<>();
        final List<Integer> durations = new ArrayList<>();
    }

    private static IOException tooBig() {
        return new IOException("the emote does not fit in " + MAX_BYTES + " bytes");
    }

    private static WebPImage open(byte[] webp) throws IOException {
        try {
            return WebPImage.createFromByteArray(webp, ImageDecodeOptions.defaults());
        } catch (IllegalArgumentException e) {
            throw new IOException("not a valid WebP image", e);
        }
    }

    /** Full pictures, without the frames that are going to be dropped anyway. */
    private static Animation decode(byte[] webp) throws IOException {
        final WebPImage image = open(webp);
        final int[] durations = image.getFrameDurations();
        int count = 0;
        int total = 0;
        for (; count < image.getFrameCount(); count++) {
            final int duration = durations[count] <= 0 ? DEFAULT_FRAME_MS : Math.max(durations[count], MIN_FRAME_MS);
            if (count > 0 && total + duration > MAX_DURATION_MS) {
                break;
            }
            durations[count] = Math.min(duration, MAX_DURATION_MS / 2);
            total += durations[count];
        }
        final int step = Math.max(isFast(durations, count) ? 2 : 1, (count + MAX_FRAMES - 1) / MAX_FRAMES);

        final Animation result = new Animation();
        final Bitmap full = Bitmap.createBitmap(image.getWidth(), image.getHeight(), Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(full);
        final Rect dispose = new Rect();
        for (int i = 0; i < count; i++) {
            drawFrame(image, i, canvas, dispose);
            if (i % step == 0) {
                result.frames.add(full.copy(Bitmap.Config.ARGB_8888, false));
            }
        }
        final List<Integer> kept = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            kept.add(durations[i]);
        }
        result.durations.addAll(mergeDurations(kept, step));
        return result;
    }

    private static boolean isFast(int[] durations, int count) {
        if (count < 4) {
            return false;
        }
        final int[] sorted = Arrays.copyOf(durations, count);
        Arrays.sort(sorted);
        return sorted[count / 2] <= FAST_FRAME_MS;
    }

    /** Draws a frame over the previous ones. dispose carries the area to clear from one frame to the next. */
    private static void drawFrame(WebPImage image, int index, Canvas canvas, Rect dispose) {
        final Paint clear = new Paint();
        clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        if (!dispose.isEmpty()) {
            canvas.drawRect(dispose, clear);
            dispose.setEmpty();
        }
        final WebPFrame frame = image.getFrame(index);
        try {
            final int width = frame.getWidth();
            final int height = frame.getHeight();
            final Bitmap decoded = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            frame.renderFrame(width, height, decoded);
            final Rect position = new Rect(0, 0, width, height);
            position.offset(frame.getXOffset(), frame.getYOffset());
            if (!frame.isBlendWithPreviousFrame()) {
                canvas.drawRect(position, clear);
            }
            canvas.drawBitmap(decoded, null, position, null);
            if (frame.shouldDisposeToBackgroundColor()) {
                dispose.set(position);
            }
        } finally {
            frame.dispose();
        }
    }

    /** The part of the picture that is not transparent in at least one frame. */
    private static Rect visibleArea(List<Bitmap> frames) {
        final int width = frames.get(0).getWidth();
        final int height = frames.get(0).getHeight();
        final int[] pixels = new int[width * height];
        final Rect area = new Rect();
        for (Bitmap frame : frames) {
            frame.getPixels(pixels, 0, width, 0, 0, width, height);
            area.union(visibleArea(pixels, width, height));
        }
        return area.isEmpty() ? new Rect(0, 0, width, height) : area;
    }

    private static Rect visibleArea(int[] pixels, int width, int height) {
        int left = width;
        int top = height;
        int right = 0;
        int bottom = 0;
        for (int y = 0, i = 0; y < height; y++) {
            for (int x = 0; x < width; x++, i++) {
                if (pixels[i] >>> 24 != 0) {
                    left = Math.min(left, x);
                    right = Math.max(right, x + 1);
                    top = Math.min(top, y);
                    bottom = y + 1;
                }
            }
        }
        return right == 0 ? new Rect() : new Rect(left, top, right, bottom);
    }

    private static List<AnimatedWebpWriter.Frame> encodeFrames(List<Bitmap> frames, Rect visible, int quality) throws IOException {
        final ExecutorService encoders = Executors.newFixedThreadPool(ENCODER_THREADS);
        try {
            final List<Future<AnimatedWebpWriter.Frame>> tasks = new ArrayList<>();
            for (Bitmap frame : frames) {
                tasks.add(encoders.submit(() -> encodeFrame(frame, visible, quality)));
            }
            final List<AnimatedWebpWriter.Frame> encoded = new ArrayList<>();
            for (Future<AnimatedWebpWriter.Frame> task : tasks) {
                encoded.add(task.get());
            }
            return encoded;
        } catch (ExecutionException e) {
            throw new IOException("cannot encode the sticker", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } finally {
            encoders.shutdownNow();
        }
    }

    /** Scales the visible area to fit the sticker, centered, and encodes only the part that is not empty. */
    private static AnimatedWebpWriter.Frame encodeFrame(Bitmap source, Rect visible, int quality) throws IOException {
        final int inner = STICKER_SIZE - 2 * MARGIN;
        final float scale = Math.min((float) inner / visible.width(), (float) inner / visible.height());
        final int width = Math.max(1, Math.round(visible.width() * scale));
        final int height = Math.max(1, Math.round(visible.height() * scale));
        final int[] cropped = new int[visible.width() * visible.height()];
        source.getPixels(cropped, 0, visible.width(), visible.left, visible.top, visible.width(), visible.height());
        final int[] scaled = ImageScaler.scale(cropped, visible.width(), visible.height(), width, height);

        final int offsetX = (STICKER_SIZE - width) / 2;
        final int offsetY = (STICKER_SIZE - height) / 2;
        final Rect used = visibleArea(scaled, width, height);
        if (used.isEmpty()) {
            used.set(0, 0, 1, 1);
        }
        // Grow to the left and top where needed, so the position on the canvas is even.
        final int left = (offsetX + used.left) & ~1;
        final int top = (offsetY + used.top) & ~1;
        final int frameWidth = offsetX + used.right - left;
        final int frameHeight = offsetY + used.bottom - top;
        final Bitmap bitmap = Bitmap.createBitmap(frameWidth, frameHeight, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(scaled, used.top * width + used.left, width,
                offsetX + used.left - left, offsetY + used.top - top, used.width(), used.height());
        final byte[] webp = compress(bitmap, webpFormat(), quality);
        bitmap.recycle();
        return new AnimatedWebpWriter.Frame(left, top, frameWidth, frameHeight, AnimatedWebpWriter.imageChunks(webp));
    }

    @SuppressWarnings("deprecation") // WEBP_LOSSY needs API 30; WEBP is the same thing below quality 100.
    private static Bitmap.CompressFormat webpFormat() {
        return Bitmap.CompressFormat.WEBP;
    }

    private static byte[] compress(Bitmap bitmap, Bitmap.CompressFormat format, int quality) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!bitmap.compress(format, quality, out)) {
            throw new IOException("cannot encode the image");
        }
        return out.toByteArray();
    }

    private static int size(List<AnimatedWebpWriter.Frame> frames, int step) {
        int size = AnimatedWebpWriter.FILE_OVERHEAD;
        for (int i = 0; i < frames.size(); i += step) {
            size += frames.get(i).size();
        }
        return size;
    }

    private static List<AnimatedWebpWriter.Frame> everyNth(List<AnimatedWebpWriter.Frame> frames, int step) {
        final List<AnimatedWebpWriter.Frame> kept = new ArrayList<>();
        for (int i = 0; i < frames.size(); i += step) {
            kept.add(frames.get(i));
        }
        return kept;
    }

    /** The time of a dropped frame goes to the one kept before it, so the speed does not change. */
    private static List<Integer> mergeDurations(List<Integer> durations, int step) {
        final List<Integer> merged = new ArrayList<>();
        for (int i = 0; i < durations.size(); i++) {
            if (i % step == 0) {
                merged.add(durations.get(i));
            } else {
                final int last = merged.size() - 1;
                merged.set(last, merged.get(last) + durations.get(i));
            }
        }
        return merged;
    }
}
