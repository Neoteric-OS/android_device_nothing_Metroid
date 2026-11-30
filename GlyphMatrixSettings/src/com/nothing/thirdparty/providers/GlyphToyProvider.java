/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.providers;

import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;

import com.nothing.thirdparty.db.GlyphToyDatabaseHelper;
import com.nothing.thirdparty.GlyphService;

/** Exposes the installed toy catalog while persisting its state through Settings.Secure. */
public class GlyphToyProvider extends ContentProvider {
    private static final String TAG = "GlyphToyProvider";
    public static final String AUTHORITY = "com.nothing.glyphtoyprovider";
    public static final Uri CONTENT_URI_ROOT = Uri.parse("content://" + AUTHORITY);
    public static final Uri CONTENT_URI_TOY = Uri.parse("content://" + AUTHORITY + "/glyph_toy");
    public static final Uri CONTENT_URI_ACTIVE_AOD = Uri.parse(
            "content://" + AUTHORITY + "/active_aod_toy_name");

    private static final int MATCH_TOY = 1;
    private static final int MATCH_TOY_ID = 2;
    private static final int MATCH_ACTIVE_AOD = 3;
    private static final UriMatcher URI_MATCHER = new UriMatcher(UriMatcher.NO_MATCH);
    static {
        URI_MATCHER.addURI(AUTHORITY, null, MATCH_TOY);
        URI_MATCHER.addURI(AUTHORITY, GlyphToyDatabaseHelper.TABLE_GLYPH_TOY, MATCH_TOY);
        URI_MATCHER.addURI(AUTHORITY, GlyphToyDatabaseHelper.TABLE_GLYPH_TOY + "/#", MATCH_TOY_ID);
        URI_MATCHER.addURI(AUTHORITY, "toys", MATCH_TOY);
        URI_MATCHER.addURI(AUTHORITY, "toys/#", MATCH_TOY_ID);
        URI_MATCHER.addURI(AUTHORITY, "active_aod_toy_name", MATCH_ACTIVE_AOD);
    }

    private GlyphToyDatabaseHelper mToys;

