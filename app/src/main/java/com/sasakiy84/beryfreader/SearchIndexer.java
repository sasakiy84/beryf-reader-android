package com.sasakiy84.beryfreader;

import android.util.Log;

import org.json.JSONException;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;

final class SearchIndexer {
    private final DocumentStore store;
    private final SearchIndex index;

    SearchIndexer(DocumentStore store, SearchIndex index) {
        this.store = store;
        this.index = index;
    }

    void refreshBook(DocumentStore.Book book) {
        var source = new SearchSource(store, book);
        var indexed = index.revisions(book.id());
        for (int section = -1; section < book.sections(); section++) {
            refresh(source, section, indexed.get(section));
            if (source.unreadableEpub()) return;
        }
    }

    void refreshPage(DocumentStore.Book book, int section) {
        refresh(new SearchSource(store, book), section, null);
    }

    // The OCR and library jobs share a writer so an older layout cannot overwrite a newer one.
    private synchronized void refresh(SearchSource source, int section, String previous) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        var file = source.file(section);
        if (file != null && !file.isFile()) {
            if (previous != null) index.remove(source.book.id(), section);
            return;
        }
        String revision = source.revision(file);
        if (revision.equals(previous)) return;
        List<String> text;
        try {
            text = source.read(section, file);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (IOException | JSONException | RuntimeException | OutOfMemoryError error) {
            Log.w("BeryfReader", "Could not read a section for the search index", error);
            return;
        }
        if (revision.equals(source.revision(source.file(section)))) {
            index.replace(source.book.id(), section, revision, text);
        }
    }
}
