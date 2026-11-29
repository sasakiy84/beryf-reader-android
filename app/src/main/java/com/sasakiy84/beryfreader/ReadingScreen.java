package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.URLSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.ToggleButton;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;

final class ReadingScreen {
    private final Activity context;
    private final ReaderApp app;
    private final SharedPreferences preferences;
    private final DocumentStore.Book book;
    private final int fontSize;
    private final LinearLayout root;
    private final LinearLayout body;
    private final FrameLayout content;
    private TextView pageButton;
    private TextView previous;
    private TextView next;
    private ToggleButton modeButton;

    private ScrollView pdfScroll;
    private LinearLayout pdfPage;
    private final List<TextBlock> pdfText = new ArrayList<>();
    private TextView pdfStatus;
    private TextView retry;
    private File requestedIndex;
    private Future<?> pdfLoad;
    private boolean displayedIndex;

    private PdfDrawer drawer;
    private RectF selectedBox;
    private boolean originalMode;

    private EpubBook epubBook;
    private ScrollView documentScroll;
    private TextView documentText;
    private int documentRequest;
    private int section;
    private int restoredOffset;
    private boolean active = true;
    private String searchQuery = "";
    private DocumentSearch.Selection searchMatch;
    private boolean focusSearchMatch;
    private TextView highlightedText;
    private BackgroundColorSpan searchHighlight;

    private record TextBlock(TextView view, List<PdfPages.Line> lines) {}
    private record PdfBlock(List<PdfPages.Line> text, PdfPages.Line image, Bitmap preview) {}

    ReadingScreen(Activity context, ReaderApp app, SharedPreferences preferences, DocumentStore.Book book,
            int fontSize, DocumentSearch.Selection searchSelection, Runnable goBack) {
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
        header.addView(iconButton(context, R.drawable.ic_reader_back, "本棚に戻る", goBack));
        TextView title = label(context, book.title(), 17, INK);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(context, 12), 0, dp(context, 8), 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        var search = iconButton(context, R.drawable.ic_reader_search, "資料内検索", this::searchBook);
        if (isPdf()) ((LinearLayout.LayoutParams) search.getLayoutParams()).setMarginEnd(dp(context, 6));
        header.addView(search);
        if (isPdf()) {
            header.addView(iconButton(context, R.drawable.ic_reader_pages, "ページ一覧", this::pickSection));
            modeButton = new ToggleButton(context);
            String pdf = context.getString(R.string.pdf_mode);
            modeButton.setTextOn(pdf);
            modeButton.setTextOff(pdf);
            modeButton.setText(R.string.pdf_mode);
            modeButton.setTextSize(14);
            modeButton.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LinearLayout.LayoutParams toggleLayout = new LinearLayout.LayoutParams(dp(context, 54), dp(context, 48));
            toggleLayout.setMarginStart(dp(context, 6));
            modeButton.setLayoutParams(toggleLayout);
            updateToggleAppearance();
            modeButton.setOnCheckedChangeListener((button, checked) -> setOriginalMode(checked));
            header.addView(modeButton);
        }
        root.addView(header);

        body = column(context);
        content = new FrameLayout(context);
        body.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        if (!isPdf() && book.sections() > 1) {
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
            root.addView(footer);
        }

        int stored = preferences.getInt(book.id() + ".section", 0);
        int initial = Math.min(book.sections() - 1, Math.max(0, stored));
        int offset = preferences.getInt(book.id() + ".offset", 0);
        if (searchSelection != null) {
            searchQuery = searchSelection.query();
            int target = searchSelection.hit().section();
            if (target >= 0 && target < book.sections()) {
                searchMatch = searchSelection;
                focusSearchMatch = true;
                initial = target;
                offset = 0;
            }
        }
        showSection(initial, offset);
    }

    View view() {
        return root;
    }

    String bookId() {
        return book.id();
    }

    private void searchBook() {
        SearchDialog.show(context, app, book, searchQuery, this::showSearchMatch);
    }

    private void showSearchMatch(DocumentSearch.Selection selection) {
        searchQuery = selection.query();
        int target = selection.hit().section();
        if (target < 0) return;
        searchMatch = selection;
        focusSearchMatch = true;
        if (drawer != null && drawer.isExpanded()) drawer.collapse();
        if (target == section) highlightSearchMatch();
        else showSection(target, 0);
    }

