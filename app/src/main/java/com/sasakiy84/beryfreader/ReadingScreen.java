package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.net.Uri;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.URLSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

final class ReadingScreen {
    private final Activity context;
    private final ReaderApp app;
    private final SharedPreferences preferences;
    private final DocumentStore.Book book;
    private final int fontSize;
    private final LinearLayout root;
    private final LinearLayout body;
    private final FrameLayout content;
    private final TextView pageButton;
    private final TextView previous;
    private final TextView next;
    private TextView modeButton;
    private TextView modeHint;

    private ScrollView pdfScroll;
    private TextView pdfText;
    private TextView pdfStatus;
    private TextView originalFallback;
    private TextView retry;
    private List<PdfPages.Line> lines;
    private int pdfLoadSection = -1;

    private LinearLayout originalPanel;
    private TextView originalStatus;
    private OriginalPageView originalView;
    private RectF selectedBox;
    private int originalRequest;
    private boolean originalMode;

    private EpubBook epubBook;
    private ScrollView documentScroll;
    private int documentRequest;
    private int section;
    private int restoredOffset;
    private boolean active = true;

    ReadingScreen(Activity context, ReaderApp app, SharedPreferences preferences, DocumentStore.Book book,
            int fontSize, Runnable goBack) {
        this.context = context;
        this.app = app;
        this.preferences = preferences;
        this.book = book;
        this.fontSize = fontSize;

        root = column(context);
        root.setBackgroundResource(PAPER);
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        header.addView(button(context, "一覧", false, goBack));
        TextView title = label(context, book.title(), 17, INK);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(context, 12), 0, dp(context, 8), 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (isPdf()) {
            modeButton = button(context, "原本参照", false, this::toggleOriginalMode);
            header.addView(modeButton);
        }
        root.addView(header);
        if (isPdf()) {
            modeHint = text(context, "原本を表示する行をタップ", 13, GREEN);
            modeHint.setPadding(dp(context, 22), 0, dp(context, 22), dp(context, 3));
            modeHint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            modeHint.setVisibility(View.GONE);
            root.addView(modeHint);
        }

        body = column(context);
        content = new FrameLayout(context);
        body.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout footer = new LinearLayout(context);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 8));
        previous = button(context, "前へ", false, () -> showSection(section - 1, 0));
        next = button(context, "次へ", false, () -> showSection(section + 1, 0));
        pageButton = button(context, "", false, this::pickSection);
        footer.addView(previous);
        LinearLayout.LayoutParams pageLayout = new LinearLayout.LayoutParams(0, -2, 1);
        pageLayout.setMargins(dp(context, 8), 0, dp(context, 8), 0);
        footer.addView(pageButton, pageLayout);
        footer.addView(next);
        if (book.sections() > 1) root.addView(footer);

        int stored = preferences.getInt(book.id() + ".section", 0);
        int initial = Math.min(book.sections() - 1, Math.max(0, stored));
        showSection(initial, preferences.getInt(book.id() + ".offset", 0));
    }

    View view() {
        return root;
    }

    String bookId() {
        return book.id();
    }

    private boolean isPdf() {
        return book.format() == DocumentStore.Format.PDF;
    }

    void changed(DocumentStore.Book updated) {
        if (active && isPdf() && updated.id().equals(book.id())) checkPdfIndex();
    }

    boolean handleBack() {
        if (originalMode) {
            toggleOriginalMode();
            return true;
        }
        return false;
    }

    void savePosition() {
        View readingView = pdfScroll != null ? pdfScroll : documentScroll;
        int offset = readingView == null ? restoredOffset : readingView.getScrollY();
        if (restoredOffset > 0 && offset == 0) offset = restoredOffset;
        preferences.edit().putInt(book.id() + ".section", section)
                .putInt(book.id() + ".offset", offset).apply();
    }

    void dispose() {
        savePosition();
        active = false;
        closeOriginal();
    }

    private void showSection(int index, int scrollOffset) {
        if (index < 0 || index >= book.sections()) return;
        section = index;
        restoredOffset = Math.max(0, scrollOffset);
        preferences.edit().putInt(book.id() + ".section", section)
                .putInt(book.id() + ".offset", restoredOffset).apply();
        previous.setEnabled(section > 0);
        previous.setAlpha(previous.isEnabled() ? 1f : 0.45f);
        next.setEnabled(section + 1 < book.sections());
        next.setAlpha(next.isEnabled() ? 1f : 0.45f);
        pageButton.setText(context.getString(R.string.page_position, section + 1, book.sections()));
        pageButton.setContentDescription((section + 1) + " / " + book.sections() + "。移動先を入力");

        closeOriginal();
        documentScroll = null;
        content.removeAllViews();
        if (isPdf()) buildPdf();
        else loadDocument(index);
    }

    private void pickSection() {
        EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(section + 1));
        input.setSelectAllOnFocus(true);
        FrameLayout frame = new FrameLayout(context);
        frame.setPadding(dp(context, 24), dp(context, 6), dp(context, 24), 0);
        frame.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle((isPdf() ? "ページ" : "章") + "に移動")
                .setView(frame).setNegativeButton("キャンセル", null)
                .setPositiveButton("移動", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                int position = Integer.parseInt(input.getText().toString());
                if (position >= 1 && position <= book.sections()) {
                    dialog.dismiss();
                    showSection(position - 1, 0);
                    return;
                }
            } catch (NumberFormatException ignoredNumber) {}
            input.setError("1〜" + book.sections() + " を入力してください。");
        }));
        dialog.show();
        input.requestFocus();
    }

    private void buildPdf() {
        lines = null;
        pdfLoadSection = -1;
        pdfScroll = new ScrollView(context);
        pdfScroll.setFillViewport(true);
        LinearLayout page = column(context);
        page.setPadding(dp(context, 22), dp(context, 14), dp(context, 22), dp(context, 32));
        pdfText = text(context, "", fontSize, INK);
        pdfText.setLineSpacing(dp(context, 7), 1.12f);
        pdfText.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_HIGH_QUALITY);
        pdfText.setHighlightColor(context.getColor(R.color.beryf_selection));
        page.addView(pdfText);
        pdfStatus = text(context, "", 15, MUTED);
        pdfStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(pdfStatus);
        originalFallback = button(context, "このページの原本を開く", false, () -> {
            if (!originalMode) toggleOriginalMode();
            showOriginal(null);
        });
        LinearLayout.LayoutParams fallbackLayout = new LinearLayout.LayoutParams(-2, -2);
        fallbackLayout.topMargin = dp(context, 12);
        page.addView(originalFallback, fallbackLayout);
        retry = button(context, "OCR を再試行", false, () -> app.index(book));
        LinearLayout.LayoutParams retryLayout = new LinearLayout.LayoutParams(-2, -2);
        retryLayout.topMargin = dp(context, 8);
        page.addView(retry, retryLayout);
        pdfScroll.addView(page);
        content.addView(pdfScroll, new FrameLayout.LayoutParams(-1, -1));
        checkPdfIndex();
    }

    private void checkPdfIndex() {
        if (lines != null) return;
        int index = section;
        var file = app.books.pdfIndex(book, index);
        boolean failed = app.books.indexError(book).isFile();
        originalFallback.setVisibility(View.VISIBLE);
        retry.setVisibility(failed ? View.VISIBLE : View.GONE);
        pdfStatus.setVisibility(View.VISIBLE);
        if (!file.isFile()) {
            int completed = app.completedPages(book);
            pdfStatus.setText(failed ? "本文を認識できませんでした。" : "認識済み " + completed + " / " + book.sections() + " ページ");
            return;
        }
        if (pdfLoadSection == index) return;
        pdfLoadSection = index;
        pdfStatus.setText("本文を読み込んでいます…");
        ScrollView current = pdfScroll;
        app.files.execute(() -> {
            List<PdfPages.Line> loaded;
            try {
                loaded = PdfPages.read(file);
            } catch (Exception error) {
                Log.e("BeryfReader", "Could not load the OCR index", error);
                loaded = List.of();
            }
            List<PdfPages.Line> result = loaded;
            context.runOnUiThread(() -> {
                if (!active || section != index || current != pdfScroll) return;
                lines = result;
                updatePdfText();
                restoreScroll(current);
            });
        });
    }

    private void updatePdfText() {
        if (lines == null) return;
        if (originalMode) {
            pdfText.setTextIsSelectable(false);
            pdfText.setMovementMethod(LinkMovementMethod.getInstance());
        } else {
            pdfText.setMovementMethod(null);
            pdfText.setTextIsSelectable(true);
        }
        CharSequence reflowed = PdfText.reflow(lines, originalMode ? this::showOriginal : null);
        pdfText.setText(reflowed);
        boolean empty = reflowed.length() == 0;
        pdfStatus.setText("認識できる本文がありません。");
        pdfStatus.setVisibility(empty ? View.VISIBLE : View.GONE);
        originalFallback.setVisibility(empty ? View.VISIBLE : View.GONE);
        retry.setVisibility(View.GONE);
    }

    private void toggleOriginalMode() {
        originalMode = !originalMode;
        modeButton.setText(originalMode ? "通常モード" : "原本参照");
        modeButton.setContentDescription(originalMode ? "通常モードに戻る" : "原本参照モードに切り替える");
        if (!originalMode) closeOriginal();
        modeHint.setVisibility(originalMode ? View.VISIBLE : View.GONE);
        updatePdfText();
    }

    private void showOriginal(RectF box) {
        selectedBox = box;
        if (originalPanel != null) {
            if (originalView.hasPage()) originalView.setHighlight(box);
            return;
        }
        modeHint.setVisibility(View.GONE);
        originalPanel = column(context);
        originalPanel.setBackgroundResource(CARD);
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(context, 12), 0, dp(context, 12), 0);
        TextView handle = label(context, "原本  •  " + (section + 1) + " ページ", 14, INK);
        handle.setContentDescription("原本。上下にドラッグして高さを調整");
        handle.setGravity(Gravity.CENTER_VERTICAL);
        handle.setMinHeight(dp(context, 48));
        header.addView(handle, new LinearLayout.LayoutParams(0, -2, 1));
        installPanelDrag(handle);
        header.addView(button(context, "閉じる", false, this::closeOriginal));
        originalPanel.addView(header);

        FrameLayout frame = new FrameLayout(context);
        originalView = new OriginalPageView(context);
        frame.addView(originalView, new FrameLayout.LayoutParams(-1, -1));
        originalStatus = text(context, "原本を開いています…", 15, MUTED);
        originalStatus.setGravity(Gravity.CENTER);
        frame.addView(originalStatus, new FrameLayout.LayoutParams(-1, -1));
        originalPanel.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
        int initialHeight = Math.min(maxPanelHeight(), Math.max(dp(context, 144), Math.round(body.getHeight() * 0.47f)));
        body.addView(originalPanel, new LinearLayout.LayoutParams(-1, initialHeight));

        int id = ++originalRequest;
        int index = section;
        app.files.execute(() -> {
            Bitmap image = null;
            try {
                image = PdfPages.render(app.books.original(book), index, 2600);
            } catch (Exception | OutOfMemoryError error) {
                Log.e("BeryfReader", "Could not display PDF original", error);
            }
            Bitmap result = image;
            context.runOnUiThread(() -> {
                if (!active || id != originalRequest || originalPanel == null) {
                    if (result != null) result.recycle();
                    return;
                }
                if (result == null) {
                    originalStatus.setText("原本の画像を表示できませんでした。");
                    return;
                }
                originalStatus.setVisibility(View.GONE);
                originalView.setPage(result, selectedBox);
            });
        });
    }

    private void installPanelDrag(TextView handle) {
        handle.setFocusable(true);
        handle.setOnClickListener(view -> {
            if (originalPanel != null) resizePanel(originalPanel.getHeight() < maxPanelHeight() - dp(context, 24)
                    ? maxPanelHeight() : Math.min(maxPanelHeight(), Math.round(body.getHeight() * 0.47f)));
        });
        handle.setOnTouchListener(new View.OnTouchListener() {
            private float startY;
            private int height;
            private boolean dragged;

            @Override public boolean onTouch(View view, MotionEvent event) {
                if (originalPanel == null) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        startY = event.getRawY();
                        height = originalPanel.getHeight();
                        dragged = false;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        int delta = Math.round(startY - event.getRawY());
                        if (Math.abs(delta) > dp(context, 6)) dragged = true;
                        if (dragged) resizePanel(height + delta);
                    }
                    case MotionEvent.ACTION_UP -> {
                        if (!dragged) view.performClick();
                        else if (originalPanel.getLayoutParams().height <= dp(context, 100)) closeOriginal();
                    }
                    case MotionEvent.ACTION_CANCEL -> resizePanel(height);
                    default -> {}
                }
                return true;
            }
        });
    }

    private void resizePanel(int height) {
        if (originalPanel == null) return;
        android.view.ViewGroup.LayoutParams layout = originalPanel.getLayoutParams();
        layout.height = Math.min(maxPanelHeight(), Math.max(dp(context, 48), height));
        originalPanel.setLayoutParams(layout);
    }

    private int maxPanelHeight() {
        return Math.max(dp(context, 48), Math.round(body.getHeight() * 0.78f));
    }

    private void closeOriginal() {
        originalRequest++;
        if (originalPanel == null) return;
        originalView.setPage(null, null);
        body.removeView(originalPanel);
        originalPanel = null;
        originalView = null;
        originalStatus = null;
        selectedBox = null;
        modeHint.setVisibility(originalMode ? View.VISIBLE : View.GONE);
    }

    private void loadDocument(int index) {
        TextView status = text(context, "本文を読み込んでいます…", 15, MUTED);
        status.setGravity(Gravity.CENTER);
        content.addView(status, new FrameLayout.LayoutParams(-1, -1));
        int id = ++documentRequest;
        EpubBook cached = epubBook;
        int availableWidth = context.getResources().getDisplayMetrics().widthPixels - dp(context, 44);
        app.files.execute(() -> {
            try {
                if (book.format() == DocumentStore.Format.MD) {
                    String markdown = DocumentStore.readUtf8(app.books.original(book));
                    SpannableStringBuilder formatted = TextDocument.markdown(markdown);
                    context.runOnUiThread(() -> displayDocument(id, index, null, formatted));
                } else {
                    EpubBook epub = cached == null ? EpubBook.open(app.books.original(book)) : cached;
                    SpannableStringBuilder formatted = TextDocument.epub(epub, index,
                            context.getResources(), availableWidth);
                    context.runOnUiThread(() -> displayDocument(id, index, epub, formatted));
                }
            } catch (Exception | OutOfMemoryError error) {
                Log.e("BeryfReader", "Could not display book section", error);
                context.runOnUiThread(() -> {
                    if (active && id == documentRequest) status.setText("本文を表示できませんでした。");
                });
            }
        });
    }

    private void displayDocument(int id, int index, EpubBook epub, SpannableStringBuilder formatted) {
        if (!active || id != documentRequest) return;
        epubBook = epub;
        for (URLSpan link : formatted.getSpans(0, formatted.length(), URLSpan.class)) {
            int start = formatted.getSpanStart(link);
            int end = formatted.getSpanEnd(link);
            formatted.removeSpan(link);
            formatted.setSpan(new ClickableSpan() {
                @Override public void onClick(View widget) {
                    openLink(epub, index, link.getURL());
                }
            }, start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        content.removeAllViews();
        documentScroll = new ScrollView(context);
        TextView page = text(context, formatted.length() == 0 ? "本文がありません。" : formatted, fontSize, INK);
        page.setLineSpacing(dp(context, 6), 1.1f);
        page.setTextIsSelectable(true);
        page.setHighlightColor(context.getColor(R.color.beryf_selection));
        page.setLinkTextColor(context.getColor(GREEN));
        if (formatted.getSpans(0, formatted.length(), ClickableSpan.class).length > 0) {
            page.setMovementMethod(LinkMovementMethod.getInstance());
        }
        page.setPadding(dp(context, 22), dp(context, 16), dp(context, 22), dp(context, 32));
        documentScroll.addView(page);
        content.addView(documentScroll, new FrameLayout.LayoutParams(-1, -1));
        restoreScroll(documentScroll);
    }

    private void openLink(EpubBook epub, int index, String href) {
        if (epub != null) {
            String path = EpubBook.resolve(epub.chapters().get(index), href);
            int chapter = path == null ? -1 : epub.chapters().indexOf(path);
            if (chapter >= 0) {
                if (chapter != section) showSection(chapter, 0);
                return;
            }
        }
        Uri uri = Uri.parse(href);
        if ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) {
            try {
                context.startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (ActivityNotFoundException ignored) {}
        }
    }

    private void restoreScroll(View view) {
        int offset = restoredOffset;
        restoredOffset = 0;
        if (offset > 0) view.post(() -> view.scrollTo(0, offset));
    }
}
