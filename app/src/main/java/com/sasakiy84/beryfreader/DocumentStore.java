package com.sasakiy84.beryfreader;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Stores originals and page indexes in app-private storage. */
final class DocumentStore {
    static final long MAX_IMPORT_BYTES = 250L * 1024 * 1024;
    static final int MAX_MARKDOWN_BYTES = 8 * 1024 * 1024;
    static final int MAX_TITLE_LENGTH = 240;
    private static final Pattern BOOK_ID = Pattern.compile("[a-f0-9-]{36}");

    enum Format {
        PDF, EPUB, MD;

        static Format fromName(String name) throws IOException {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".pdf")) return PDF;
            if (lower.endsWith(".epub")) return EPUB;
            if (lower.endsWith(".md") || lower.endsWith(".markdown")) return MD;
            throw new IOException("PDF・EPUB・Markdown を選んでください。");
        }

        long maxBytes() {
            return this == MD ? MAX_MARKDOWN_BYTES : MAX_IMPORT_BYTES;
        }

        String label() {
            return this == MD ? "Markdown" : name();
        }
    }

    record Book(String id, String title, Format format, int sections, long added) {}

    private final File root;

    DocumentStore(Context context) {
        root = new File(context.getFilesDir(), "library");
        File[] unfinished = root.listFiles(file -> file.isDirectory() && file.getName().matches("\\.[a-f0-9-]{36}"));
        if (unfinished != null) {
            for (File folder : unfinished) discardStaging(folder);
        }
    }

    List<Book> list() {
        File[] folders = root.listFiles(file -> file.isDirectory() && !file.getName().startsWith("."));
        List<Book> books = new ArrayList<>();
        if (folders != null) {
            for (File folder : folders) {
                Book book = find(folder.getName());
                if (book != null) books.add(book);
            }
        }
        books.sort(Comparator.comparingLong(Book::added).reversed().thenComparing(Book::title));
        return books;
    }

    Book find(String id) {
        if (!validId(id)) return null;
        try {
            return readBook(id, new JSONObject(readUtf8(metadata(id))));
        } catch (IOException | JSONException | IllegalArgumentException error) {
            return null;
        }
    }

    boolean contains(String id) {
        return validId(id) && metadata(id).isFile();
    }

    synchronized Book rename(String id, String title) throws IOException {
        if (!validId(id)) throw new IOException("Invalid document ID");
        if (title.isBlank() || title.length() > MAX_TITLE_LENGTH) throw new IllegalArgumentException("Invalid title");
        File file = metadata(id);
        try {
            var info = new JSONObject(readUtf8(file));
            Book book = readBook(id, info);
            if (book.title().equals(title)) return book;
            writeAtomic(file, info.put("title", title).toString());
            return new Book(id, title, book.format(), book.sections(), book.added());
        } catch (JSONException | IllegalArgumentException error) {
            throw new IOException("Could not update document metadata", error);
        }
    }

    void remove(String id) throws IOException {
        if (!validId(id)) throw new IOException("Invalid document ID");
        File staging = new File(root, "." + id);
        synchronized (this) {
            File folder = new File(root, id);
            if (!folder.exists()) return;
            // Hide the document in one move so any cleanup interruption cannot leave a partial book.
            Files.move(folder.toPath(), staging.toPath(), StandardCopyOption.ATOMIC_MOVE);
        }
        discardStaging(staging);
    }

    synchronized boolean savePdfPage(Book book, int section, Bitmap image, List<OcrLine> lines)
            throws IOException, JSONException {
        if (!contains(book.id())) return false;
        PdfPages.save(pdfIndex(book, section), image, lines);
        return true;
    }

    synchronized void markOcrFailed(Book book) throws IOException {
        if (contains(book.id())) writeAtomic(indexError(book), "failed");
    }

    private File metadata(String id) {
        return new File(root, id + "/book.json");
    }

    private static boolean validId(String id) {
        return id != null && BOOK_ID.matcher(id).matches();
    }

    private static void discardStaging(File staging) {
        File[] files = staging.listFiles();
        if (files != null) {
            for (File file : files) file.delete();
        }
        if (!staging.delete() && staging.exists()) Log.w("BeryfReader", "Could not remove temporary document files");
    }

    private static Book readBook(String id, JSONObject info) throws JSONException {
        return new Book(id, info.getString("title"), Format.valueOf(info.getString("format")),
                info.getInt("sections"), info.getLong("added"));
    }

    File original(Book book) {
        return new File(new File(root, book.id()), "original");
    }

    File pdfIndex(Book book, int section) {
        return new File(new File(root, book.id()), "pdf-layout-2-" + section + ".json");
    }

    File readablePdfIndex(Book book, int section) {
        File latest = pdfIndex(book, section);
        return latest.isFile() ? latest : new File(new File(root, book.id()), "pdf-" + section + ".json");
    }

    File indexError(Book book) {
        return new File(new File(root, book.id()), "pdf-layout-2-error");
    }

    Book add(String filename, InputStream input) throws IOException {
        Format format = Format.fromName(filename);
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory()) {
            throw new IOException("端末に書類を保存できません。");
        }

        String id = UUID.randomUUID().toString();
        File staging = new File(root, "." + id);
        if (!staging.mkdir()) throw new IOException("取り込みの準備ができませんでした。");
        File original = new File(staging, "original");
        File infoFile = new File(staging, "book.json");
        try {
            try (FileOutputStream output = new FileOutputStream(original)) {
                copyLimited(input, output, format.maxBytes());
            }

            String title = filename.substring(0, filename.lastIndexOf('.'))
                    .replaceAll("[\\p{Cc}\\p{Cf}]", " ").strip();
            if (title.isEmpty()) title = format.label();
            title = title.substring(0, Math.min(title.length(), MAX_TITLE_LENGTH));
            int sections = switch (format) {
                case PDF -> PdfPages.pageCount(original);
                case EPUB -> EpubBook.open(original).chapters().size();
                case MD -> {
                    readUtf8(original);
                    yield 1;
                }
            };

            long added = System.currentTimeMillis();
            JSONObject info = new JSONObject().put("title", title).put("format", format.name())
                    .put("sections", sections).put("added", added);
            Files.write(infoFile.toPath(), info.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(staging.toPath(), new File(root, id).toPath(), StandardCopyOption.ATOMIC_MOVE);
            return new Book(id, title, format, sections, added);
        } catch (JSONException error) {
            throw new IOException("書類の情報を保存できませんでした。", error);
        } finally {
            discardStaging(staging);
        }
    }

    private static void copyLimited(InputStream input, FileOutputStream output, long limit) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        for (int read; (read = input.read(buffer)) != -1; ) {
            total += read;
            if (total > limit) throw new IOException("ファイルのサイズが取り込み上限を超えています。");
            output.write(buffer, 0, read);
        }
        if (total == 0) throw new IOException("ファイルが空です。");
    }

    static void writeAtomic(File file, String content) throws IOException {
        AtomicFile atomic = new AtomicFile(file);
        FileOutputStream output = atomic.startWrite();
        try {
            output.write(content.getBytes(StandardCharsets.UTF_8));
            atomic.finishWrite(output);
        } catch (IOException error) {
            atomic.failWrite(output);
            throw error;
        }
    }

    static String readUtf8(File file) throws IOException {
        return StandardCharsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(Files.readAllBytes(file.toPath()))).toString();
    }
}
