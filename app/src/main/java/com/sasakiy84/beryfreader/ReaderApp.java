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
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ReaderApp extends Application {
    interface Listener {
        void bookChanged(DocumentStore.Book book);
    }

    record LanStatus(boolean starting, String url, String message) {
        static final LanStatus IDLE = new LanStatus(false, null, "");
        static final LanStatus STARTING = new LanStatus(true, null, "");
        static final LanStatus START_FAILED = new LanStatus(false, null, "受け付けを開始できませんでした。");

        boolean isReceiving() { return starting || url != null; }
    }

    private final ExecutorService recognition = Executors.newSingleThreadExecutor();
    final ExecutorService files = Executors.newFixedThreadPool(2);
    final ExecutorService searches = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> scheduled = new HashSet<>();
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private final Set<Runnable> lanListeners = new HashSet<>();
    private LanStatus lanStatus = LanStatus.IDLE;
    DocumentStore books;
    SearchIndex searchIndex;

    @Override public void onCreate() {
        super.onCreate();
        books = new DocumentStore(this);
        searchIndex = new SearchIndex(this);
        files.execute(() -> {
            for (DocumentStore.Book book : books.list()) {
                if (!books.indexError(book).exists()) index(book);
            }
        });
    }

    void addListener(Listener listener) {
        listeners.add(listener);
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    void notifyBook(DocumentStore.Book book) {
        main.post(() -> {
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
        notifyBook(book);
        index(book);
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

    void index(DocumentStore.Book book) {
        if (book.format() != DocumentStore.Format.PDF || completedPages(book) == book.sections()) return;
        synchronized (scheduled) {
            if (!scheduled.add(book.id())) return;
        }
        recognition.execute(() -> {
            try {
                File error = books.indexError(book);
                if (error.exists() && !error.delete()) throw new IOException("Cannot clear OCR error");
                notifyBook(book);
                indexRemainingPages(book);
            } catch (Exception | OutOfMemoryError error) {
                Log.e("BeryfReader", "Could not index PDF pages", error);
                try {
                    DocumentStore.writeAtomic(books.indexError(book), "failed");
                } catch (IOException writeError) {
                    Log.e("BeryfReader", "Could not persist OCR status", writeError);
                }
            } finally {
                synchronized (scheduled) {
                    scheduled.remove(book.id());
                }
                notifyBook(book);
            }
        });
    }

    private void indexRemainingPages(DocumentStore.Book book) throws Exception {
        try (OcrEngine engine = new OcrEngine(this); PdfRenderer renderer = PdfPages.open(books.original(book))) {
            for (int index = completedPages(book); index < book.sections(); index++) {
                Bitmap image = PdfPages.render(renderer, index, 2200);
                try {
                    PdfPages.save(books.pdfIndex(book, index), image, engine.read(image));
                } finally {
                    image.recycle();
                }
                notifyBook(book);
            }
        }
    }
}