    private void highlightSearchMatch() {
        clearSearchHighlight();
        if (searchMatch == null || searchMatch.hit().section() != section) return;
        DocumentSearch.Hit hit = searchMatch.hit();
        List<TextView> views = isPdf() ? pdfText.stream().map(TextBlock::view).toList()
                : documentText == null ? List.of() : List.of(documentText);
        if (hit.block() < views.size()) {
            TextView view = views.get(hit.block());
            CharSequence current = view.getText();
            if (hit.end() <= current.length() && JapaneseSearch.findTerm(
                    JapaneseSearch.fold(current.subSequence(hit.start(), hit.end())), hit.term()) >= 0) {
                showHighlight(view, new JapaneseSearch.Range(hit.start(), hit.end()));
                return;
            }
        }
        // A PDF's OCR index can be replaced between searching and opening the result.
        for (TextView view : views) {
            JapaneseSearch.Text current = new JapaneseSearch.Text(view.getText());
            int start = JapaneseSearch.findTerm(current.folded, hit.term());
            if (start >= 0) {
                showHighlight(view, current.originalRange(start, start + hit.term().length()));
                return;
            }
        }
    }

    private void showHighlight(TextView view, JapaneseSearch.Range range) {
        if (!(view.getText() instanceof Spannable)) view.setText(view.getText(), TextView.BufferType.SPANNABLE);
        Spannable content = (Spannable) view.getText();
        searchHighlight = new BackgroundColorSpan(context.getColor(R.color.beryf_search_match));
        highlightedText = view;
        content.setSpan(searchHighlight, range.start(), range.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.invalidate();
        if (!focusSearchMatch) return;
        DocumentSearch.Selection expected = searchMatch;
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                var layout = view.getLayout();
                if (active && focusSearchMatch && searchMatch == expected && highlightedText == view && layout != null) {
                    focusSearchMatch = false;
                    int line = layout.getLineForOffset(range.start());
                    int last = Math.min(line + 2, layout.getLineForOffset(range.end() - 1));
                    int padding = view.getTotalPaddingTop();
                    view.requestRectangleOnScreen(new Rect(0, padding + layout.getLineTop(line),
                            view.getWidth(), padding + layout.getLineBottom(last)), true);
                    savePosition();
                }
                return true;
            }
        });
    }

    private void clearSearchHighlight() {
        if (highlightedText != null && highlightedText.getText() instanceof Spannable current) {
            current.removeSpan(searchHighlight);
        }
        highlightedText = null;
        searchHighlight = null;
    }

    private boolean isPdf() {
        return book.format() == DocumentStore.Format.PDF;
    }

    void changed(DocumentStore.Book updated) {
        if (active && isPdf() && updated.id().equals(book.id())) checkPdfIndex();
    }

    boolean handleBack() {
        if (drawer != null && drawer.isExpanded()) {
            drawer.collapse();
            return true;
        }
        if (originalMode) {
            modeButton.setChecked(false);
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
        if (pdfLoad != null) pdfLoad.cancel(true);
        clearSearchHighlight();
        removeDrawer();
    }

    private void showSection(int index, int scrollOffset) {
        if (index < 0 || index >= book.sections()) return;
        if (index == section && (pdfScroll != null || documentScroll != null)) return;
        section = index;
        if (searchMatch != null && searchMatch.hit().section() != section) {
            clearSearchHighlight();
            searchMatch = null;
            focusSearchMatch = false;
        }
        restoredOffset = Math.max(0, scrollOffset);
        preferences.edit().putInt(book.id() + ".section", section)
                .putInt(book.id() + ".offset", restoredOffset).apply();
        if (pageButton != null) {
            previous.setEnabled(section > 0);
            previous.setAlpha(previous.isEnabled() ? 1f : 0.45f);
            next.setEnabled(section + 1 < book.sections());
            next.setAlpha(next.isEnabled() ? 1f : 0.45f);
            pageButton.setText(context.getString(R.string.page_position, section + 1, book.sections()));
            pageButton.setContentDescription((section + 1) + " / " + book.sections() + "。移動先を入力");
        }

        if (pdfLoad != null) pdfLoad.cancel(true);
        removeDrawer();
        documentScroll = null;
        documentText = null;
        content.removeAllViews();
        if (isPdf()) {
            buildPdf();
            if (originalMode) addDrawer();
        }
        else loadDocument(index);
    }

    private void pickSection() {
        if (isPdf()) {
            PdfThumbnails.show(context, app.books.original(book), book.sections(), section, index -> showSection(index, 0));
            return;
        }
        EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(section + 1));
        input.setSelectAllOnFocus(true);
        FrameLayout frame = new FrameLayout(context);
        frame.setPadding(dp(context, 24), dp(context, 6), dp(context, 24), 0);
        frame.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle("章に移動")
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
        requestedIndex = null;
        displayedIndex = false;
        pdfText.clear();
        pdfScroll = new PageScrollView(context, direction -> showSection(section + direction, 0));
        pdfScroll.setFillViewport(true);
        pdfPage = column(context);
        pdfPage.setPadding(dp(context, 22), dp(context, 14), dp(context, 22), dp(context, 32));
        pdfStatus = text(context, "", 15, MUTED);
        pdfStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pdfPage.addView(pdfStatus);
        retry = button(context, "OCR を再試行", false, () -> app.retryOcr(book));
        LinearLayout.LayoutParams retryLayout = new LinearLayout.LayoutParams(-2, -2);
        retryLayout.topMargin = dp(context, 8);
        pdfPage.addView(retry, retryLayout);
        pdfScroll.addView(pdfPage);
        content.addView(pdfScroll, new FrameLayout.LayoutParams(-1, -1));
        checkPdfIndex();
    }

    private void checkPdfIndex() {
        int index = section;
        File latest = app.books.pdfIndex(book, index);
        File file = app.books.readablePdfIndex(book, index);
        boolean failed = app.books.indexError(book).isFile();
        retry.setVisibility(failed && !latest.equals(file) ? View.VISIBLE : View.GONE);
        if (!file.isFile()) {
            pdfStatus.setText(failed ? "本文を認識できませんでした。" : "本文を認識中…");
            return;
        }
        if (file.equals(requestedIndex)) return;
        requestedIndex = file;
        if (pdfLoad != null) pdfLoad.cancel(true);
        if (!displayedIndex) pdfStatus.setText("本文を読み込み中…");
        ScrollView current = pdfScroll;
        pdfLoad = app.files.submit(() -> {
            List<PdfBlock> blocks;
            try {
                blocks = readPdfBlocks(file, index);
            } catch (Exception | OutOfMemoryError error) {
                Log.e("BeryfReader", "Could not load PDF layout", error);
                blocks = null;
            }
            List<PdfBlock> result = blocks;
            context.runOnUiThread(() -> {
                if (!active || current != pdfScroll || !file.equals(requestedIndex)) {
                    if (result != null) {
                        for (PdfBlock block : result) {
                            if (block.preview() != null) block.preview().recycle();
                        }
                    }
                    return;
                }
                if (result == null) {
                    pdfStatus.setText("本文を表示できませんでした。");
                    pdfStatus.setVisibility(View.VISIBLE);
                    return;
                }
                int previousOffset = displayedIndex ? current.getScrollY() : restoredOffset;
                showPdfBlocks(result);
                displayedIndex = true;
                restoredOffset = previousOffset;
                restoreScroll(current);
                highlightSearchMatch();
            });
        });
    }

    private List<PdfBlock> readPdfBlocks(File file, int index) throws Exception {
        List<PdfText.Block> layout = PdfText.blocks(PdfPages.read(file));
        List<PdfBlock> blocks = new ArrayList<>();
        boolean illustrated = layout.stream().anyMatch(block -> block.image() != null);
        try (var renderer = illustrated ? PdfPages.open(app.books.original(book)) : null) {
            for (PdfText.Block block : layout) {
                if (Thread.currentThread().isInterrupted()) break;
                PdfPages.Line illustration = block.image();
                if (illustration == null) {
                    blocks.add(new PdfBlock(block.text(), null, null));
                    continue;
                }
                try {
                    Bitmap bitmap = PdfPages.renderRegion(renderer, index, illustration.box(), 720);
                    blocks.add(new PdfBlock(null, illustration, bitmap));
                } catch (RuntimeException | OutOfMemoryError error) {
                    Log.w("BeryfReader", "Could not display inline PDF image", error);
                }
            }
        }
        return blocks;
    }

    private void showPdfBlocks(List<PdfBlock> blocks) {
        var retryLayout = retry.getLayoutParams();
        pdfPage.removeAllViews();
        pdfText.clear();
        for (PdfBlock block : blocks) {
            if (block.preview() == null) {
                TextView text = text(context, "", fontSize, INK);
                text.setLineSpacing(dp(context, 7), 1.12f);
                text.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_HIGH_QUALITY);
                text.setHighlightColor(context.getColor(R.color.beryf_selection));
                pdfText.add(new TextBlock(text, block.text()));
                pdfPage.addView(text);
            } else {
                addPdfImage(block);
            }
        }
        updatePdfText();
        pdfStatus.setText("認識できる本文がありません。");
        pdfStatus.setVisibility(blocks.isEmpty() ? View.VISIBLE : View.GONE);
        pdfPage.addView(pdfStatus);
        pdfPage.addView(retry, retryLayout);
    }

    private void addPdfImage(PdfBlock block) {
        int index = section;
        String description = block.image().kind() == OcrLine.Kind.TABLE_IMAGE ? "表" : "図版";
        ImageView image = new ImageView(context);
        image.setAdjustViewBounds(true);
        image.setMaxHeight(dp(context, 440));
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImageBitmap(block.preview());
        image.setContentDescription(description + "を拡大");
        image.setFocusable(true);
        image.setOnClickListener(view -> showImage(index, block.image().box(), description));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(context, 16);
        layout.bottomMargin = dp(context, 16);
        pdfPage.addView(image, layout);
    }

    private void showImage(int index, RectF area, String description) {
        OriginalPageView image = new OriginalPageView(context, description);
        AlertDialog dialog = new AlertDialog.Builder(context).setView(image).create();
        dialog.show();
        dialog.getWindow().setLayout(-1, Math.round(root.getHeight() * 0.84f));
        Future<?> load = app.files.submit(() -> {
            Bitmap result = renderPdf(index, area, 2400);
            context.runOnUiThread(() -> {
                if (!dialog.isShowing()) {
                    if (result != null) result.recycle();
                } else if (result != null) {
                    image.setPage(result, null);
                } else {
                    dialog.dismiss();
                    android.widget.Toast.makeText(context, "画像を表示できませんでした。", android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        });
        dialog.setOnDismissListener(ignored -> {
            load.cancel(true);
            image.setPage(null, null);
        });
    }

    private void updatePdfText() {
        for (TextBlock block : pdfText) {
            TextView view = block.view();
            if (originalMode) {
                view.setTextIsSelectable(false);
                view.setMovementMethod(LinkMovementMethod.getInstance());
            } else {
                view.setMovementMethod(null);
                view.setTextIsSelectable(true);
            }
            view.setText(PdfText.reflow(block.lines(), originalMode ? this::showOriginal : null));
        }
    }

    private void setOriginalMode(boolean enabled) {
        originalMode = enabled;
        updateToggleAppearance();
        if (originalMode) addDrawer();
        else removeDrawer();
        updatePdfText();
        highlightSearchMatch();
    }

    private void updateToggleAppearance() {
        modeButton.setTextColor(context.getColor(originalMode ? R.color.beryf_cream : GREEN));
        clickable(modeButton, originalMode ? GREEN : LIGHT_GREEN, 0, 12);
    }

    private void addDrawer() {
        drawer = new PdfDrawer(context, this::loadOriginal);
        body.addView(drawer);
    }

    private void showOriginal(RectF box) {
        if (drawer == null) return;
        selectedBox = box;
        drawer.setHighlight(box);
        drawer.expand();
    }

    private void loadOriginal() {
        PdfDrawer current = drawer;
        int index = section;
        app.files.execute(() -> {
            Bitmap result = renderPdf(index, null, 2600);
            context.runOnUiThread(() -> {
                if (active && current == drawer) current.setPage(result, selectedBox);
                else if (result != null) result.recycle();
            });
        });
    }

    private Bitmap renderPdf(int index, RectF region, int size) {
        try (var renderer = PdfPages.open(app.books.original(book))) {
            return PdfPages.renderRegion(renderer, index, region, size);
        } catch (Exception | OutOfMemoryError error) {
            Log.e("BeryfReader", "Could not display PDF image", error);
            return null;
        }
    }

    private void removeDrawer() {
        if (drawer == null) return;
        drawer.dispose();
        body.removeView(drawer);
        drawer = null;
        selectedBox = null;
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
        documentScroll = new PageScrollView(context, direction -> showSection(section + direction, 0));
        TextView page = text(context, formatted.length() == 0 ? "本文がありません。" : formatted, fontSize, INK);
        page.setLineSpacing(dp(context, 6), 1.1f);
        page.setTextIsSelectable(true);
        page.setHighlightColor(context.getColor(R.color.beryf_selection));
        page.setLinkTextColor(context.getColor(GREEN));
        if (formatted.getSpans(0, formatted.length(), ClickableSpan.class).length > 0) {
            page.setMovementMethod(LinkMovementMethod.getInstance());
        }
        page.setPadding(dp(context, 22), dp(context, 16), dp(context, 22), dp(context, 32));
        documentText = page;
        documentScroll.addView(page);
        content.addView(documentScroll, new FrameLayout.LayoutParams(-1, -1));
        restoreScroll(documentScroll);
        highlightSearchMatch();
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
