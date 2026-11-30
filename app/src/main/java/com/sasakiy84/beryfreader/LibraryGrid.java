package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.function.Consumer;

@SuppressLint("ViewConstructor")
final class LibraryGrid extends GridView {
    private static final int COLUMN_WIDTH = 145;
    private final ReaderApp app;
    private final List<DocumentStore.Book> books;
    private final Map<String, Integer> positions = new HashMap<>();
    private final Consumer<DocumentStore.Book> open;
    private final Consumer<String> editBook;
    private final java.text.DateFormat dateFormat;
    private final java.text.DateFormat timeFormat;

    LibraryGrid(Context context, ReaderApp app, List<DocumentStore.Book> books,
            Consumer<DocumentStore.Book> open, Consumer<String> editBook) {
        super(context);
        this.app = app;
        this.books = books;
        this.open = open;
        this.editBook = editBook;
        dateFormat = DateFormat.getDateFormat(context);
        timeFormat = DateFormat.getTimeFormat(context);
        for (int i = 0; i < books.size(); i++) positions.put(books.get(i).id(), i);

        setPadding(dp(context, 22), dp(context, 6), dp(context, 22), dp(context, 18));
        setClipToPadding(false);
        setNumColumns(AUTO_FIT);
        setColumnWidth(dp(context, COLUMN_WIDTH));
        setStretchMode(STRETCH_COLUMN_WIDTH);
        setHorizontalSpacing(dp(context, 16));
        setVerticalSpacing(dp(context, 18));
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        setAdapter(new Books());
        setRecyclerListener(view -> ((Tile) view).unbind());
    }

    boolean updateBook(DocumentStore.Book updated) {
        Integer position = positions.get(updated.id());
        if (position == null) return false;
        DocumentStore.Book book = books.get(position);
        if (!book.title().equals(updated.title())) {
            DocumentStore.Book current = app.books.find(updated.id());
            if (current != null) {
                book = current;
                books.set(position, book);
            }
        }
        View child = getChildAt(position - getFirstVisiblePosition());
        if (child instanceof Tile tile && book.id().equals(tile.bookId)) tile.updateDetails(book);
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        for (int i = 0; i < getChildCount(); i++) ((Tile) getChildAt(i)).unbind();
        super.onDetachedFromWindow();
    }

    private String summary(DocumentStore.Book book) {
        return switch (book.format()) {
            case MD -> "Markdown";
            case EPUB -> "EPUB · " + book.sections() + " 章";
            case PDF -> {
                int finished = app.completedPages(book);
                if (finished == book.sections()) yield "PDF · " + book.sections() + " ページ";
                String stage = app.books.indexError(book).isFile() ? "OCR 失敗" : "OCR";
                yield "PDF · " + stage + " " + finished + "/" + book.sections();
            }
        };
    }

    private final class Books extends BaseAdapter {
        @Override public int getCount() { return books.size(); }
        @Override public DocumentStore.Book getItem(int position) { return books.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            Tile tile = convertView instanceof Tile existing ? existing : new Tile();
            tile.bind(getItem(position));
            return tile;
        }
    }

    private final class Tile extends LinearLayout {
        private final FrameLayout sheet;
        private final ImageView preview;
        private final TextView placeholder;
        private final TextView title;
        private final TextView details;
        private final TextView added;
        private final ImageButton edit;
        private Future<?> request;
        private String bookId;

        Tile() {
            super(LibraryGrid.this.getContext());
            Context context = getContext();
            setOrientation(VERTICAL);
            clickable(this, android.R.color.transparent);
            setFocusable(true);
            setOnClickListener(view -> {
                DocumentStore.Book current = app.books.find(bookId);
                if (current != null) open.accept(current);
            });

            sheet = new FrameLayout(context);
            sheet.setBackground(surface(context, android.R.color.white, STROKE));
            int border = dp(context, 1);
            sheet.setPadding(border, border, border, border);
            sheet.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            preview = new ImageView(context);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            sheet.addView(preview, new FrameLayout.LayoutParams(-1, -1));
            placeholder = text(context, "", 13, MUTED);
            placeholder.setGravity(Gravity.CENTER);
            sheet.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
            addView(sheet);
            gap(this, 4);

            LinearLayout heading = new LinearLayout(context);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            title = label(context, "", 16, INK);
            title.setLines(2);
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setEllipsize(TextUtils.TruncateAt.END);
            heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            edit = iconButton(context, R.drawable.ic_reader_edit, "", () -> {
                if (bookId != null) editBook.accept(bookId);
            });
            edit.setTooltipText("資料を編集");
            heading.addView(edit);
            addView(heading);
            details = text(context, "", 12, MUTED);
            details.setSingleLine();
            details.setEllipsize(TextUtils.TruncateAt.END);
            addView(details);
            gap(this, 2);
            added = text(context, "", 12, MUTED);
            added.setLines(2);
            added.setEllipsize(TextUtils.TruncateAt.END);
            addView(added);
        }

        void bind(DocumentStore.Book book) {
            int width = getColumnWidth();
            if (width <= 0) width = dp(getContext(), COLUMN_WIDTH);
            int height = width * 4 / 3;
            if (sheet.getLayoutParams().height != height) {
                sheet.setLayoutParams(new LinearLayout.LayoutParams(-1, height));
            }
            updateDetails(book);
            Date date = new Date(book.added());
            added.setText(getContext().getString(R.string.library_imported_at, dateFormat.format(date), timeFormat.format(date)));
            if (book.id().equals(bookId)) return;
            unbind();
            bookId = book.id();
            placeholder.setText(book.format().label());
            placeholder.setVisibility(VISIBLE);
            request = app.libraryThumbnails.load(book, image -> {
                if (book.id().equals(bookId)) {
                    preview.setImageBitmap(image);
                    placeholder.setVisibility(GONE);
                }
            });
        }

        void updateDetails(DocumentStore.Book book) {
            title.setText(book.title());
            details.setText(summary(book));
            edit.setContentDescription(getContext().getString(R.string.library_edit_book, book.title()));
        }

        void unbind() {
            bookId = null;
            if (request != null) request.cancel(true);
            request = null;
            preview.setImageDrawable(null);
        }
    }
}
