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

import com.nothing.thirdparty.GlyphService;
import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.db.GlyphToyDatabaseHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Exposes the installed toy catalog while persisting its state through Settings.Secure. */
public class GlyphToyProvider extends ContentProvider {
    private static final String TAG = "GlyphToyProvider";
    public static final String AUTHORITY = Constants.AUTHORITY;
    public static final Uri CONTENT_URI_ROOT = Uri.parse(Constants.CONTENT_URI_ROOT);
    public static final Uri CONTENT_URI_TOY = Uri.parse(Constants.CONTENT_URI_TOY);
    public static final Uri CONTENT_URI_ACTIVE_AOD = Uri.parse(Constants.CONTENT_URI_ACTIVE_AOD);

    private static final Pattern AND_SPLIT_PATTERN = Pattern.compile("(?i)\\s+AND\\s+");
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

    private static final class SelectionClause {
        final int columnIndex;
        final String expected;

        SelectionClause(int columnIndex, String expected) {
            this.columnIndex = columnIndex;
            this.expected = expected;
        }
    }

    private GlyphToyDatabaseHelper ensureToys() {
        if (mToys == null && getContext() != null) {
            mToys = GlyphToyDatabaseHelper.getInstance(getContext());
        }
        return mToys;
    }

    @Override public boolean onCreate() {
        GlyphToyDatabaseHelper toys = ensureToys();
        new Thread(() -> {
            try { if (toys != null) toys.syncInstalledToys(); }
            catch (Exception e) { Log.e(TAG, "Error syncing installed glyph toys", e); }
        }, "GlyphToyCatalogSync").start();
        return true;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        GlyphToyDatabaseHelper toys = ensureToys();
        int match = URI_MATCHER.match(uri);
        if (match == MATCH_ACTIVE_AOD) {
            MatrixCursor result = new MatrixCursor(new String[]{"toy_name"});
            String packageName = toys == null ? null : toys.getActiveAodToyPackage();
            if (packageName != null) result.addRow(new Object[]{packageName});
            return result;
        }

        Cursor source = toys.getToysCursor(false);
        String[] columns = projection == null ? GlyphToyDatabaseHelper.COLUMNS : projection;
        MatrixCursor result = new MatrixCursor(columns);
        int requestedId = match == MATCH_TOY_ID ? (int) ContentUris.parseId(uri) : -1;
        try {
            int idCol = source.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_ID);
            int[] columnIndices = new int[columns.length];
            for (int i = 0; i < columns.length; i++) {
                columnIndices[i] = source.getColumnIndex(columns[i]);
            }
            List<SelectionClause> clauses = parseSelection(source, selection, selectionArgs);
            if (clauses == null) {
                return result;
            }
            while (source.moveToNext()) {
                int id = source.getInt(idCol);
                if (requestedId >= 0 && id != requestedId) continue;
                if (!matchesSelection(source, clauses)) continue;
                Object[] row = new Object[columns.length];
                for (int i = 0; i < columns.length; i++) {
                    row[i] = columnIndices[i] < 0 ? null : source.getString(columnIndices[i]);
                }
                result.addRow(row);
            }
        } finally {
            source.close();
        }
        if (getContext() != null) result.setNotificationUri(getContext().getContentResolver(), uri);
        return result;
    }

    /** Returns parsed clauses, an empty list if unconstrained, or null if args are invalid. */
    private static List<SelectionClause> parseSelection(Cursor cursor, String selection, String[] args) {
        List<SelectionClause> parsed = new ArrayList<>();
        if (TextUtils.isEmpty(selection)) return parsed;
        String[] clauses = AND_SPLIT_PATTERN.split(selection);
        int argIndex = 0;
        for (String clause : clauses) {
            String[] pair = clause.replace("(", "").replace(")", "").split("=", 2);
            if (pair.length != 2) continue;
            String column = pair[0].trim();
            String expected = pair[1].trim();
            if ("?".equals(expected)) {
                if (args == null || argIndex >= args.length) return null;
                expected = args[argIndex++];
            } else if (expected.length() > 1
                    && ((expected.startsWith("'") && expected.endsWith("'"))
                    || (expected.startsWith("\"") && expected.endsWith("\"")))) {
                expected = expected.substring(1, expected.length() - 1);
            }
            int index = cursor.getColumnIndex(column);
            if (index >= 0) {
                parsed.add(new SelectionClause(index, expected));
            }
        }
        return parsed;
    }

    private static boolean matchesSelection(Cursor cursor, List<SelectionClause> clauses) {
        for (int i = 0, size = clauses.size(); i < size; i++) {
            SelectionClause clause = clauses.get(i);
            if (!TextUtils.equals(clause.expected, cursor.getString(clause.columnIndex))) {
                return false;
            }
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

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if ("isToyActive".equals(method) || "is_active".equals(method)) {
            GlyphToyDatabaseHelper toys = ensureToys();
            String packageName = arg != null ? arg
                    : extras == null ? null : extras.getString("package_name");
            boolean active = packageName == null || toys == null || toys.isToyActive(packageName);
            Bundle result = new Bundle();
            result.putBoolean("is_active", active);
            result.putInt("result", active ? 1 : 0);
            return result;
        }
        return super.call(method, arg, extras);
    }

    private void notifyUpdated(Uri uri, boolean dbAlreadyNotified) {
        if (getContext() != null) {
            if (!dbAlreadyNotified) {
                if (uri != null) {
                    getContext().getContentResolver().notifyChange(uri, null);
                }
                if (!CONTENT_URI_TOY.equals(uri)) {
                    getContext().getContentResolver().notifyChange(CONTENT_URI_TOY, null);
                }
                if (!CONTENT_URI_ROOT.equals(uri)) {
                    getContext().getContentResolver().notifyChange(CONTENT_URI_ROOT, null);
                }
            } else if (uri != null && !CONTENT_URI_TOY.equals(uri) && !CONTENT_URI_ROOT.equals(uri)) {
                getContext().getContentResolver().notifyChange(uri, null);
            }
        }
        GlyphService service = GlyphService.getInstance();
        if (service != null && service.getTouchButtonManager() != null) {
            service.getTouchButtonManager().refreshActiveToys();
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        if (values == null) return null;
        GlyphToyDatabaseHelper toys = ensureToys();
        if (toys == null) return null;
        String pkg = values.getAsString(GlyphToyDatabaseHelper.COL_PACKAGE_NAME);
        String service = values.getAsString(GlyphToyDatabaseHelper.COL_SERVICE_NAME);
        if (pkg == null || service == null) return null;
        Boolean active = values.getAsBoolean(GlyphToyDatabaseHelper.COL_IS_ACTIVE);
        if (active != null) toys.setToyActive(pkg, service, active);
        notifyUpdated(CONTENT_URI_TOY, active != null);
        return ContentUris.withAppendedId(CONTENT_URI_TOY, 1);
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        if (values == null) return 0;
        GlyphToyDatabaseHelper toys = ensureToys();
        if (toys == null) return 0;
        String pkg = values.getAsString(GlyphToyDatabaseHelper.COL_PACKAGE_NAME);
        String service = values.getAsString(GlyphToyDatabaseHelper.COL_SERVICE_NAME);
        Boolean active = values.getAsBoolean(GlyphToyDatabaseHelper.COL_IS_ACTIVE);
        if (pkg == null || service == null || active == null) return 0;
        toys.setToyActive(pkg, service, active);
        notifyUpdated(uri, true);
        return 1;
    }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        if (URI_MATCHER.match(uri) != MATCH_TOY_ID) return 0;
        GlyphToyDatabaseHelper toys = ensureToys();
        if (toys == null) return 0;
        try (Cursor cursor = toys.getToysCursor(false)) {
            int id = (int) ContentUris.parseId(uri);
            int idCol = cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_ID);
            int pkgCol = cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_PACKAGE_NAME);
            int svcCol = cursor.getColumnIndexOrThrow(GlyphToyDatabaseHelper.COL_SERVICE_NAME);
            while (cursor.moveToNext()) {
                if (cursor.getInt(idCol) != id) continue;
                String pkg = cursor.getString(pkgCol);
                String service = cursor.getString(svcCol);
                toys.setToyActive(pkg, service, false);
                notifyUpdated(uri, true);
                return 1;
            }
        }
        return 0;
    }
}
