package com.sasakiy84.beryfreader;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

final class SearchIndex extends SQLiteOpenHelper {
    private static final int MAX_SECTION_GRAMS = 24_000;
    private static final int MAX_QUERY_GRAMS = 48;

    record Section(String bookId, int number) {}
    record IndexedSection(String revision, boolean candidate) {}
    private final File databaseFile;

    SearchIndex(Context context) {
        super(context, "document-search.db", null, 1);
        databaseFile = context.getDatabasePath("document-search.db");
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE search_sections (
                    id INTEGER PRIMARY KEY,
                    book_id TEXT NOT NULL,
                    section INTEGER NOT NULL,
                    revision TEXT NOT NULL,
                    scan_only INTEGER NOT NULL,
                    UNIQUE(book_id, section)
                )
                """);
        database.execSQL("CREATE VIRTUAL TABLE search_grams USING fts4(tokens, tokenize=simple)");
    }

    @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        database.execSQL("DROP TABLE IF EXISTS search_grams");
        database.execSQL("DROP TABLE IF EXISTS search_sections");
        onCreate(database);
    }

    Map<Integer, String> revisions(String bookId) {
        Map<Integer, String> revisions = new HashMap<>();
        try (var rows = getReadableDatabase().rawQuery(
                "SELECT section, revision FROM search_sections WHERE book_id = ?", new String[]{bookId})) {
            while (rows.moveToNext()) revisions.put(rows.getInt(0), rows.getString(1));
        }
        return revisions;
    }

    void replace(String bookId, int section, String revision, List<String> parts) {
        String tokens = sectionGrams(parts);
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            delete(database, bookId, section);
            ContentValues row = new ContentValues();
            row.put("book_id", bookId);
            row.put("section", section);
            row.put("revision", revision);
            row.put("scan_only", tokens == null ? 1 : 0);
            long id = database.insertOrThrow("search_sections", null, row);
            if (tokens != null) {
                database.execSQL("INSERT INTO search_grams(docid, tokens) VALUES (?, ?)", new Object[]{id, tokens});
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    void remove(String bookId, int section) {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            delete(database, bookId, section);
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    List<String> bookIds() {
        if (!databaseFile.isFile()) return List.of();
        var ids = new ArrayList<String>();
        try (var rows = getReadableDatabase().rawQuery("SELECT DISTINCT book_id FROM search_sections", null)) {
            while (rows.moveToNext()) ids.add(rows.getString(0));
        }
        return ids;
    }

    void removeBook(String bookId) {
        if (!databaseFile.isFile()) return;
        SQLiteDatabase database = getWritableDatabase();
        String[] args = {bookId};
        database.beginTransaction();
        try {
            database.execSQL("DELETE FROM search_grams WHERE docid IN (SELECT id FROM search_sections WHERE book_id = ?)", args);
            database.delete("search_sections", "book_id = ?", args);
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    private static void delete(SQLiteDatabase database, String bookId, int section) {
        String[] args = {bookId, String.valueOf(section)};
        database.execSQL("DELETE FROM search_grams WHERE docid IN (SELECT id FROM search_sections WHERE book_id = ? AND section = ?)", args);
        database.delete("search_sections", "book_id = ? AND section = ?", args);
    }

    Map<Section, IndexedSection> snapshot(List<String> terms, String scopedBook) {
        if (!databaseFile.isFile()) return Map.of();
        Set<String> grams = new LinkedHashSet<>();
        for (String term : terms) {
            if (grams.size() >= MAX_QUERY_GRAMS) break;
            int first = term.codePointAt(0);
            int offset = Character.charCount(first);
            if (offset == term.length()) grams.add(unigram(first));
            while (offset < term.length() && grams.size() < MAX_QUERY_GRAMS) {
                int second = term.codePointAt(offset);
                grams.add(bigram(first, second));
                first = second;
                offset += Character.charCount(second);
            }
        }
        String match = String.join(" ", grams);
        String sql = """
                SELECT book_id, section, revision,
                       (scan_only = 1 OR id IN (SELECT docid FROM search_grams WHERE tokens MATCH ?))
                FROM search_sections
                """;
        if (scopedBook != null) sql += " WHERE book_id = ?";
        String[] args = scopedBook == null ? new String[]{match} : new String[]{match, scopedBook};
        Map<Section, IndexedSection> sections = new HashMap<>();
        try (var rows = getReadableDatabase().rawQuery(sql, args)) {
            while (rows.moveToNext()) {
                sections.put(new Section(rows.getString(0), rows.getInt(1)),
                        new IndexedSection(rows.getString(2), rows.getInt(3) != 0));
            }
        }
        return sections;
    }

    private static String sectionGrams(List<String> parts) {
        Set<String> tokens = new HashSet<>();
        for (String part : parts) {
            String text = JapaneseSearch.fold(part);
            int previous = -1;
            int cancellationCheck = 0;
            for (int offset = 0; offset < text.length(); ) {
                if (offset >= cancellationCheck) {
                    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                    cancellationCheck = offset + 1024;
                }
                int codePoint = text.codePointAt(offset);
                tokens.add(unigram(codePoint));
                if (previous >= 0) tokens.add(bigram(previous, codePoint));
                if (tokens.size() > MAX_SECTION_GRAMS) return null;
                previous = codePoint;
                offset += Character.charCount(codePoint);
            }
        }
        return String.join(" ", tokens);
    }

    private static String unigram(int codePoint) { return "u" + Integer.toHexString(codePoint); }

    private static String bigram(int first, int second) {
        return "b" + Integer.toHexString(first) + "z" + Integer.toHexString(second);
    }
}
