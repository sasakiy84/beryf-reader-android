package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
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
import android.view.Window;
import android.view.WindowManager;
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
    private final ReadingStyle style;
    private final LinearLayout root;
    private final LinearLayout body;
    private final FrameLayout content;
    private TextView pageButton;
    private TextView previous;
    private TextView next;
    private ToggleButton modeButton;
    private Future<?> metadataLoad;

    private ScrollView pdfScroll;
    private LinearLayout pdfPage;
    private final List<PdfBlockView> pdfViews = new ArrayList<>();
    private TextView pdfStatus;
    private TextView retry;
    private File requestedIndex;
    private Future<?> pdfLoad;
    private boolean displayedIndex;

    private PdfDrawer drawer;
    private RectF selectedBox;
    private Future<?> originalLoad;
    private int originalRequest;
    private boolean originalMode;

    private EpubPages epubPages;
    private ScrollView documentScroll;
    private TextView documentText;
    private int documentRequest;
    private int section;
    private int restoredOffset;
    private boolean active = true;
    private String searchQuery = "";
    private DocumentSearch.Selection searchMatch;
    private boolean focusSearchMatch;
    private View highlightedMatch;
    private BackgroundColorSpan searchHighlight;

    private record PdfBlock(List<PdfPages.Line> text, PdfPages.Line image, Bitmap preview) {}
    private record PdfBlockView(View view, List<PdfPages.Line> lines) {
        CharSequence searchableText() {
            return view instanceof TextView text ? text.getText() : PdfText.reflow(lines, null);
        }
    }

    ReadingScreen(Activity context, ReaderApp app, SharedPreferences preferences, DocumentStore.Book book,
            DocumentSearch.Selection searchSelection, Runnable goBack) {
        this.context = context;
        this.app = app;
        this.preferences = preferences;
        this.book = book;
        style = ReadingStyle.read(preferences);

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
        ImageView contentsButton = iconButton(context, R.drawable.ic_reader_contents, "目次", () -> {});
        contentsButton.setVisibility(View.GONE);
        header.addView(contentsButton);
        var search = iconButton(context, R.drawable.ic_reader_search, "資料内検索", this::searchBook);
        if (isPdf()) ((LinearLayout.LayoutParams) search.getLayoutParams()).setMarginEnd(dp(context, 6));
        header.addView(search);
        if (isPdf()) {
            header.addView(iconButton(context, R.drawable.ic_reader_pages, "ページ一覧", this::showPageThumbnails));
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

        if (book.format() == DocumentStore.Format.EPUB) {
            search.setEnabled(false);
            loadEpub(contentsButton, search, searchSelection);
        } else {
            initializeReading(searchSelection);
            if (isPdf()) loadPdfContents(contentsButton);
        }
    }

    private void addPageNavigation() {
        if (sectionCount() > 1) {
            LinearLayout footer = new LinearLayout(context);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.setPadding(dp(context, 12), 0, dp(context, 12), dp(context, 4));
            previous = button(context, "前へ", false, () -> showSection(section - 1, 0));
            next = button(context, "次へ", false, () -> showSection(section + 1, 0));
            pageButton = button(context, "", false, this::pickSection);
            for (TextView control : List.of(previous, pageButton, next)) {
                clickable(control, android.R.color.transparent);
            }
            footer.addView(previous);
            LinearLayout.LayoutParams pageLayout = new LinearLayout.LayoutParams(0, -2, 1);
            pageLayout.setMargins(dp(context, 8), 0, dp(context, 8), 0);
            footer.addView(pageButton, pageLayout);
            footer.addView(next);
            root.addView(divider(context));
            root.addView(footer);
        }
    }

    private void initializeReading(DocumentSearch.Selection searchSelection) {
        addPageNavigation();
        int stored = preferences.getInt(book.id() + ".section", 0);
        int initial = Math.min(sectionCount() - 1, Math.max(0, stored));
        int offset = preferences.getInt(book.id() + ".offset", 0);
        if (epubPages != null) {
            int chapter = Math.max(0, Math.min(stored, epubPages.book().chapters().size() - 1));
            int first = epubPages.firstPage(chapter);
            int savedPage = preferences.getInt(book.id() + ".epubPage", -1);
            if (savedPage >= 0 && savedPage < sectionCount()) {
                initial = savedPage;
            } else {
                initial = first;
                if (first + 1 < sectionCount() && epubPages.chapter(first + 1) == chapter) offset = 0;
            }
        }
        if (searchSelection != null) {
            searchQuery = searchSelection.query();
            int target = searchSelection.hit().section();
            if (target >= 0 && target < sectionCount()) {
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

    private void loadEpub(ImageView contentsButton, View search, DocumentSearch.Selection selection) {
        TextView status = documentStatus();
        File source = app.books.original(book);
        metadataLoad = app.files.submit(() -> {
            try {
                EpubPages layout = EpubPages.open(EpubBook.open(source));
                context.runOnUiThread(() -> {
                    if (!active) return;
                    epubPages = layout;
                    initializeReading(selection);
                    showContentsButton(contentsButton, layout.contents());
                    search.setEnabled(true);
                });
            } catch (Exception | OutOfMemoryError error) {
                if (Thread.currentThread().isInterrupted()) return;
                Log.e("BeryfReader", "Could not prepare EPUB pages", error);
                context.runOnUiThread(() -> {
                    if (active) status.setText("本文を表示できませんでした。");
                });
            }
        });
    }

    private void loadPdfContents(ImageView button) {
        File source = app.books.original(book);
        metadataLoad = app.files.submit(() -> {
            try {
                List<ContentsEntry> entries = PdfContents.read(app, source, book.sections());
                context.runOnUiThread(() -> showContentsButton(button, entries));
            } catch (Exception error) {
                Log.w("BeryfReader", "Could not read the table of contents", error);
            }
        });
    }

    private void showContentsButton(ImageView button, List<ContentsEntry> entries) {
        if (!active || entries.isEmpty()) return;
        button.setOnClickListener(view -> ContentsDialog.show(context, entries, this::jumpToContents));
        button.setVisibility(View.VISIBLE);
    }

    private void jumpToContents(ContentsEntry entry) {
        clearSearchHighlight();
        searchMatch = null;
        focusSearchMatch = false;
        String fragment = entry.fragment();
        if (fragment != null && fragment.isEmpty()) fragment = null;
        ScrollView scroll = isPdf() ? pdfScroll : documentScroll;
        if (entry.section() == section && fragment == null && scroll != null) {
            restoredOffset = 0;
            scroll.scrollTo(0, 0);
            savePosition();
        } else {
            showSection(entry.section(), 0, fragment);
        }
    }

    private void showSearchMatch(DocumentSearch.Selection selection) {
        searchQuery = selection.query();
        int target = selection.hit().section();
        if (target < 0) return;
        searchMatch = selection;
        focusSearchMatch = true;
        if (target == section) {
            if (drawer != null && drawer.isExpanded()) drawer.collapse();
            highlightSearchMatch();
        } else {
            showSection(target, 0);
        }
    }

    private void highlightSearchMatch() {
        clearSearchHighlight();
        if (searchMatch == null || searchMatch.hit().section() != section) return;
        DocumentSearch.Hit hit = searchMatch.hit();
        List<PdfBlockView> views = isPdf() ? pdfViews
                : documentText == null ? List.of() : List.of(new PdfBlockView(documentText, List.of()));
        if (hit.block() < views.size()) {
            PdfBlockView block = views.get(hit.block());
            CharSequence current = block.searchableText();
            if (block.view() != null && hit.end() <= current.length() && JapaneseSearch.findTerm(
                    JapaneseSearch.fold(current.subSequence(hit.start(), hit.end())), hit.term()) >= 0) {
                showHighlight(block.view(), new JapaneseSearch.Range(hit.start(), hit.end()));
                return;
            }
        }
        // A PDF's OCR index can be replaced between searching and opening the result.
        for (PdfBlockView block : views) {
            if (block.view() == null) continue;
            JapaneseSearch.Text current = new JapaneseSearch.Text(block.searchableText());
            int start = JapaneseSearch.findTerm(current.folded, hit.term());
            if (start >= 0) {
                showHighlight(block.view(), current.originalRange(start, start + hit.term().length()));
                return;
            }
        }
    }

    private void showHighlight(View view, JapaneseSearch.Range range) {
        if (view instanceof TextView text) {
            if (!(text.getText() instanceof Spannable)) text.setText(text.getText(), TextView.BufferType.SPANNABLE);
            Spannable content = (Spannable) text.getText();
            searchHighlight = new BackgroundColorSpan(context.getColor(R.color.beryf_search_match));
            content.setSpan(searchHighlight, range.start(), range.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.invalidate();
        } else {
            var outline = surface(context, android.R.color.transparent, INK);
            outline.setStroke(dp(context, 2), context.getColor(INK));
            view.setForeground(outline);
        }
        highlightedMatch = view;
        if (!focusSearchMatch) return;
        DocumentSearch.Selection expected = searchMatch;
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                if (!active || !focusSearchMatch || searchMatch != expected || highlightedMatch != view) return true;
                Rect area = new Rect(0, 0, view.getWidth(), view.getHeight());
                if (view instanceof TextView text) {
                    var layout = text.getLayout();
                    if (layout == null) return true;
                    int line = layout.getLineForOffset(range.start());
                    int last = Math.min(line + 2, layout.getLineForOffset(range.end() - 1));
                    int padding = text.getTotalPaddingTop();
                    area.top = padding + layout.getLineTop(line);
                    area.bottom = padding + layout.getLineBottom(last);
                }
                focusSearchMatch = false;
                view.requestRectangleOnScreen(area, true);
                savePosition();
                return true;
            }
        });
    }

    private void clearSearchHighlight() {
        if (highlightedMatch instanceof TextView text && text.getText() instanceof Spannable current) {
            current.removeSpan(searchHighlight);
        } else if (highlightedMatch instanceof ImageView image) {
            image.setForeground(null);
        }
        highlightedMatch = null;
        searchHighlight = null;
    }

    private boolean isPdf() {
        return book.format() == DocumentStore.Format.PDF;
    }

    private int sectionCount() {
        return epubPages == null ? book.sections() : epubPages.count();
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
        if (book.format() == DocumentStore.Format.EPUB && epubPages == null) return;
        View readingView = pdfScroll != null ? pdfScroll : documentScroll;
        int offset = readingView == null ? restoredOffset : readingView.getScrollY();
        if (restoredOffset > 0 && offset == 0) offset = restoredOffset;
        storePosition(offset);
    }

    private void storePosition(int offset) {
        var saved = preferences.edit().putInt(book.id() + ".offset", offset);
        if (epubPages != null) saved.putInt(book.id() + ".epubPage", section);
        saved.putInt(book.id() + ".section", epubPages == null ? section : epubPages.chapter(section)).apply();
    }

    void dispose() {
        savePosition();
        active = false;
        if (metadataLoad != null) metadataLoad.cancel(true);
        if (pdfLoad != null) pdfLoad.cancel(true);
        clearSearchHighlight();
        removeDrawer();
    }

    private void showSection(int index, int scrollOffset) {
        showSection(index, scrollOffset, null);
    }

    private void showSection(int index, int scrollOffset, String fragment) {
        if (index < 0 || index >= sectionCount()) return;
        if (index == section && fragment == null && (pdfScroll != null || documentScroll != null)) return;
        section = index;
        if (searchMatch != null && searchMatch.hit().section() != section) {
            clearSearchHighlight();
            searchMatch = null;
            focusSearchMatch = false;
        }
        restoredOffset = Math.max(0, scrollOffset);
        storePosition(restoredOffset);
        if (pageButton != null) {
            previous.setEnabled(section > 0);
            previous.setAlpha(previous.isEnabled() ? 1f : 0.45f);
            next.setEnabled(section + 1 < sectionCount());
            next.setAlpha(next.isEnabled() ? 1f : 0.45f);
            pageButton.setText(context.getString(R.string.page_position, section + 1, sectionCount()));
            pageButton.setContentDescription((section + 1) + " / " + sectionCount() + "。移動先を入力");
        }

        if (pdfLoad != null) pdfLoad.cancel(true);
        documentScroll = null;
        documentText = null;
        content.removeAllViews();
        if (isPdf()) {
            if (drawer != null) {
                cancelOriginalLoad();
                selectedBox = null;
                drawer.resetPage();
            }
            buildPdf();
        } else {
            loadDocument(index, fragment);
        }
    }

    private void showPageThumbnails() {
        PdfThumbnails.show(context, app.books.original(book), book.sections(), section, index -> showSection(index, 0));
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
                .setTitle("ページに移動")
                .setView(frame).setNegativeButton("キャンセル", null)
                .setPositiveButton("移動", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                int position = Integer.parseInt(input.getText().toString());
                if (position >= 1 && position <= sectionCount()) {
                    dialog.dismiss();
                    showSection(position - 1, 0);
                    return;
                }
            } catch (NumberFormatException ignoredNumber) {}
            input.setError("1〜" + sectionCount() + " を入力してください。");
        }));
        dialog.show();
        input.requestFocus();
    }

    private void buildPdf() {
        requestedIndex = null;
        displayedIndex = false;
        pdfViews.clear();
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
                Bitmap preview = null;
                if (illustration != null) {
                    try {
                        preview = PdfPages.renderRegion(renderer, index, illustration.box(), 720);
                    } catch (RuntimeException | OutOfMemoryError error) {
                        Log.w("BeryfReader", "Could not display inline PDF image", error);
                    }
                }
                blocks.add(new PdfBlock(block.text(), illustration, preview));
            }
        }
        return blocks;
    }

    private void showPdfBlocks(List<PdfBlock> blocks) {
        var retryLayout = retry.getLayoutParams();
        pdfPage.removeAllViews();
        pdfViews.clear();
        for (PdfBlock block : blocks) {
            View view;
            if (block.image() == null) {
                TextView text = new TextView(context);
                text.setTextColor(context.getColor(INK));
                text.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_HIGH_QUALITY);
                text.setHighlightColor(context.getColor(R.color.beryf_selection));
                pdfPage.addView(text);
                view = text;
            } else {
                view = block.preview() == null ? null : addPdfImage(block);
            }
            pdfViews.add(new PdfBlockView(view, block.text()));
        }
        updatePdfText();
        pdfStatus.setText("認識できる本文がありません。");
        pdfStatus.setVisibility(pdfViews.stream().allMatch(block -> block.view() == null) ? View.VISIBLE : View.GONE);
        pdfPage.addView(pdfStatus);
        pdfPage.addView(retry, retryLayout);
    }

    private ImageView addPdfImage(PdfBlock block) {
        int index = section;
        String description = switch (block.image().kind()) {
            case TABLE_IMAGE -> "表";
            case CAPTION -> "キャプション";
            default -> "図版";
        };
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
        return image;
    }

    private void showImage(int index, RectF area, String description) {
        OriginalPageView image = new OriginalPageView(context, description);
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(image);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(0.45f);
        dialog.show();
        window.setLayout(-1, Math.round(root.getHeight() * 0.84f));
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
        for (PdfBlockView block : pdfViews) {
            if (!(block.view() instanceof TextView view)) continue;
            if (originalMode) {
                view.setTextIsSelectable(false);
                view.setMovementMethod(LinkMovementMethod.getInstance());
            } else {
                view.setMovementMethod(null);
                view.setTextIsSelectable(true);
            }
            CharSequence text = PdfText.reflow(block.lines(), originalMode ? this::showOriginal : null,
                    style.adjustsParagraphs());
            style.display(view, text, true);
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
        modeButton.setTextColor(context.getColor(originalMode ? SURFACE : R.color.beryf_pdf_off_text));
        clickable(modeButton, originalMode ? INK : R.color.beryf_pdf_off_background);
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
        int request = ++originalRequest;
        originalLoad = app.files.submit(() -> {
            Bitmap result = renderPdf(index, null, 2600);
            context.runOnUiThread(() -> {
                if (active && current == drawer && request == originalRequest) {
                    originalLoad = null;
                    current.setPage(result, selectedBox);
                } else if (result != null) {
                    result.recycle();
                }
            });
        });
    }

    private void cancelOriginalLoad() {
        originalRequest++;
        if (originalLoad != null) {
            originalLoad.cancel(true);
            originalLoad = null;
        }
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
        cancelOriginalLoad();
        drawer.dispose();
        body.removeView(drawer);
        drawer = null;
        selectedBox = null;
    }

    private TextView documentStatus() {
        TextView status = text(context, "本文を読み込んでいます…", 15, MUTED);
        status.setGravity(Gravity.CENTER);
        content.addView(status, new FrameLayout.LayoutParams(-1, -1));
        return status;
    }

    private void loadDocument(int index, String fragment) {
        TextView status = documentStatus();
        int id = ++documentRequest;
        EpubPages layout = epubPages;
        int availableWidth = context.getResources().getDisplayMetrics().widthPixels - dp(context, 44);
        app.files.execute(() -> {
            try {
                if (book.format() == DocumentStore.Format.MD) {
                    String markdown = DocumentStore.readUtf8(app.books.original(book));
                    SpannableStringBuilder formatted = TextDocument.markdown(markdown, style.adjustsParagraphs());
                    context.runOnUiThread(() -> displayDocument(id, index, formatted, -1));
                } else {
                    var formatted = TextDocument.epub(layout, index, context.getResources(), availableWidth, fragment,
                            style.adjustsParagraphs());
                    context.runOnUiThread(() -> displayDocument(id, index, formatted.text(), formatted.anchor()));
                }
            } catch (Exception | OutOfMemoryError error) {
                Log.e("BeryfReader", "Could not display book section", error);
                context.runOnUiThread(() -> {
                    if (active && id == documentRequest) status.setText("本文を表示できませんでした。");
                });
            }
        });
    }

    private void displayDocument(int id, int index, SpannableStringBuilder formatted, int anchor) {
        if (!active || id != documentRequest) return;
        for (URLSpan link : formatted.getSpans(0, formatted.length(), URLSpan.class)) {
            int start = formatted.getSpanStart(link);
            int end = formatted.getSpanEnd(link);
            formatted.removeSpan(link);
            formatted.setSpan(new ClickableSpan() {
                @Override public void onClick(View widget) {
                    openLink(index, link.getURL());
                }
            }, start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        content.removeAllViews();
        documentScroll = new PageScrollView(context, direction -> showSection(section + direction, 0));
        TextView page = new TextView(context);
        page.setTextColor(context.getColor(INK));
        style.display(page, formatted.length() == 0 ? "本文がありません。" : formatted, false);
        page.setTextIsSelectable(true);
        page.setHighlightColor(context.getColor(R.color.beryf_selection));
        page.setLinkTextColor(context.getColor(INK));
        if (formatted.getSpans(0, formatted.length(), ClickableSpan.class).length > 0) {
            page.setMovementMethod(LinkMovementMethod.getInstance());
        }
        page.setPadding(dp(context, 22), dp(context, 16), dp(context, 22), dp(context, 32));
        documentText = page;
        documentScroll.addView(page);
        content.addView(documentScroll, new FrameLayout.LayoutParams(-1, -1));
        restoreScroll(documentScroll);
        if (anchor >= 0) scrollToAnchor(page, anchor);
        highlightSearchMatch();
    }

    private void scrollToAnchor(TextView page, int offset) {
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                if (active && documentText == page && page.getLayout() != null) {
                    var layout = page.getLayout();
                    documentScroll.scrollTo(0, layout.getLineTop(layout.getLineForOffset(offset)));
                    savePosition();
                }
                return true;
            }
        });
    }

    private void openLink(int index, String href) {
        if (epubPages != null) {
            EpubPages.Link link = epubPages.link(index, href);
            if (link != null) {
                showSection(link.page(), 0, link.fragment());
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
