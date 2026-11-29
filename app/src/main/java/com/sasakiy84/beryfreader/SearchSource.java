package com.sasakiy84.beryfreader;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.util.List;

final class SearchSource {
    private final DocumentStore store;
    final DocumentStore.Book book;
    private EpubBook epub;
    private IOException epubError;

    SearchSource(DocumentStore store, DocumentStore.Book book) {
        this.store = store;
        this.book = book;
    }

    File file(int section) {
        if (section < 0) return null;
        return book.format() == DocumentStore.Format.PDF ? store.readablePdfIndex(book, section) : store.original(book);
    }

    String revision(File file) {
        return file == null ? book.title() : file.getName() + ":" + file.lastModified() + ":" + file.length();
    }

    List<String> read(int section, File file) throws IOException, JSONException {
        if (section < 0) return List.of(book.title());
        return switch (book.format()) {
            case MD -> List.of(TextDocument.markdown(DocumentStore.readUtf8(file)).toString());
            case EPUB -> List.of(TextDocument.epubText(epub(file), section));
            case PDF -> PdfText.blocks(PdfPages.read(file)).stream().filter(part -> part.image() == null)
                    .map(part -> PdfText.reflow(part.text(), null).toString()).toList();
        };
    }

    private EpubBook epub(File file) throws IOException {
        if (epubError != null) throw epubError;
        if (epub == null) {
            try {
                epub = EpubBook.open(file);
            } catch (IOException error) {
                epubError = error;
                throw error;
            }
        }
        return epub;
    }

    boolean unreadableEpub() { return epubError != null; }
}
