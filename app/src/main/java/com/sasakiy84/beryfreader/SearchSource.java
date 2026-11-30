package com.sasakiy84.beryfreader;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.util.List;

final class SearchSource {
    private static final String EPUB_REVISION = "epub-pages-3:";

    private final DocumentStore store;
    final DocumentStore.Book book;
    private EpubPages epub;
    private IOException epubError;
    private int epubPageCount;

    SearchSource(DocumentStore store, DocumentStore.Book book) {
        this.store = store;
        this.book = book;
    }

    File file(int section) {
        if (section < 0) return null;
        return book.format() == DocumentStore.Format.PDF ? store.readablePdfIndex(book, section) : store.original(book);
    }

    String revision(File file) {
        if (file == null) return book.title();
        return switch (book.format()) {
            case PDF -> "pdf-text-2:" + originalRevision(file);
            case EPUB -> EPUB_REVISION + originalRevision(file) + ":" + epubPageCount;
            case MD -> originalRevision(file);
        };
    }

    int sections(String firstPageRevision) {
        if (book.format() != DocumentStore.Format.EPUB) return book.sections();
        if (epubPageCount > 0) return epubPageCount;
        // A current index already knows the page count, so search can skip opening the EPUB.
        File file = store.original(book);
        String prefix = EPUB_REVISION + originalRevision(file) + ":";
        if (firstPageRevision != null && firstPageRevision.startsWith(prefix)) {
            try {
                int cached = Integer.parseInt(firstPageRevision.substring(prefix.length()));
                if (cached >= book.sections()) {
                    epubPageCount = cached;
                    return cached;
                }
            } catch (NumberFormatException ignored) {}
        }
        try {
            return epub(file).count();
        } catch (IOException error) {
            return book.sections();
        }
    }

    private static String originalRevision(File file) {
        return file.getName() + ":" + file.lastModified() + ":" + file.length();
    }

    List<String> read(int section, File file) throws IOException, JSONException {
        if (section < 0) return List.of(book.title());
        return switch (book.format()) {
            case MD -> List.of(TextDocument.markdown(DocumentStore.readUtf8(file)).toString());
            case EPUB -> List.of(TextDocument.epubText(epub(file), section));
            case PDF -> PdfText.blocks(PdfPages.read(file)).stream()
                    .map(part -> PdfText.reflow(part.text(), null).toString()).toList();
        };
    }

    private EpubPages epub(File file) throws IOException {
        if (epubError != null) throw epubError;
        if (epub == null) {
            try {
                epub = EpubPages.open(EpubBook.open(file));
                epubPageCount = epub.count();
            } catch (IOException error) {
                epubError = error;
                throw error;
            }
        }
        return epub;
    }

    boolean unreadableEpub() { return epubError != null; }
}
