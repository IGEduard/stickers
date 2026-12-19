package com.example.samplestickerapp;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.facebook.animated.webp.WebPFrame;
import com.facebook.animated.webp.WebPImage;
import com.facebook.imagepipeline.common.ImageDecodeOptions;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Plays an animated WebP sticker at the size it is shown. A pack shows over 20 of them at once, so
 * all decoding happens on a few background threads and the UI thread only draws a small bitmap.
 *
 * <p>Drawing a frame is what asks for the next one: a sticker that is scrolled away, recycled or
 * behind another screen stops decoding by itself. If the device cannot keep up, the animation slows
 * down instead of blocking the screen.
 */
final class AnimatedStickerDrawable extends Drawable {

    private static final String TAG = "AnimatedSticker";
    /** WhatsApp requires stickers to be exactly 512x512. */
    private static final int STICKER_SIZE = 512;
    private static final int DECODER_THREADS = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    private static final ExecutorService DECODERS = Executors.newFixedThreadPool(DECODER_THREADS, task -> new Thread(() -> {
        // Below the UI and render threads, but not THREAD_PRIORITY_BACKGROUND, which is restricted to the slowest cores.
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + 5 * Process.THREAD_PRIORITY_LESS_FAVORABLE);
        task.run();
    }, "sticker-decoder"));
    private static final Handler UI = new Handler(Looper.getMainLooper());

    /** Holds one decoded frame before it is drawn over the previous ones; shared by all the stickers. */
    private static final ThreadLocal<Bitmap> FRAME = new ThreadLocal<Bitmap>() {
        @Override
        protected Bitmap initialValue() {
            return Bitmap.createBitmap(STICKER_SIZE, STICKER_SIZE, Bitmap.Config.ARGB_8888);
        }
    };

    private final ContentResolver contentResolver;
    private final String identifier;
    private final String fileName;
    private final int size;
    @Nullable
    private final Drawable errorDrawable;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    // Used on the UI thread. A sticker has at most one decoding task, which starts and ends with a
    // hand-over between the threads, so nothing here needs a lock.
    private Bitmap shown;
    private long nextFrameAt;
    private boolean decoding;
    private boolean failed;

    // Used by the decoding task.
    private WebPImage image;
    private int frameNumber;
    private Bitmap full;
    private Canvas fullCanvas;
    private final Rect disposeRect = new Rect();
    // Three, because the render thread may still be reading the frame shown before the current one.
    private final Bitmap[] scaled = new Bitmap[3];
    private int scaledIndex;
    private final Paint clearPaint = new Paint();
    private final Paint scalePaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    AnimatedStickerDrawable(@NonNull ContentResolver contentResolver, @NonNull String identifier, @NonNull String fileName, int sizePx, @Nullable Drawable errorDrawable) {
        this.contentResolver = contentResolver;
        this.identifier = identifier;
        this.fileName = fileName;
        this.size = Math.min(sizePx, STICKER_SIZE);
        this.errorDrawable = errorDrawable;
        clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        if (failed) {
            if (errorDrawable != null) {
                errorDrawable.setBounds(getBounds());
                errorDrawable.draw(canvas);
            }
            return;
        }
        if (shown != null) {
            canvas.drawBitmap(shown, null, getBounds(), paint);
        }
        if (!decoding) {
            decoding = true;
            DECODERS.execute(this::decodeNextFrame);
        }
    }

    private void decodeNextFrame() {
        try {
            if (image == null) {
                open();
            }
            final Bitmap next = scaled[scaledIndex];
            scaledIndex = (scaledIndex + 1) % scaled.length;
            final int durationMs = renderFrame(next);
            UI.postAtTime(() -> show(next, durationMs), Math.max(SystemClock.uptimeMillis(), nextFrameAt));
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "cannot play " + identifier + "/" + fileName, e);
            UI.post(() -> {
                failed = true;
                invalidateSelf();
            });
        }
    }

    private void show(Bitmap frame, int durationMs) {
        shown = frame;
        nextFrameAt = SystemClock.uptimeMillis() + durationMs;
        decoding = false;
        invalidateSelf();
    }

    private void open() throws IOException {
        image = WebPImage.createFromByteArray(StickerPackLoader.fetchStickerAsset(identifier, fileName, contentResolver), ImageDecodeOptions.defaults());
        full = Bitmap.createBitmap(image.getWidth(), image.getHeight(), Bitmap.Config.ARGB_8888);
        fullCanvas = new Canvas(full);
        for (int i = 0; i < scaled.length; i++) {
            scaled[i] = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        }
    }

    /** Draws the next frame over the previous ones, at full size so partial frames line up, then scales it. */
    private int renderFrame(Bitmap target) {
        if (frameNumber == 0) {
            full.eraseColor(Color.TRANSPARENT);
        } else if (!disposeRect.isEmpty()) {
            fullCanvas.drawRect(disposeRect, clearPaint);
        }
        final WebPFrame frame = image.getFrame(frameNumber);
        final int durationMs;
        try {
            final int width = frame.getWidth();
            final int height = frame.getHeight();
            final Rect source = new Rect(0, 0, width, height);
            final Rect position = new Rect(source);
            position.offset(frame.getXOffset(), frame.getYOffset());
            final Bitmap decoded = FRAME.get();
            frame.renderFrame(width, height, decoded);
            if (!frame.isBlendWithPreviousFrame()) {
                fullCanvas.drawRect(position, clearPaint);
            }
            fullCanvas.drawBitmap(decoded, source, position, null);
            if (frame.shouldDisposeToBackgroundColor()) {
                disposeRect.set(position);
            } else {
                disposeRect.setEmpty();
            }
            durationMs = frame.getDurationMs();
        } finally {
            frame.dispose();
        }
        frameNumber = (frameNumber + 1) % image.getFrameCount();

        target.eraseColor(Color.TRANSPARENT);
        new Canvas(target).drawBitmap(full, null, new Rect(0, 0, size, size), scalePaint);
        return durationMs;
    }

    @Override
    public int getIntrinsicWidth() {
        return size;
    }

    @Override
    public int getIntrinsicHeight() {
        return size;
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
