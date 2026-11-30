/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.assets;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Movie;
import android.graphics.Paint;
import android.net.Uri;
import android.util.Base64;

import androidx.preference.PreferenceManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import com.nothing.thirdparty.constants.Constants;

/** Reads and writes Glyph Composer (.ogg) and GIF matrix animations. */
public final class GlyphComposerFile {
    private static final Pattern LINE_SPLIT = Pattern.compile("\\r?\\n");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[,;\\s]+");
    private static final int MAX_FRAMES = 7200;
    private static final int GIF_SAMPLE_SIZE = 100;
    private static final int DEFAULT_COMPOSER_FRAME_DELAY_US = 16667;
    private static final int MIN_FRAME_DELAY_US = 1000;
    private static final int DEFAULT_GIF_FRAME_DELAY_MS = 100;

    // Namespace bitmask: 1 = CALL, 2 = NOTIFICATION, 3 = BOTH
    private static final int NS_CALL = 1;
    private static final int NS_NOTIFICATION = 2;

    private GlyphComposerFile() {}

    /** Type of animation: CALL (per-SIM) or NOTIFICATION (global). */
    public enum AnimType {
        CALL,
        NOTIFICATION
    }

    /** An imported animation that can be selected independently of other imports. */
    public static final class ImportedAnimation {
        public final String style;
        public final String name;
        public final File file;

        ImportedAnimation(String style, String name, File file) {
            this.style = style;
            this.name = name;
            this.file = file;
        }
    }

    /** A decoded animation with each frame's display duration in microseconds. */
    public static final class MatrixAnimation {
        public final int[][] frames;
        public final int[] frameDelaysUs;

        MatrixAnimation(int[][] frames, int[] frameDelaysUs) {
            this.frames = frames;
            this.frameDelaysUs = frameDelaysUs;
        }

        public int frameCount() {
            return frames.length;
        }

        public int frameDelayUs(int index) {
            return frameDelaysUs[index];
        }
    }

    private static final class DecodedAnimation {
        final List<short[]> frames;
        final int[] frameDelaysUs;

        DecodedAnimation(List<short[]> frames, int[] frameDelaysUs) {
            this.frames = frames;
            this.frameDelaysUs = frameDelaysUs;
        }
    }

    public static boolean isComposerStyle(String style) {
        return style != null && style.startsWith(Constants.ANIM_STYLE_COMPOSER_PREFIX);
    }

    public static String styleFor(File file) {
        return Constants.ANIM_STYLE_COMPOSER_PREFIX + file.getName();
    }

    public static File animationFile(Context context, String style) {
        if (!isComposerStyle(style)) return null;
        File directory = animationDirectory(context);
        String name = style.substring(Constants.ANIM_STYLE_COMPOSER_PREFIX.length());
        if (name.isEmpty()) return null;
        File file = new File(directory, name);
        return isInside(directory, file) ? file : null;
    }

    /** Lists every composer animation imported for a namespace. */
    public static List<ImportedAnimation> listAnimations(Context context, AnimType type) {
        List<ImportedAnimation> animations = new ArrayList<>();
        File directory = animationDirectory(context);
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        File[] files = directory.listFiles();
        if (files != null) {
            Arrays.sort(files, (first, second) -> {
                int byTime = Long.compare(first.lastModified(), second.lastModified());
                return byTime != 0 ? byTime : first.getName().compareTo(second.getName());
            });
            int nsBit = (type == AnimType.CALL) ? NS_CALL : NS_NOTIFICATION;
            for (File file : files) {
                String fileName = file.getName();
                if (!file.isFile() || !fileName.endsWith(Constants.ANIMATION_FILE_EXT)) {
                    continue;
                }
                // Check if this animation belongs to the requested namespace
                int ns = prefs.getInt(Constants.ANIMATION_NAMESPACE_PREFIX + fileName, 0);
                if ((ns & nsBit) == 0) continue;

                String stored = prefs.getString(Constants.ANIMATION_NAME_PREFIX + fileName, null);
                animations.add(new ImportedAnimation(
                        Constants.ANIM_STYLE_COMPOSER_PREFIX + fileName,
                        displayName(stored, file), file));
            }
        }
        return animations;
    }

