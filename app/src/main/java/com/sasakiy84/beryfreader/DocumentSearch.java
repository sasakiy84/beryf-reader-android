package com.sasakiy84.beryfreader;

import android.database.sqlite.SQLiteException;
import android.util.Log;
import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DocumentSearch {
    private static final int PAGE_SIZE = 60;
    private static final int SNIPPET_CONTEXT = 32;

    record Hit(DocumentStore.Book book, int section, int block, int start, int end, String term,
            String snippet, int snippetStart, int snippetEnd) {}
    record Selection(String query, Hit hit) {}
    record Page(List<Hit> hits, boolean hasMore, int missingPdfPages, int unreadableParts) {}

    private final DocumentStore store;
    private final SearchIndex index;
    private final List<DocumentStore.Book> books;
    private final boolean includeTitles;
    private final List<String> terms;
    private final Pattern pattern;
    private int nextBook;
    private SearchSource source;
    private int nextSection;
    private int sectionCount;
    private int section;
    private List<JapaneseSearch.Text> parts = List.of();
    private int block = -1;
    private Matcher matcher;
    private Hit buffered;
    private int missingPdfPages;
    private int unreadableParts;
    private boolean prepared;
    private Map<SearchIndex.Section, SearchIndex.IndexedSection> indexed = Map.of();

    DocumentSearch(DocumentStore store, SearchIndex index, DocumentStore.Book scope, String query) {
        this.store = store;
        this.index = index;
        includeTitles = scope == null;
        books = includeTitles ? store.list() : List.of(scope);
        terms = JapaneseSearch.terms(query);
        pattern = JapaneseSearch.matches(terms);
    }

    Page nextPage() {
        List<Hit> page = new ArrayList<>(PAGE_SIZE);
        if (terms.isEmpty()) return new Page(page, false, 0, 0);
        if (!prepared) readIndex();
        if (buffered != null) page.add(buffered);
        while (page.size() < PAGE_SIZE) {
            Hit hit = nextHit();
            if (hit == null) break;
            page.add(hit);
        }
        buffered = page.size() == PAGE_SIZE ? nextHit() : null;
        return new Page(page, buffered != null, missingPdfPages, unreadableParts);
    }

    private Hit nextHit() {
        while (true) {
            checkCancelled();
            if (matcher != null && matcher.find()) {
                Hit result = hit(parts.get(block));
                if (section < 0) matcher = null;
                return result;
            }
            if (++block < parts.size()) {
                matcher = pattern.matcher(parts.get(block).folded);
            } else if (!loadNextSection()) {
                return null;
            }
        }
    }

    private void readIndex() {
        try {
            indexed = index.snapshot(terms, includeTitles ? null : books.get(0).id());
        } catch (SQLiteException error) {
            Log.w("BeryfReader", "Could not read search index", error);
        }
        prepared = true;
    }

    private boolean loadNextSection() {
        if (source == null || source.unreadableEpub() || nextSection >= sectionCount) {
            if (nextBook == books.size()) return false;
            source = new SearchSource(store, books.get(nextBook++));
            nextSection = includeTitles ? -1 : 0;
            var first = indexed.get(new SearchIndex.Section(source.book.id(), 0));
            sectionCount = source.sections(first == null ? null : first.revision());
        }
        section = nextSection++;
        block = -1;
        matcher = null;
        parts = List.of();
        var file = source.file(section);
        if (file != null && !file.isFile()) {
            if (source.book.format() == DocumentStore.Format.PDF) missingPdfPages++;
            else unreadableParts++;
            return true;
        }
        var cached = indexed.get(new SearchIndex.Section(source.book.id(), section));
        if (cached != null && !cached.candidate() && cached.revision().equals(source.revision(file))) return true;
        try {
            var normalized = source.read(section, file).stream().map(JapaneseSearch.Text::new).toList();
            if (terms.stream().allMatch(term -> normalized.stream().anyMatch(part -> JapaneseSearch.findTerm(part.folded, term) >= 0))) {
                parts = normalized;
            }
        } catch (CancellationException error) {
            throw error;
        } catch (IOException | JSONException | RuntimeException | OutOfMemoryError error) {
            unreadableParts++;
            Log.w("BeryfReader", "Could not search book section", error);
        }
        return true;
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private Hit hit(JapaneseSearch.Text text) {
        String source = text.original;
        var range = text.originalRange(matcher.start(), matcher.end());
        int start = range.start();
        int end = range.end();
        int from = Math.max(0, start - SNIPPET_CONTEXT);
        int to = Math.min(source.length(), end + SNIPPET_CONTEXT);
        if (from > 0 && Character.isLowSurrogate(source.charAt(from))) from--;
        if (to < source.length() && Character.isLowSurrogate(source.charAt(to))) to++;
        String prefix = from > 0 ? "…" : "";
        String snippet = prefix + source.substring(from, to).replace('\n', ' ').replace('\r', ' ')
                .replace('\t', ' ').replace('\uFFFC', ' ') + (to < source.length() ? "…" : "");
        return new Hit(this.source.book, section, block, start, end, matcher.group(), snippet, prefix.length() + start - from,
                prefix.length() + end - from);
    }
}
