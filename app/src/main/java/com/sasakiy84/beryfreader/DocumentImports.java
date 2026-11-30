package com.sasakiy84.beryfreader;

import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Serializes device and share imports while their activity can be recreated. */
final class DocumentImports {
    record Status(boolean running, String message) {}

    private final ReaderApp app;
    private final ExecutorService queue = Executors.newSingleThreadExecutor();
    private final Set<Runnable> listeners = new HashSet<>();
    private final List<String> failures = new ArrayList<>();
    private int pending;
    private int imported;
    private Status status = new Status(false, "");

    DocumentImports(ReaderApp app) { this.app = app; }

    Status status() { return status; }

    void addListener(Runnable listener) { listeners.add(listener); }

    void removeListener(Runnable listener) { listeners.remove(listener); }

    void enqueue(List<Uri> documents, String mimeHint) {
        if (documents.isEmpty()) return;
        if (pending++ == 0) {
            imported = 0;
            failures.clear();
            publish(new Status(true, "取り込み中…"));
        }
        queue.execute(() -> importBatch(documents, mimeHint));
    }

    private void importBatch(List<Uri> documents, String mimeHint) {
        var failed = new ArrayList<String>();
        int count = 0;
        for (Uri uri : documents) {
            String name = "選択したファイル";
            DocumentStore.Book saved = null;
            try {
                name = displayName(uri, mimeHint);
                try (var input = app.getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("ファイルを開けませんでした。");
                    saved = app.books.add(name, input);
                }
            } catch (IOException | RuntimeException error) {
                Log.e("BeryfReader", "Could not import a document", error);
                if (saved == null) failed.add(name);
            }
            if (saved != null) {
                app.imported(saved);
                count++;
            }
        }
        int successful = count;
        app.getMainExecutor().execute(() -> completed(successful, failed));
    }

    private void completed(int count, List<String> failed) {
        imported += count;
        failures.addAll(failed);
        if (--pending != 0) return;
        String message = imported + " 件取り込みました。";
        if (!failures.isEmpty()) message += "\n取り込めなかったファイル  " + String.join("、", failures);
        publish(new Status(false, message));
    }

    private void publish(Status updated) {
        status = updated;
        for (Runnable listener : listeners) listener.run();
    }

    private String displayName(Uri uri, String mimeHint) throws IOException {
        var resolver = app.getContentResolver();
        String name = null;
        try (var cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) name = cursor.getString(column);
            }
        } catch (UnsupportedOperationException | IllegalArgumentException ignored) {
            // Some share providers can open a stream without exposing metadata.
        }
        if (name == null || name.isBlank()) name = nameFromPath(uri);
        if (name != null && name.lastIndexOf('.') >= 0) return name;
        String suffix = suffixForMime(resolver.getType(uri));
        if (suffix == null) suffix = suffixForMime(mimeHint);
        if (suffix != null) return (name == null ? "取り込んだ書類" : name) + suffix;
        if (name != null) return name;
        throw new IOException("ファイル名が見つかりません。");
    }

    private static String nameFromPath(Uri uri) {
        String path = uri.getLastPathSegment();
        if (path == null) return null;
        String name = path.substring(path.lastIndexOf('/') + 1);
        try {
            DocumentStore.Format.fromName(name);
            return name;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String suffixForMime(String mime) {
        return switch (String.valueOf(mime)) {
            case "application/pdf" -> ".pdf";
            case "application/epub+zip" -> ".epub";
            case "text/markdown", "text/x-markdown" -> ".md";
            default -> null;
        };
    }
}
