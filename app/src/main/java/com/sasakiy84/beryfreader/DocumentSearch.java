package com.sasakiy84.beryfreader;

import android.database.sqlite.SQLiteException;
import android.util.Log;
import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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
    private DocumentStore.Book book;
    private EpubBook epub;
    private String epubId;
    private String unreadableEpub;
    private int nextSection;
    private int section;
    private List<JapaneseSearch.Text> parts = List.of();
    private int block = -1;
    private Matcher matcher;
    private Hit buffered;
    private int missingPdfPages;
    private int unreadableParts;
    private boolean prepared;
    private Set<SearchIndex.Section> candidates;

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
        if (!prepared) prepareIndex();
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

    private void prepareIndex() {
        try {
            for (DocumentStore.Book sourceBook : books) refreshIndex(sourceBook);
            candidates = index.candidates(terms, includeTitles ? null : books.get(0).id());
        } catch (SQLiteException error) {
            Log.w("BeryfReader", "Could not use search index", error);
            missingPdfPages = 0;
            unreadableParts = 0;
            unreadableEpub = null;
        }
        prepared = true;
    }

    private void refreshIndex(DocumentStore.Book sourceBook) {
        var indexed = index.revisions(sourceBook.id());
        int first = includeTitles ? -1 : 0;
        for (int number = first; number < sourceBook.sections(); number++) {
            checkCancelled();
            File file = searchableFile(sourceBook, number);
            String previous = indexed.get(number);
            if (file != null && !file.isFile()) {
                noteMissing(sourceBook);
                if (previous != null) index.remove(sourceBook.id(), number);
                continue;
            }
            String revision = file == null ? sourceBook.title() : file.getName() + ":" + file.lastModified() + ":" + file.length();
            if (revision.equals(previous)) continue;
            List<String> text = readText(sourceBook, number, file);
            if (text != null) index.replace(sourceBook.id(), number, revision, text);
            else if (previous != null) index.remove(sourceBook.id(), number);
        }
    }

    private boolean loadNextSection() {
        if (book == null || nextSection >= book.sections()) {
            if (nextBook == books.size()) return false;
            book = books.get(nextBook++);
            nextSection = includeTitles ? -1 : 0;
        }
        section = nextSection++;
        block = -1;
        matcher = null;
        parts = List.of();
        if (candidates != null && !candidates.contains(new SearchIndex.Section(book.id(), section))) return true;
        File file = searchableFile(book, section);
        if (file != null && !file.isFile()) {
            noteMissing(book);
            return true;
        }
        List<String> source = readText(book, section, file);
        if (source == null) return true;
        List<JapaneseSearch.Text> normalized = source.stream().map(JapaneseSearch.Text::new).toList();
        if (terms.stream().allMatch(term -> normalized.stream().anyMatch(part -> JapaneseSearch.findTerm(part.folded, term) >= 0))) {
            parts = normalized;
        }
        return true;
    }

    private File searchableFile(DocumentStore.Book source, int number) {
        if (number < 0) return null;
        return source.format() == DocumentStore.Format.PDF ? store.readablePdfIndex(source, number) : store.original(source);
    }

    private List<String> readText(DocumentStore.Book source, int number, File file) {
        if (number < 0) return List.of(source.title());
        if (source.id().equals(unreadableEpub)) return null;
        try {
            return switch (source.format()) {
                case MD -> List.of(TextDocument.markdown(DocumentStore.readUtf8(file)).toString());
                case EPUB -> List.of(epubText(source, number, file));
                case PDF -> PdfText.blocks(PdfPages.read(file)).stream().filter(part -> part.image() == null)
                        .map(part -> PdfText.reflow(part.text(), null).toString()).toList();
            };
        } catch (CancellationException error) {
            throw error;
        } catch (IOException | JSONException | RuntimeException | OutOfMemoryError error) {
            unreadableParts++;
            Log.w("BeryfReader", "Could not search book section", error);
            return null;
        }
    }

    private String epubText(DocumentStore.Book source, int number, File file) throws IOException {
        if (!source.id().equals(epubId)) {
            try {
                epub = EpubBook.open(file);
                epubId = source.id();
            } catch (IOException error) {
                unreadableEpub = source.id();
                throw error;
            }
        }
        return TextDocument.epubText(epub, number);
    }

    private void noteMissing(DocumentStore.Book source) {
        if (source.format() == DocumentStore.Format.PDF) missingPdfPages++;
        else unreadableParts++;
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
        return new Hit(book, section, block, start, end, matcher.group(), snippet, prefix.length() + start - from,
                prefix.length() + end - from);
    }
}