    @Override public boolean onCreate() {
        mToys = GlyphToyDatabaseHelper.getInstance(getContext());
        new Thread(() -> {
            try { mToys.syncInstalledToys(); }
            catch (Exception e) { Log.e(TAG, "Error syncing installed glyph toys", e); }
        }, "GlyphToyCatalogSync").start();
        return true;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        if (mToys == null) mToys = GlyphToyDatabaseHelper.getInstance(getContext());
        int match = URI_MATCHER.match(uri);
        if (match == MATCH_ACTIVE_AOD) {
            MatrixCursor result = new MatrixCursor(new String[]{"toy_name"});
            String packageName = mToys.getActiveAodToyPackage();
            if (packageName != null) result.addRow(new Object[]{packageName});
            return result;
        }

        Cursor source = mToys.getToysCursor(false);
        String[] columns = projection == null ? GlyphToyDatabaseHelper.COLUMNS : projection;
        MatrixCursor result = new MatrixCursor(columns);
        int requestedId = match == MATCH_TOY_ID ? (int) ContentUris.parseId(uri) : -1;
        try {
            while (source.moveToNext()) {
                int id = source.getInt(source.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_ID));
                if (requestedId >= 0 && id != requestedId) continue;
                if (!matchesSelection(source, selection, selectionArgs)) continue;
                Object[] row = new Object[columns.length];
                for (int i = 0; i < columns.length; i++) {
                    int index = source.getColumnIndex(columns[i]);
                    row[i] = index < 0 ? null : source.getString(index);
                }
                result.addRow(row);
            }
        } finally {
            source.close();
        }
        if (getContext() != null) result.setNotificationUri(getContext().getContentResolver(), uri);
        return result;
    }

    private static boolean matchesSelection(Cursor cursor, String selection, String[] args) {
        if (TextUtils.isEmpty(selection)) return true;
        String[] clauses = selection.split("(?i)\\s+AND\\s+");
        int argIndex = 0;
        for (String clause : clauses) {
            String[] pair = clause.replace("(", "").replace(")", "").split("=", 2);
            if (pair.length != 2) continue;
            String column = pair[0].trim();
            String expected = pair[1].trim();
            if ("?".equals(expected)) {
                if (args == null || argIndex >= args.length) return false;
                expected = args[argIndex++];
            } else if (expected.length() > 1
                    && ((expected.startsWith("'") && expected.endsWith("'"))
                    || (expected.startsWith("\"") && expected.endsWith("\"")))) {
                expected = expected.substring(1, expected.length() - 1);
            }
            int index = cursor.getColumnIndex(column);
            if (index >= 0 && !TextUtils.equals(expected, cursor.getString(index))) return false;
        }
        return true;
    }

    @Override public String getType(Uri uri) {
        switch (URI_MATCHER.match(uri)) {
            case MATCH_TOY_ID:
                return "vnd.android.cursor.item/vnd.com.nothing.glyphtoyprovider.glyph_toy";
            case MATCH_ACTIVE_AOD:
                return "vnd.android.cursor.item/vnd.com.nothing.glyphtoyprovider.active_aod_toy_name";
            default:
                return "vnd.android.cursor.dir/vnd.com.nothing.glyphtoyprovider.glyph_toy";
        }
    }

    @Override public android.os.Bundle call(String method, String arg, android.os.Bundle extras) {
        if ("isToyActive".equals(method) || "is_active".equals(method)) {
            String packageName = arg != null ? arg
                    : extras == null ? null : extras.getString("package_name");
            boolean active = packageName == null || mToys.isToyActive(packageName);
            Bundle result = new android.os.Bundle();
            result.putBoolean("is_active", active);
            result.putInt("result", active ? 1 : 0);
            return result;
        }
        return super.call(method, arg, extras);
    }

    private void notifyAllUris(Uri uri) {
        if (getContext() != null) {
            getContext().getContentResolver().notifyChange(uri, null);
            getContext().getContentResolver().notifyChange(CONTENT_URI_TOY, null);
            getContext().getContentResolver().notifyChange(CONTENT_URI_ROOT, null);
        }
        GlyphService service = GlyphService.getInstance();
        if (service != null && service.getTouchButtonManager() != null) {
            service.getTouchButtonManager().refreshActiveToys();
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        if (values == null) return null;
        String pkg = values.getAsString(GlyphToyDatabaseHelper.COL_PACKAGE_NAME);
        String service = values.getAsString(GlyphToyDatabaseHelper.COL_SERVICE_NAME);
        if (pkg == null || service == null) return null;
        Boolean active = values.getAsBoolean(GlyphToyDatabaseHelper.COL_IS_ACTIVE);
        if (active != null) mToys.setToyActive(pkg, service, active);
        notifyAllUris(CONTENT_URI_TOY);
        return ContentUris.withAppendedId(CONTENT_URI_TOY, 1);
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        if (values == null) return 0;
        String pkg = values.getAsString(GlyphToyDatabaseHelper.COL_PACKAGE_NAME);
        String service = values.getAsString(GlyphToyDatabaseHelper.COL_SERVICE_NAME);
        Boolean active = values.getAsBoolean(GlyphToyDatabaseHelper.COL_IS_ACTIVE);
        if (pkg == null || service == null || active == null) return 0;
        mToys.setToyActive(pkg, service, active);
        notifyAllUris(uri);
        return 1;
    }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        if (URI_MATCHER.match(uri) != MATCH_TOY_ID) return 0;
        try (Cursor cursor = mToys.getToysCursor(false)) {
            int id = (int) ContentUris.parseId(uri);
            while (cursor.moveToNext()) {
                if (cursor.getInt(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_ID)) != id) continue;
                String pkg = cursor.getString(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_PACKAGE_NAME));
                String service = cursor.getString(cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_SERVICE_NAME));
                mToys.setToyActive(pkg, service, false);
                notifyAllUris(uri);
                return 1;
            }
        }
        return 0;
    }
}
