/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.utils;

import android.content.Context;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import com.nothing.thirdparty.constants.Constants;

/** Reads the Glyph Composer JSON (.nglyph) format. */
public final class GlyphComposerFile {
    private GlyphComposerFile() {}

    public static File writeMatrixAnimation(Context context, Uri uri, int subscriptionId) throws Exception {
        byte[] ogg;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IllegalArgumentException("Empty document");
            ogg = readAll(input);
        }
        String first = new String(ogg, 0, Math.min(ogg.length, 32), StandardCharsets.UTF_8)
                .replace("\uFEFF", "").trim();
        List<short[]> frames = first.startsWith("{") ? parseNglyph(ogg) : parseOgg(ogg);
        if (frames.isEmpty()) throw new IllegalArgumentException("No animation frames");

        File directory = new File(context.getFilesDir(), Constants.DIR_CALL_ANIMATIONS);
        if (!directory.exists() && !directory.mkdirs()) throw new IllegalStateException("Cannot create storage");
        File output = new File(directory, Constants.CALL_ANIMATION_FILE_PREFIX + subscriptionId + Constants.CALL_ANIMATION_FILE_EXT);
        try (DataOutputStream data = new DataOutputStream(new FileOutputStream(output))) {
            data.writeInt(frames.size());
            for (short[] frame : frames) for (short pixel : frame) data.writeShort(pixel);
        }
        return output;
    }

    /** Composer exports .nglyph files as JSON with 625-value frame rows. */
    private static List<short[]> parseNglyph(byte[] content) throws Exception {
        JSONObject file = new JSONObject(new String(content, StandardCharsets.UTF_8));
        JSONArray author = file.optJSONArray("AUTHOR");
        if (author == null) author = file.optJSONArray("frames");
        if (author == null || author.length() == 0) throw new IllegalArgumentException("No animation frames");
        StringBuilder csv = new StringBuilder();
        for (int i = 0; i < author.length(); i++) {
            Object frame = author.opt(i);
            if (frame instanceof String) {
                csv.append((String) frame).append('\n');
            } else if (frame instanceof JSONArray) {
                JSONArray values = (JSONArray) frame;
                for (int column = 0; column < values.length(); column++) {
                    if (column > 0) csv.append(',');
                    csv.append(values.optString(column, "0"));
                }
                csv.append('\n');
            }
        }
        return parseFrames(csv.toString());
    }

    private static List<short[]> parseOgg(byte[] ogg) throws Exception {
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
        return parseFrames(new String(decoded, StandardCharsets.UTF_8), columns);
    }

    private static byte[] inflate(byte[] compressed, boolean raw) throws Exception {
        try (InflaterInputStream inflater = new InflaterInputStream(new ByteArrayInputStream(compressed),
                new Inflater(raw))) {
            return readAll(inflater);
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

    private static List<short[]> parseFrames(String csv) {
        return parseFrames(csv, 0);
    }

    private static List<short[]> parseFrames(String csv, int columns) {
        List<short[]> frames = new ArrayList<>();
        String[] lines = csv.split("\\r?\\n");
        int[] rowOffsets = Constants.ROW_OFFSETS;
        List<Integer> values = new ArrayList<>();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] tokens = trimmed.replace('[', ' ').replace(']', ' ').split("[,;\\s]+");
            int lineStart = values.size();
            boolean validLine = true;
            for (String token : tokens) {
                try {
                    String value = token.trim();
                    values.add(value.startsWith("0x") || value.startsWith("0X")
                            ? Integer.parseInt(value.substring(2), 16) : Integer.parseInt(value));
                } catch (NumberFormatException ignored) {
                    validLine = false;
                    break;
                }
            }
            if (!validLine) while (values.size() > lineStart) values.remove(values.size() - 1);
        }

        int preferredLength = columns == Constants.MATRIX_GRID_SIZE ? Constants.CELLS : 0;
        int frameLength = preferredLength != 0 && values.size() % preferredLength == 0
                ? preferredLength : 0;
        if (frameLength == 0 && !values.isEmpty() && values.size() % Constants.CELLS == 0) frameLength = Constants.CELLS;
        if (frameLength == 0 && !values.isEmpty() && values.size() % Constants.MATRIX_PHYSICAL_LEDS == 0) frameLength = Constants.MATRIX_PHYSICAL_LEDS;
        if (frameLength == 0 || values.size() < frameLength || values.size() % frameLength != 0) {
            throw new IllegalArgumentException("No Glyph Composer matrix frames in animation data");
        }
        int frameCount = Math.min(values.size() / frameLength, 7200);
        for (int index = 0; index < frameCount; index++) {
            int[] parsed = new int[frameLength];
            int max = 0;
            int offset = index * frameLength;
            for (int i = 0; i < frameLength; i++) {
                int value = values.get(offset + i);
                max = Math.max(max, value);
                parsed[i] = Math.max(0, Math.min(Constants.MAX_BRIGHTNESS_4095, value));
            }
            short[] frame = new short[Constants.CELLS];
            if (frameLength == Constants.CELLS) {
                for (int i = 0; i < frame.length; i++) frame[i] = (short) parsed[i];
            } else {
                int physical = 0;
                for (int row = 0; row < Constants.MATRIX_GRID_SIZE; row++) {
                    for (int column = rowOffsets[row]; column < Constants.MATRIX_GRID_SIZE - rowOffsets[row]; column++) {
                        frame[row * Constants.MATRIX_GRID_SIZE + column] = (short) parsed[physical++];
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