    /**
     * Reads a previously imported animation, or returns null if absent/invalid.
     * Files store the frame count, then a microsecond delay and 625 brightness
     * values per frame.
     */
    public static MatrixAnimation readMatrixAnimation(Context context, String style, int maxFrames) {
        File file = animationFile(context, style);
        if (file == null || !file.isFile()) return null;
        try (DataInputStream input = new DataInputStream(
                new BufferedInputStream(new FileInputStream(file), 16384))) {
            int count = Math.min(maxFrames, input.readInt());
            if (count <= 0) return null;
            int[][] frames = new int[count][Constants.CELLS];
            int[] delaysUs = new int[count];
            for (int f = 0; f < count; f++) {
                delaysUs[f] = Math.max(MIN_FRAME_DELAY_US, input.readInt());
                int[] row = frames[f];
                for (int p = 0; p < Constants.CELLS; p++) {
                    row[p] = input.readUnsignedShort();
                }
            }
            return new MatrixAnimation(frames, delaysUs);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Imports an .ogg or animated GIF file. If a file with the same display name
     * already exists, it is replaced. The animation is added to both CALL and NOTIFICATION namespaces.
     */
    public static File writeMatrixAnimation(Context context, Uri uri)
            throws Exception {
        return writeMatrixAnimation(context, uri, null);
    }

    /**
     * Imports an .ogg or animated GIF file with a specific display name.
     * If a file with the same display name already exists, it is replaced.
     * The animation is added to both CALL and NOTIFICATION namespaces.
     */
    public static File writeMatrixAnimation(Context context, Uri uri,
            String desiredName)
            throws Exception {
        byte[] content;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IllegalArgumentException("Empty document");
            content = readAll(input);
        }
        DecodedAnimation animation = isGif(content) ? parseGif(content) : parseOgg(content);
        if (animation.frames.isEmpty()) throw new IllegalArgumentException("No animation frames");

        File directory = animationDirectory(context);
        if (!directory.exists() && !directory.mkdirs()) throw new IllegalStateException("Cannot create storage");
        File output = newAnimationFile(context, directory, desiredName);
        try (DataOutputStream data = new DataOutputStream(
                new BufferedOutputStream(new FileOutputStream(output), 16384))) {
            data.writeInt(animation.frames.size());
            for (int i = 0; i < animation.frames.size(); i++) {
                data.writeInt(animation.frameDelaysUs[i]);
                for (short pixel : animation.frames.get(i)) data.writeShort(pixel);
            }
        }
        // Add to both namespaces by default
        String fileName = output.getName();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        prefs.edit()
                .putInt(Constants.ANIMATION_NAMESPACE_PREFIX + fileName, NS_CALL | NS_NOTIFICATION)
                .putString(Constants.ANIMATION_NAME_PREFIX + fileName, desiredName)
                .apply();
        return output;
    }

    /** Removes animation from a namespace. If no namespaces remain, deletes the file. */
    public static String deleteAnimation(Context context, String style, AnimType type) {
        File file = animationFile(context, style);
        if (file != null && file.isFile()) {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            String fileName = file.getName();
            int ns = prefs.getInt(Constants.ANIMATION_NAMESPACE_PREFIX + fileName, 0);
            int nsBit = (type == AnimType.CALL) ? NS_CALL : NS_NOTIFICATION;
            ns &= ~nsBit; // Remove this namespace
            String name = prefs.getString(Constants.ANIMATION_NAME_PREFIX + fileName, null);

            if (ns == 0) {
                // No namespaces left, delete the file
                file.delete();
                prefs.edit()
                        .remove(Constants.ANIMATION_NAMESPACE_PREFIX + fileName)
                        .remove(Constants.ANIMATION_NAME_PREFIX + fileName)
                        .apply();
            } else {
                // Update namespace bitmask
                prefs.edit()
                        .putInt(Constants.ANIMATION_NAMESPACE_PREFIX + fileName, ns)
                        .apply();
            }
            return name != null && !name.trim().isEmpty() ? name : fileName;
        }
        return null;
    }

    private static File animationDirectory(Context context) {
        return new File(context.getFilesDir(), Constants.DIR_ANIMATIONS);
    }

    /** Finds an existing file with the given display name. */
    private static File findExistingByName(Context context, File directory, String name) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        File[] files = directory.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile() && file.getName().endsWith(Constants.ANIMATION_FILE_EXT)) {
                    String storedName = prefs.getString(Constants.ANIMATION_NAME_PREFIX + file.getName(), null);
                    if (name.equals(storedName)) {
                        return file;
                    }
                }
            }
        }
        return null;
    }

    private static File newAnimationFile(Context context, File directory, String desiredName) {
        File existing = findExistingByName(context, directory, desiredName);
        if (existing != null) {
            return existing; // Replace existing
        }
        long stamp = System.currentTimeMillis();
        while (true) {
            File file = new File(directory,
                    Constants.ANIMATION_FILE_PREFIX + stamp + Constants.ANIMATION_FILE_EXT);
            if (!file.exists()) return file;
            stamp++;
        }
    }

    private static String displayName(String stored, File file) {
        return stored != null && !stored.trim().isEmpty() ? stored : file.getName();
    }

    private static boolean isInside(File directory, File file) {
        try {
            String directoryPath = directory.getCanonicalPath();
            return file.getCanonicalPath().startsWith(directoryPath + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    private static DecodedAnimation parseOgg(byte[] ogg) throws Exception {
        CommentPacket comment = findCommentPacket(ogg);
        if (comment == null) throw new IllegalArgumentException("No Glyph Composer comments in OGG");
        byte[] packet = comment.packet;
        int position = comment.headerLength;
        int vendorLength = readIntLe(packet, position);
        if (vendorLength < 0 || position + 4L + vendorLength + 4 > packet.length) {
            throw new IllegalArgumentException("Invalid OGG comment packet");
        }
        position += 4 + vendorLength;
        int commentCount = readIntLe(packet, position);
        position += 4;
        if (commentCount < 0 || commentCount > 10000) throw new IllegalArgumentException("Invalid OGG comment count");
        String author = null;
        int columns = 0;
        for (int i = 0; i < commentCount && position + 4 <= packet.length; i++) {
            int length = readIntLe(packet, position);
            position += 4;
            if (length < 0 || position + length > packet.length) break;
            String field = new String(packet, position, length, StandardCharsets.UTF_8);
            position += length;
            int equals = field.indexOf('=');
            if (equals <= 0) continue;
            String key = field.substring(0, equals).toUpperCase(Locale.ROOT);
            String value = field.substring(equals + 1);
            if ("AUTHOR".equals(key)) author = value;
            else if ("CUSTOM2".equals(key)) {
                String numeric = value.toLowerCase(Locale.ROOT).replace("cols", "").trim();
                try { columns = Integer.parseInt(numeric); } catch (NumberFormatException ignored) { }
            }
        }
        if (author == null || author.isEmpty()) {
            throw new IllegalArgumentException("No Glyph Composer animation data");
        }
        byte[] compressed;
        try {
            compressed = Base64.decode(author, Base64.DEFAULT);
        } catch (IllegalArgumentException invalidStandardBase64) {
            compressed = Base64.decode(author, Base64.URL_SAFE | Base64.NO_WRAP);
        }
        byte[] decoded;
        try {
            decoded = inflate(compressed, false);
        } catch (Exception zlibError) {
            try {
                decoded = inflate(compressed, true);
            } catch (Exception rawError) {
                rawError.addSuppressed(zlibError);
                throw rawError;
            }
        }
        List<short[]> frames = parseFrames(new String(decoded, StandardCharsets.UTF_8), columns);
        return new DecodedAnimation(frames,
                distributeFrameDelays(readOggDurationUs(ogg), frames.size()));
    }

    /** Reads the audio duration from the OGG stream so frame pacing follows it. */
    private static long readOggDurationUs(byte[] data) {
        int position = 0;
        int sampleRate = 0;
        int preSkip = 0;
        long streamSerial = -1;
        long lastGranule = -1;
        while (position + 27 <= data.length) {
            if (data[position] != 'O' || data[position + 1] != 'g'
                    || data[position + 2] != 'g' || data[position + 3] != 'S') {
                break;
            }
            long granule = readLongLe(data, position + 6);
            long serial = readIntLe(data, position + 14) & 0xffffffffL;
            int segmentCount = data[position + 26] & 0xff;
            int segmentTable = position + 27;
            int body = segmentTable + segmentCount;
            if (body > data.length) break;
            if (streamSerial == -1) streamSerial = serial;
            if (serial == streamSerial && granule >= 0) lastGranule = granule;

            if (sampleRate == 0 && segmentCount > 0) {
                int length = data[segmentTable] & 0xff;
                if (length >= 12 && body + length <= data.length) {
                    if (matchesAscii(data, body, "OpusHead")) {
                        sampleRate = 48000;
                        preSkip = (data[body + 10] & 0xff)
                                | ((data[body + 11] & 0xff) << 8);
                    } else if (length >= 16 && data[body] == 1
                            && matchesAscii(data, body + 1, "vorbis")) {
                        int rate = readIntLe(data, body + 12);
                        if (rate > 0) sampleRate = rate;
                    }
                }
            }

            int bodyLength = 0;
            for (int i = 0; i < segmentCount; i++) {
                bodyLength += data[segmentTable + i] & 0xff;
            }
            position = body + bodyLength;
        }
        if (sampleRate <= 0 || lastGranule <= 0) return 0;
        long samples = Math.max(0, lastGranule - preSkip);
        return samples * 1_000_000L / sampleRate;
    }

    private static long readLongLe(byte[] data, int at) {
        return (data[at] & 0xffL)
                | ((data[at + 1] & 0xffL) << 8)
                | ((data[at + 2] & 0xffL) << 16)
                | ((data[at + 3] & 0xffL) << 24)
                | ((data[at + 4] & 0xffL) << 32)
                | ((data[at + 5] & 0xffL) << 40)
                | ((data[at + 6] & 0xffL) << 48)
                | ((data[at + 7] & 0xffL) << 56);
    }

    private static boolean matchesAscii(byte[] data, int offset, String text) {
        if (offset < 0 || offset + text.length() > data.length) return false;
        for (int i = 0; i < text.length(); i++) {
            if ((data[offset + i] & 0xff) != text.charAt(i)) return false;
        }
        return true;
    }

    /** Spreads the source duration evenly over all frames. */
    private static int[] distributeFrameDelays(long durationUs, int frameCount) {
        int[] delays = new int[frameCount];
        if (frameCount == 0) return delays;
        long total = durationUs > 0
                ? durationUs : (long) DEFAULT_COMPOSER_FRAME_DELAY_US * frameCount;
        long base = total / frameCount;
        long extra = total % frameCount;
        for (int i = 0; i < frameCount; i++) {
            long delay = base + (i < extra ? 1 : 0);
            delays[i] = (int) Math.max(MIN_FRAME_DELAY_US,
                    Math.min(Integer.MAX_VALUE, delay));
        }
        return delays;
    }

    private static boolean isGif(byte[] content) {
        return content.length >= 6 && content[0] == 'G' && content[1] == 'I'
                && content[2] == 'F' && content[3] == '8'
                && (content[4] == '7' || content[4] == '9') && content[5] == 'a';
    }

    /**
     * Converts an animated GIF to matrix frames while keeping each source frame's
     * delay. Frames without a delay are treated as 100 ms, matching browsers.
     * Samples at high rate and deduplicates to match Movie's actual decoded frames.
     */
    @SuppressWarnings("deprecation")
    private static DecodedAnimation parseGif(byte[] content) {
        int[] delaysMs = patchGifFrameDelays(content);
        if (delaysMs.length == 0) throw new IllegalArgumentException("No GIF frames");
        Movie movie = Movie.decodeByteArray(content, 0, content.length);
        if (movie == null || movie.width() <= 0 || movie.height() <= 0) {
            throw new IllegalArgumentException("Invalid GIF");
        }
        int duration = movie.duration();
        if (duration <= 0) duration = 1000; // fallback
        // Sample at 240 Hz (4x typical max) to catch frame changes reliably
        int sampleRateHz = 240;
        int sampleCount = Math.min(MAX_FRAMES * 4, Math.max(1, duration * sampleRateHz / 1000));

        Bitmap bitmap = Bitmap.createBitmap(
                GIF_SAMPLE_SIZE, GIF_SAMPLE_SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        int[] pixels = new int[GIF_SAMPLE_SIZE * GIF_SAMPLE_SIZE];
        int[] prevPixels = new int[pixels.length];
        List<short[]> frames = new ArrayList<>();
        List<Integer> frameDelaysMs = new ArrayList<>();
        long elapsedMs = 0;
        int delayIndex = 0;
        boolean hasPrev = false;
        try {
            for (int sample = 0; sample < sampleCount && frames.size() < MAX_FRAMES; sample++) {
                int time = (int) Math.min(duration - 1, (long) sample * 1000 / sampleRateHz);
                movie.setTime(time);
                canvas.drawColor(Color.BLACK);
                int checkpoint = canvas.save();
                canvas.scale((float) GIF_SAMPLE_SIZE / movie.width(),
                        (float) GIF_SAMPLE_SIZE / movie.height());
                movie.draw(canvas, 0, 0, paint);
                canvas.restoreToCount(checkpoint);
                bitmap.getPixels(pixels, 0, GIF_SAMPLE_SIZE, 0, 0,
                        GIF_SAMPLE_SIZE, GIF_SAMPLE_SIZE);

                if (!hasPrev || !Arrays.equals(pixels, prevPixels)) {
                    if (!frames.isEmpty() && delayIndex < delaysMs.length) {
                        // Assign the delay of the frame that just ended
                        int prevDelay = Math.max(1, delaysMs[delayIndex]);
                        frameDelaysMs.add(prevDelay);
                        delayIndex++;
                    }
                    frames.add(pixelsToMatrix(pixels));
                    System.arraycopy(pixels, 0, prevPixels, 0, pixels.length);
                    hasPrev = true;
                }
            }
            // Add delay for the last frame
            if (!frames.isEmpty() && delayIndex < delaysMs.length) {
                frameDelaysMs.add(Math.max(1, delaysMs[delayIndex]));
            }
        } finally {
            bitmap.recycle();
        }
        if (frames.isEmpty()) throw new IllegalArgumentException("No GIF frames");

        // If we got fewer frames than delays, distribute remaining delays proportionally
        int frameCount = frames.size();
        int[] delaysUs = new int[frameCount];
        if (frameDelaysMs.size() == frameCount) {
            for (int i = 0; i < frameCount; i++) delaysUs[i] = frameDelaysMs.get(i) * 1000;
        } else if (frameDelaysMs.size() > frameCount) {
            // Combine extra delays into last frame
            long totalUs = 0;
            for (int d : frameDelaysMs) totalUs += d * 1000L;
            long each = totalUs / frameCount;
            long rem = totalUs % frameCount;
            for (int i = 0; i < frameCount; i++) {
                delaysUs[i] = (int) (each + (i < rem ? 1 : 0));
            }
        } else {
            // Fewer delays than frames - reuse last delay
            int lastDelay = frameDelaysMs.isEmpty() ? 100 : frameDelaysMs.get(frameDelaysMs.size() - 1);
            for (int i = 0; i < frameCount; i++) {
                int d = (i < frameDelaysMs.size()) ? frameDelaysMs.get(i) : lastDelay;
                delaysUs[i] = d * 1000;
            }
        }
        return new DecodedAnimation(frames, delaysUs);
    }

    /**
     * Reads the delay of every GIF image frame and replaces zero delays with a
     * usable default. GIF delays are stored in hundredths of a second.
     */
    private static int[] patchGifFrameDelays(byte[] gif) {
        List<Integer> delays = new ArrayList<>();
        if (gif.length < 13) return new int[0];
        int packed = gif[10] & 0xff;
        int position = 13;
        if ((packed & 0x80) != 0) {
            position += 3 * (1 << ((packed & 0x07) + 1));
        }
        int pendingDelayMs = 0;
        while (position < gif.length) {
            int introducer = gif[position++] & 0xff;
            if (introducer == 0x3B) break;
            if (introducer == 0x21) {
                if (position >= gif.length) break;
                int label = gif[position++] & 0xff;
                if (label == 0xF9) {
                    if (position >= gif.length) break;
                    int size = gif[position++] & 0xff;
                    if (size < 4 || position + size > gif.length) break;
                    int hundredths = (gif[position + 1] & 0xff)
                            | ((gif[position + 2] & 0xff) << 8);
                    if (hundredths == 0) {
                        hundredths = DEFAULT_GIF_FRAME_DELAY_MS / 10;
                        gif[position + 1] = (byte) hundredths;
                        gif[position + 2] = 0;
                    }
                    pendingDelayMs = hundredths * 10;
                    position += size;
                    if (position < gif.length && gif[position] == 0) position++;
                    continue;
                }
                position = skipGifSubBlocks(gif, position);
            } else if (introducer == 0x2C) {
                if (position + 9 > gif.length) break;
                int imagePacked = gif[position + 8] & 0xff;
                position += 9;
                if ((imagePacked & 0x80) != 0) {
                    position += 3 * (1 << ((imagePacked & 0x07) + 1));
                }
                if (position >= gif.length) break;
                position++; // LZW minimum code size
                position = skipGifSubBlocks(gif, position);
                delays.add(pendingDelayMs > 0 ? pendingDelayMs : DEFAULT_GIF_FRAME_DELAY_MS);
                pendingDelayMs = 0;
            } else {
                // Skip unknown block types (e.g., Plain Text Extension 0x01)
                position = skipGifSubBlocks(gif, position);
            }
        }
        int[] result = new int[delays.size()];
        for (int i = 0; i < result.length; i++) result[i] = delays.get(i);
        return result;
    }

    private static int skipGifSubBlocks(byte[] gif, int position) {
        while (position < gif.length) {
            int length = gif[position++] & 0xff;
            if (length == 0) return position;
            position += length;
        }
        return position;
    }

    private static short[] pixelsToMatrix(int[] pixels) {
        short[] frame = new short[Constants.CELLS];
        int cellSize = GIF_SAMPLE_SIZE / Constants.MATRIX_GRID_SIZE;
        for (int row = 0; row < Constants.MATRIX_GRID_SIZE; row++) {
            int offset = Constants.ROW_OFFSETS[row];
            int rowBase = row * Constants.MATRIX_GRID_SIZE;
            for (int column = offset; column < Constants.MATRIX_GRID_SIZE - offset; column++) {
                int brightest = 0;
                int top = row * cellSize;
                int left = column * cellSize;
                for (int y = top; y < top + cellSize; y++) {
                    int pixelBase = y * GIF_SAMPLE_SIZE;
                    for (int x = left; x < left + cellSize; x++) {
                        int color = pixels[pixelBase + x];
                        int luminance = (((color >>> 16) & 0xff) * 299
                                + ((color >>> 8) & 0xff) * 587 + (color & 0xff) * 114) / 1000;
                        brightest = Math.max(brightest, luminance);
                    }
                }
                frame[rowBase + column] =
                        (short) (brightest * Constants.MAX_BRIGHTNESS_4095 / 255);
            }
        }
        return frame;
    }

    private static byte[] inflate(byte[] compressed, boolean raw) throws Exception {
        Inflater inflater = new Inflater(raw);
        try (InflaterInputStream stream = new InflaterInputStream(
                new ByteArrayInputStream(compressed), inflater)) {
            return readAll(stream);
        } finally {
            inflater.end();
        }
    }

    private static final class CommentPacket {
        final byte[] packet;
        final int headerLength;

        CommentPacket(byte[] packet, int headerLength) {
            this.packet = packet;
            this.headerLength = headerLength;
        }
    }

    /** Reads Vorbis comments and the OpusTags comments used by some app exports. */
    private static CommentPacket findCommentPacket(byte[] data) throws Exception {
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        int position = 0;
        while (position + 27 <= data.length) {
            if (data[position] != 'O' || data[position + 1] != 'g'
                    || data[position + 2] != 'g' || data[position + 3] != 'S') {
                throw new IllegalArgumentException("Invalid OGG page");
            }
            int segmentCount = data[position + 26] & 0xff;
            int segmentTable = position + 27;
            int body = segmentTable + segmentCount;
            if (body > data.length) break;
            for (int i = 0; i < segmentCount; i++) {
                int length = data[segmentTable + i] & 0xff;
                if (body + length > data.length) return null;
                packet.write(data, body, length);
                body += length;
                if (length < 255) {
                    byte[] complete = packet.toByteArray();
                    if (complete.length >= 7 && complete[0] == 3
                            && new String(complete, 1, 6, StandardCharsets.US_ASCII).equals("vorbis")) {
                        return new CommentPacket(complete, 7);
                    }
                    if (complete.length >= 8
                            && new String(complete, 0, 8, StandardCharsets.US_ASCII).equals("OpusTags")) {
                        return new CommentPacket(complete, 8);
                    }
                    packet.reset();
                }
            }
            position = body;
        }
        return null;
    }

    private static int readIntLe(byte[] data, int at) {
        if (at + 4 > data.length) throw new IllegalArgumentException("Truncated OGG comments");
        return (data[at] & 0xff) | ((data[at + 1] & 0xff) << 8)
                | ((data[at + 2] & 0xff) << 16) | ((data[at + 3] & 0xff) << 24);
    }

    private static List<short[]> parseFrames(String csv, int columns) {
        List<short[]> frames = new ArrayList<>();
        String[] lines = LINE_SPLIT.split(csv);
        int[] rowOffsets = Constants.ROW_OFFSETS;
        int[] values = new int[4096];
        int valueCount = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] tokens = TOKEN_SPLIT.split(trimmed.replace('[', ' ').replace(']', ' ').trim());
            int lineStart = valueCount;
            boolean validLine = true;
            for (String token : tokens) {
                if (token.isEmpty()) continue;
                try {
                    int parsedVal = (token.startsWith("0x") || token.startsWith("0X"))
                            ? Integer.parseInt(token.substring(2), 16) : Integer.parseInt(token);
                    if (valueCount == values.length) {
                        values = Arrays.copyOf(values, values.length * 2);
                    }
                    values[valueCount++] = parsedVal;
                } catch (NumberFormatException ignored) {
                    validLine = false;
                    break;
                }
            }
            if (!validLine) valueCount = lineStart;
        }

        int preferredLength = columns == Constants.MATRIX_GRID_SIZE ? Constants.CELLS : 0;
        int frameLength = preferredLength != 0 && valueCount % preferredLength == 0
                ? preferredLength : 0;
        if (frameLength == 0 && valueCount > 0 && valueCount % Constants.CELLS == 0) frameLength = Constants.CELLS;
        if (frameLength == 0 && valueCount > 0 && valueCount % Constants.MATRIX_PHYSICAL_LEDS == 0) frameLength = Constants.MATRIX_PHYSICAL_LEDS;
        if (frameLength == 0 || valueCount < frameLength || valueCount % frameLength != 0) {
            throw new IllegalArgumentException("No Glyph Composer matrix frames in animation data");
        }
        int frameCount = Math.min(valueCount / frameLength, MAX_FRAMES);
        for (int index = 0; index < frameCount; index++) {
            int max = 0;
            int offset = index * frameLength;
            short[] frame = new short[Constants.CELLS];
            if (frameLength == Constants.CELLS) {
                for (int i = 0; i < frame.length; i++) {
                    int value = values[offset + i];
                    max = Math.max(max, value);
                    frame[i] = (short) Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_4095, value));
                }
            } else {
                int physical = 0;
                for (int row = 0; row < Constants.MATRIX_GRID_SIZE; row++) {
                    int rowBase = row * Constants.MATRIX_GRID_SIZE;
                    for (int column = rowOffsets[row]; column < Constants.MATRIX_GRID_SIZE - rowOffsets[row]; column++) {
                        int value = values[offset + physical++];
                        max = Math.max(max, value);
                        frame[rowBase + column] = (short) Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_4095, value));
                    }
                }
            }
            if (max <= 255) for (int i = 0; i < frame.length; i++) frame[i] *= 16;
            frames.add(frame);
        }
        return frames;
    }

    private static byte[] readAll(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        return output.toByteArray();
    }
}
