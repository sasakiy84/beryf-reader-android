package com.sasakiy84.beryfreader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.Log;
import android.util.LruCache;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Renders the beginning of a document independently of its OCR and reading position. */
final class LibraryThumbnails {
    private static final int WIDTH = 360;
    private static final int HEIGHT = 480;
    private static final int INSET = 24;
    private static final int TEXT_LIMIT = 8_192;

    private final Context context;
    private final DocumentStore store;
    private final ExecutorService renderer = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> cache = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String id, Bitmap bitmap) { return bitmap.getByteCount(); }
    };

    LibraryThumbnails(Context context, DocumentStore store) {
        this.context = context;
        this.store = store;
    }

    void remove(String id) {
        synchronized (cache) {
            cache.remove(id);
        }
    }

    Future<?> load(DocumentStore.Book book, Consumer<Bitmap> display) {
        Bitmap thumbnail = cache.get(book.id());
        if (thumbnail != null) {
            display.accept(thumbnail);
            return null;
        }
        return renderer.submit(() -> {
            try {
                Bitmap image = cache.get(book.id());
                if (image == null) {
                    image = render(book);
                    if (image == null) return;
                    synchronized (cache) {
                        if (!store.contains(book.id())) {
                            image.recycle();
                            return;
                        }
                        cache.put(book.id(), image);
                    }
                }
                Bitmap ready = image;
                context.getMainExecutor().execute(() -> display.accept(ready));
            } catch (Exception | OutOfMemoryError error) {
                if (!Thread.currentThread().isInterrupted() && store.contains(book.id())) {
                    Log.w("BeryfReader", "Could not render the first page thumbnail", error);
                }
            }
        });
    }

    private Bitmap render(DocumentStore.Book book) throws IOException {
        File original = store.original(book);
        if (book.format() == DocumentStore.Format.PDF) return PdfPages.render(original, 0, HEIGHT);

        CharSequence content = book.format() == DocumentStore.Format.MD
                ? TextDocument.markdown(readBeginning(original))
                : TextDocument.epubPreview(EpubBook.open(original), context.getResources(),
                        WIDTH - INSET * 2, HEIGHT - INSET * 2, TEXT_LIMIT);
        if (content.length() == 0) return null;
        var paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(context.getColor(R.color.beryf_ink));
        paint.setTextSize(20);
        var page = StaticLayout.Builder.obtain(content, 0, content.length(), paint, WIDTH - INSET * 2)
                .setIncludePad(false).setLineSpacing(3, 1.1f).setMaxLines(24).build();
        Bitmap image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.WHITE);
        var canvas = new Canvas(image);
        canvas.clipRect(INSET, INSET, WIDTH - INSET, HEIGHT - INSET);
        canvas.translate(INSET, INSET);
        page.draw(canvas);
        return image;
    }

    private static String readBeginning(File file) throws IOException {
        try (var reader = Files.newBufferedReader(file.toPath())) {
            char[] prefix = new char[TEXT_LIMIT];
            int length = 0;
            while (length < prefix.length) {
                int read = reader.read(prefix, length, prefix.length - length);
                if (read < 0) break;
                length += read;
            }
            return new String(prefix, 0, length);
        }
    }
}
