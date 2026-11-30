package com.sasakiy84.beryfreader;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.pdf.PdfRenderer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ReaderApp extends Application {
    interface Listener {
        void bookChanged(DocumentStore.Book book);
        void bookRemoved(String id);
    }

    record LanStatus(boolean starting, String url, String message) {
        static final LanStatus IDLE = new LanStatus(false, null, "");
        static final LanStatus STARTING = new LanStatus(true, null, "");
        static final LanStatus START_FAILED = new LanStatus(false, null, "受け付けを開始できませんでした。");

        boolean isReceiving() { return starting || url != null; }
    }

    final ExecutorService ocrJobs = Executors.newSingleThreadExecutor();
    final ExecutorService indexJobs = Executors.newSingleThreadExecutor();
    final ExecutorService files = Executors.newFixedThreadPool(2);
    final ExecutorService searches = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean existingScheduled = new AtomicBoolean();
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private final Set<Runnable> lanListeners = new HashSet<>();
    private LanStatus lanStatus = LanStatus.IDLE;
    DocumentStore books;
    DocumentImports documentImports;
    LibraryThumbnails libraryThumbnails;
    SearchIndex searchIndex;
    SearchIndexer searchIndexer;

    @Override public void onCreate() {
        super.onCreate();
        books = new DocumentStore(this);
        documentImports = new DocumentImports(this);
        libraryThumbnails = new LibraryThumbnails(this, books);
        searchIndex = new SearchIndex(this);
        searchIndexer = new SearchIndexer(books, searchIndex);
    }

    void addListener(Listener listener) {
        listeners.add(listener);
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    void notifyBook(DocumentStore.Book book) {
        main.post(() -> {
            if (!books.contains(book.id())) return;
            for (Listener listener : listeners) listener.bookChanged(book);
        });
    }

    LanStatus lanStatus() { return lanStatus; }

    void addLanListener(Runnable listener) { lanListeners.add(listener); }

    void removeLanListener(Runnable listener) { lanListeners.remove(listener); }

    void updateLanStatus(LanStatus status) {
        if (lanStatus.equals(status)) return;
        lanStatus = status;
        for (Runnable listener : lanListeners) listener.run();
    }

    void imported(DocumentStore.Book book) {
        queueSearchIndex(book);
        if (book.format() == DocumentStore.Format.PDF) {
            DocumentJobService.enqueue(this, DocumentJobService.OCR, book.id(), false);
        }
        notifyBook(book);
    }

    void renameBook(String id, String title) throws IOException {
        DocumentStore.Book book = books.rename(id, title);
        queueSearchIndex(book);
        notifyBook(book);
    }

    void removeBook(String id) throws IOException {
        books.remove(id);
        libraryThumbnails.remove(id);
        try {
            searchIndexer.removeBook(id);
        } catch (RuntimeException error) {
            Log.w("BeryfReader", "Could not remove the search index for a deleted document", error);
            DocumentJobService.enqueue(this, DocumentJobService.SEARCH, id, false);
        }
        main.post(() -> {
            for (Listener listener : listeners) listener.bookRemoved(id);
            getSharedPreferences("reader", MODE_PRIVATE).edit()
                    .remove(id + ".section").remove(id + ".epubPage").remove(id + ".offset").apply();
        });
    }

    void scheduleExistingDocuments() {
        if (!existingScheduled.compareAndSet(false, true)) return;
        boolean searchScheduled = DocumentJobService.enqueue(this, DocumentJobService.SEARCH, null, false);
        boolean ocrScheduled = DocumentJobService.enqueue(this, DocumentJobService.OCR, null, false);
        if (!searchScheduled || !ocrScheduled) existingScheduled.set(false);
    }

    private void queueSearchIndex(DocumentStore.Book book) {
        DocumentJobService.enqueue(this, DocumentJobService.SEARCH, book.id(), false);
    }

    int completedPages(DocumentStore.Book book) {
        int lower = 0;
        int upper = book.sections();
        while (lower < upper) {
            int middle = lower + (upper - lower) / 2;
            if (books.pdfIndex(book, middle).isFile()) lower = middle + 1;
            else upper = middle;
        }
        return lower;
    }

    void retryOcr(DocumentStore.Book book) {
        DocumentJobService.enqueue(this, DocumentJobService.OCR, book.id(), true);
    }

    void recognizeBook(DocumentStore.Book book, boolean retry) {
        if (book.format() != DocumentStore.Format.PDF || !books.contains(book.id())) return;
        File marker = books.indexError(book);
        if (marker.exists() && !retry) return;
        boolean indexAvailable = refreshRecognizedText(book, -1);
        try {
            if (completedPages(book) == book.sections()) return;
            if (marker.exists() && !marker.delete()) throw new IOException("Cannot clear OCR error");
            notifyBook(book);
            try (OcrEngine engine = new OcrEngine(this); PdfRenderer renderer = PdfPages.open(books.original(book))) {
                for (int page = completedPages(book); page < book.sections(); page++) {
                    checkCancelled();
                    if (!books.contains(book.id())) return;
                    Bitmap image = PdfPages.render(renderer, page, 2200);
                    try {
                        var lines = engine.read(image);
                        checkCancelled();
                        if (!books.savePdfPage(book, page, image, lines)) return;
                    } finally {
                        image.recycle();
                    }
                    notifyBook(book);
                    if (indexAvailable) indexAvailable = refreshRecognizedText(book, page);
                }
            }
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (Exception | OutOfMemoryError error) {
            checkCancelled();
            if (!books.contains(book.id())) return;
            Log.e("BeryfReader", "Could not index PDF pages", error);
            try {
                books.markOcrFailed(book);
            } catch (IOException writeError) {
                Log.e("BeryfReader", "Could not persist OCR status", writeError);
            }
        } finally {
            if (books.contains(book.id())) {
                if (!indexAvailable && !Thread.currentThread().isInterrupted()) queueSearchIndex(book);
                notifyBook(book);
            }
        }
    }

    private boolean refreshRecognizedText(DocumentStore.Book book, int page) {
        try {
            if (page < 0) searchIndexer.refreshBook(book);
            else searchIndexer.refreshPage(book, page);
            return true;
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException | OutOfMemoryError error) {
            Log.w("BeryfReader", "Could not update searchable OCR text", error);
            return false;
        }
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }
}
