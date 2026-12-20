package com.example.samplestickerapp;

import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Puts still WebP images together into one animated WebP. Android can only encode stills, and an
 * animated WebP is just a container around them, so no native encoder is needed.
 * Format: https://developers.google.com/speed/webp/docs/riff_container
 */
final class AnimatedWebpWriter {
    /** Space a frame takes besides its image data: ANMF chunk header and frame header. */
    private static final int FRAME_OVERHEAD = 8 + 16;
    /** RIFF header, VP8X and ANIM chunks. */
    static final int FILE_OVERHEAD = 12 + 18 + 14;

    private static final int VP8X_ANIMATION = 0x02;
    private static final int VP8X_ALPHA = 0x10;
    private static final int FRAME_NO_BLEND = 0x02;
    private static final int FRAME_DISPOSE_TO_BACKGROUND = 0x01;

    private AnimatedWebpWriter() {
    }

    /** Where a frame goes on the canvas and its image chunks, as returned by {@link #imageChunks}. */
    static final class Frame {
        final int x;
        final int y;
        final int width;
        final int height;
        final byte[] chunks;

        /** x and y must be even: the format stores them halved. */
        Frame(int x, int y, int width, int height, @NonNull byte[] chunks) {
            if (x % 2 != 0 || y % 2 != 0) {
                throw new IllegalArgumentException("frame offset must be even: " + x + "," + y);
            }
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.chunks = chunks;
        }

        int size() {
            return FRAME_OVERHEAD + chunks.length;
        }
    }

    /** Every frame replaces the one before it, so frames can be left out freely. */
    @NonNull
    static byte[] write(int canvasWidth, int canvasHeight, @NonNull List<Frame> frames, @NonNull List<Integer> durationsMs) {
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeTag(body, "WEBP");
        writeTag(body, "VP8X");
        writeInt(body, 10, 4);
        writeInt(body, VP8X_ANIMATION | VP8X_ALPHA, 4);
        writeInt(body, canvasWidth - 1, 3);
        writeInt(body, canvasHeight - 1, 3);
        writeTag(body, "ANIM");
        writeInt(body, 6, 4);
        writeInt(body, 0, 4); // transparent background
        writeInt(body, 0, 2); // loop forever
        for (int i = 0; i < frames.size(); i++) {
            final Frame frame = frames.get(i);
            writeTag(body, "ANMF");
            writeInt(body, 16 + frame.chunks.length, 4);
            writeInt(body, frame.x / 2, 3);
            writeInt(body, frame.y / 2, 3);
            writeInt(body, frame.width - 1, 3);
            writeInt(body, frame.height - 1, 3);
            writeInt(body, durationsMs.get(i), 3);
            body.write(FRAME_NO_BLEND | FRAME_DISPOSE_TO_BACKGROUND);
            body.write(frame.chunks, 0, frame.chunks.length);
        }
        final ByteArrayOutputStream file = new ByteArrayOutputStream(body.size() + 8);
        writeTag(file, "RIFF");
        writeInt(file, body.size(), 4);
        file.write(body.toByteArray(), 0, body.size());
        return file.toByteArray();
    }

    /** The chunks of a still WebP that hold the picture (transparency and color), padding included. */
    @NonNull
    static byte[] imageChunks(@NonNull byte[] webp) {
        if (webp.length < 12 || !"RIFF".equals(tagAt(webp, 0)) || !"WEBP".equals(tagAt(webp, 8))) {
            throw new IllegalArgumentException("not a WebP file");
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream(webp.length);
        boolean hasImage = false;
        int position = 12;
        while (position + 8 <= webp.length) {
            final String tag = tagAt(webp, position);
            final int size = (webp[position + 4] & 0xff) | (webp[position + 5] & 0xff) << 8
                    | (webp[position + 6] & 0xff) << 16 | (webp[position + 7] & 0xff) << 24;
            if (size < 0 || size > webp.length - position - 8) {
                throw new IllegalArgumentException("truncated WebP file");
            }
            final boolean image = "VP8 ".equals(tag) || "VP8L".equals(tag);
            if (image || "ALPH".equals(tag)) {
                out.write(webp, position, 8 + size);
                if (size % 2 != 0) {
                    out.write(0);
                }
                hasImage |= image;
            }
            position += 8 + size + size % 2;
        }
        if (!hasImage) {
            throw new IllegalArgumentException("no image in the WebP file");
        }
        return out.toByteArray();
    }

    private static String tagAt(byte[] data, int position) {
        return new String(data, position, 4, StandardCharsets.US_ASCII);
    }

    private static void writeTag(ByteArrayOutputStream out, String tag) {
        out.write(tag.getBytes(StandardCharsets.US_ASCII), 0, 4);
    }

    private static void writeInt(ByteArrayOutputStream out, int value, int bytes) {
        for (int i = 0; i < bytes; i++) {
            out.write(value >> (8 * i));
        }
    }
}
