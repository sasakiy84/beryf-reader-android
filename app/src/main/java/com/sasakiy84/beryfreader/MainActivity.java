package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.SpannableStringBuilder;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class MainActivity extends Activity {
    private static final int PICK_FILES = 1;
    private enum Tab { LIBRARY, IMPORT, SETTINGS }

    private ReaderApp app;
    private SharedPreferences preferences;
    private FrameLayout windowContent;
    private Tab tab = Tab.LIBRARY;
    private ReadingScreen reader;
    private LibraryGrid libraryGrid;
    private String libraryQuery = "";
    private TextView chooseImport;
    private TextView fileImportStatus;
    private LinearLayout importNetworkControls;
    private final ReaderApp.Listener listener = new ReaderApp.Listener() {
        @Override public void bookChanged(DocumentStore.Book book) {
            MainActivity.this.bookChanged(book);
        }

        @Override public void bookRemoved(String id) {
            MainActivity.this.bookRemoved(id);
        }
    };
    private final Runnable lanListener = this::refreshNetworkControls;
    private final Runnable importListener = this::fileImportChanged;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        app = (ReaderApp) getApplication();
        app.scheduleExistingDocuments();
        preferences = getSharedPreferences("reader", MODE_PRIVATE);
        windowContent = new FrameLayout(this);
        windowContent.setBackgroundResource(PAPER);
        getWindow().setNavigationBarContrastEnforced(false);
        windowContent.setOnApplyWindowInsetsListener((view, insets) -> {
            var edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            var navigation = insets.getInsets(WindowInsets.Type.tappableElement());
            boolean hasNavigationButtons = navigation.left > 0 || navigation.right > 0 || navigation.bottom > 0;
            if (hasNavigationButtons) {
                view.setBackground(new LayerDrawable(new Drawable[] {
                        new ColorDrawable(getColor(INK)),
                        new InsetDrawable(new ColorDrawable(getColor(PAPER)),
                                navigation.left, 0, navigation.right, navigation.bottom)
                }));
            } else {
                view.setBackgroundResource(PAPER);
            }
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom);
            var controller = view.getWindowInsetsController();
            if (controller != null) {
                int lightStatus = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                int lightNavigation = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(hasNavigationButtons ? lightStatus : lightStatus | lightNavigation,
                        lightStatus | lightNavigation);
            }
            return insets;
        });
        setContentView(windowContent);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        app.addListener(listener);

        if (state == null && receiveShare(getIntent())) {
            showHome();
            return;
        }
        if (state != null) {
            tab = Tab.valueOf(state.getString("tab", Tab.LIBRARY.name()));
            DocumentStore.Book restored = app.books.find(state.getString("book"));
            if (restored != null) {
                openBook(restored);
                return;
            }
        }
        showHome();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (receiveShare(intent)) showHome();
    }

    @Override protected void onStart() {
        super.onStart();
        app.addLanListener(lanListener);
        app.documentImports.addListener(importListener);
        if (tab == Tab.IMPORT && reader == null) {
            refreshNetworkControls();
            refreshFileImportControls();
        }
    }

    @Override protected void onStop() {
        if (reader != null) reader.savePosition();
        app.removeLanListener(lanListener);
        app.documentImports.removeListener(importListener);
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("tab", tab.name());
        if (reader != null) {
            reader.savePosition();
            state.putString("book", reader.bookId());
        }
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        app.removeListener(listener);
        if (reader != null) reader.dispose();
        super.onDestroy();
    }

    private void showHome() {
        if (reader != null) {
            reader.dispose();
            reader = null;
        }
        libraryGrid = null;
        chooseImport = null;
        fileImportStatus = null;
        LinearLayout root = column(this);
        TextView heading = label(this, switch (tab) {
            case LIBRARY -> getString(R.string.app_name);
            case IMPORT -> "インポート";
            case SETTINGS -> "設定";
        }, 30, INK);
        heading.setAccessibilityHeading(true);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(this, 22), dp(this, 16), dp(this, 22), dp(this, 11));
        if (tab == Tab.LIBRARY) {
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.mipmap.ic_launcher);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams iconLayout = new LinearLayout.LayoutParams(dp(this, 42), dp(this, 42));
            iconLayout.setMarginEnd(dp(this, 12));
            header.addView(icon, iconLayout);
        }
        if (tab == Tab.LIBRARY) {
            header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(iconButton(this, R.drawable.ic_reader_search, "全体検索", this::searchLibrary));
        } else {
            header.addView(heading);
        }
        root.addView(header);

        root.addView(homeContents(), new LinearLayout.LayoutParams(-1, 0, 1));

        root.addView(divider(this));
        LinearLayout navigation = new LinearLayout(this);
        navigation.setPadding(dp(this, 12), 0, dp(this, 12), dp(this, 7));
        addTab(navigation, "一覧", Tab.LIBRARY);
        addTab(navigation, "インポート", Tab.IMPORT);
        addTab(navigation, "設定", Tab.SETTINGS);
        root.addView(navigation);
        replaceContent(root);
    }

    private View homeContents() {
        if (tab == Tab.LIBRARY) {
            List<DocumentStore.Book> books = app.books.list();
            if (!books.isEmpty()) {
                libraryGrid = new LibraryGrid(this, app, books, this::openBook, this::editBook);
                return libraryGrid;
            }
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout contents = column(this);
        contents.setPadding(dp(this, 22), 0, dp(this, 22), dp(this, 18));
        switch (tab) {
            case LIBRARY -> buildEmptyLibrary(contents);
            case IMPORT -> buildImport(contents);
            case SETTINGS -> buildSettings(contents);
        }
        scroll.addView(contents);
        return scroll;
    }

    private void addTab(LinearLayout navigation, String title, Tab destination) {
        boolean selected = tab == destination;
        LinearLayout item = column(this);
        TextView control = button(this, title, false, () -> selectTab(destination));
        clickable(control, android.R.color.transparent);
        control.setTextColor(getColor(selected ? INK : MUTED));
        control.setSelected(selected);
        item.addView(control, new LinearLayout.LayoutParams(-1, -2));
        if (selected) {
            View indicator = new View(this);
            indicator.setBackgroundResource(INK);
            LinearLayout.LayoutParams indicatorLayout = new LinearLayout.LayoutParams(dp(this, 32), dp(this, 2));
            indicatorLayout.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(indicator, indicatorLayout);
        }
        navigation.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void selectTab(Tab destination) {
        if (tab == destination && reader == null) return;
        if (tab == Tab.IMPORT) stopLan();
        tab = destination;
        showHome();
    }

    private void replaceContent(View view) {
        windowContent.removeAllViews();
        windowContent.addView(view, new FrameLayout.LayoutParams(-1, -1));
        windowContent.requestApplyInsets();
    }

    private void buildEmptyLibrary(LinearLayout contents) {
        LinearLayout empty = section();
        empty.addView(label(this, "本棚は空です", 20, INK));
        gap(empty, 8);
        empty.addView(text(this, "PDF・EPUB・Markdown を追加できます。", 15, MUTED));
        gap(empty, 18);
        empty.addView(button(this, "インポートへ", true, () -> selectTab(Tab.IMPORT)));
        contents.addView(empty);
    }

    private void editBook(String bookId) {
        DocumentStore.Book book = app.books.find(bookId);
        if (book == null) return;
        LinearLayout panel = column(this);
        panel.setPadding(dp(this, 24), dp(this, 8), dp(this, 24), 0);
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("タイトル");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(DocumentStore.MAX_TITLE_LENGTH)});
        input.setText(book.title());
        input.setSelectAllOnFocus(true);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        panel.addView(input);

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("資料を編集").setView(panel)
                .setNeutralButton("削除", null)
                .setNegativeButton("キャンセル", null).setPositiveButton("保存", null).create();
        input.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        var save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        var cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        var delete = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        delete.setOnClickListener(view -> confirmRemoval(bookId, dialog));
        Runnable saveTitle = () -> {
            if (!save.isEnabled()) return;
            String title = input.getText().toString().replaceAll("\\p{Cc}", " ").strip();
            if (title.isEmpty()) {
                input.setError("タイトルを入力してください。");
                return;
            }
            if (book.title().equals(title)) {
                dialog.dismiss();
                return;
            }
            save.setEnabled(false);
            cancel.setEnabled(false);
            delete.setEnabled(false);
            dialog.setCancelable(false);
            app.files.execute(() -> {
                try {
                    app.renameBook(bookId, title);
                    runOnUiThread(() -> {
                        if (!isDestroyed()) dialog.dismiss();
                    });
                } catch (IOException error) {
                    Log.e("BeryfReader", "Could not save document title", error);
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        input.setError("タイトルを保存できませんでした。");
                        save.setEnabled(true);
                        cancel.setEnabled(true);
                        delete.setEnabled(true);
                        dialog.setCancelable(true);
                    });
                }
            });
        };
        save.setOnClickListener(view -> saveTitle.run());
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            saveTitle.run();
            return true;
        });
    }

    private void confirmRemoval(String id, AlertDialog editor) {
        DocumentStore.Book book = app.books.find(id);
        if (book == null) {
            editor.dismiss();
            return;
        }
        AlertDialog confirmation = new AlertDialog.Builder(this).setTitle("資料を削除しますか？")
                .setMessage(book.title())
                .setNegativeButton("キャンセル", null).setPositiveButton("削除", null).create();
        confirmation.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        confirmation.show();
        var delete = confirmation.getButton(AlertDialog.BUTTON_POSITIVE);
        var cancel = confirmation.getButton(AlertDialog.BUTTON_NEGATIVE);
        delete.setOnClickListener(view -> {
            delete.setEnabled(false);
            cancel.setEnabled(false);
            confirmation.setCancelable(false);
            app.files.execute(() -> {
                try {
                    app.removeBook(id);
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        editor.dismiss();
                        confirmation.dismiss();
                    });
                } catch (IOException error) {
                    Log.e("BeryfReader", "Could not delete a document", error);
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        Toast.makeText(this, "資料を削除できませんでした。", Toast.LENGTH_SHORT).show();
                        delete.setEnabled(true);
                        cancel.setEnabled(true);
                        confirmation.setCancelable(true);
                    });
                }
            });
        });
    }

    private LinearLayout section() {
        LinearLayout box = column(this);
        box.setPadding(0, dp(this, 16), 0, dp(this, 16));
        return box;
    }

    private void buildImport(LinearLayout contents) {
        LinearLayout device = section();
        device.addView(label(this, "端末のファイル", 19, INK));
        gap(device, 6);
        device.addView(text(this, "PDF・EPUB・Markdown", 14, MUTED));
        gap(device, 14);
        chooseImport = button(this, "ファイルを選ぶ", true, this::pickFiles);
        device.addView(chooseImport);
        fileImportStatus = text(this, "", 14, MUTED);
        fileImportStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        fileImportStatus.setPadding(0, dp(this, 10), 0, 0);
        device.addView(fileImportStatus);
        refreshFileImportControls();
        contents.addView(device);

        contents.addView(divider(this));
        LinearLayout network = section();
        network.addView(label(this, "PC から取り込む", 19, INK));
        gap(network, 6);
        network.addView(text(this, "同じネットワークのブラウザから送信できます。", 14, MUTED));
        gap(network, 14);
        importNetworkControls = column(this);
        network.addView(importNetworkControls);
        contents.addView(network);
        refreshNetworkControls();
    }

    private void refreshNetworkControls() {
        if (importNetworkControls == null || tab != Tab.IMPORT || reader != null) return;
        importNetworkControls.removeAllViews();
        ReaderApp.LanStatus status = app.lanStatus();
        String url = status.url();
        if (url == null) {
            TextView start = button(this, status.starting() ? "準備中…" : "受け付けを開始", false, this::startLan);
            start.setEnabled(!status.starting());
            importNetworkControls.addView(start);
            if (!status.message().isEmpty()) {
                gap(importNetworkControls, 8);
                importNetworkControls.addView(text(this, status.message(), 14, MUTED));
            }
            return;
        }
        TextView address = text(this, url, 15, INK);
        address.setTextIsSelectable(true);
        importNetworkControls.addView(address);
        gap(importNetworkControls, 9);
        LinearLayout actions = new LinearLayout(this);
        actions.addView(button(this, "URL をコピー", false, () -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("Beryf Reader", url));
        }), new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams end = new LinearLayout.LayoutParams(0, -2, 1);
        end.leftMargin = dp(this, 8);
        actions.addView(button(this, "停止", false, this::stopLan), end);
        importNetworkControls.addView(actions);
    }

    private void startLan() {
        if (app.lanStatus().isReceiving()) return;
        app.updateLanStatus(ReaderApp.LanStatus.STARTING);
        try {
            startForegroundService(new Intent(this, LanUploadService.class));
        } catch (IllegalStateException | SecurityException error) {
            Log.e("BeryfReader", "Could not start LAN import service", error);
            app.updateLanStatus(ReaderApp.LanStatus.START_FAILED);
        }
    }

    private void stopLan() {
        if (app.lanStatus().isReceiving()) startService(LanUploadService.stopIntent(this));
    }

    private void refreshFileImportControls() {
        if (chooseImport == null) return;
        DocumentImports.Status status = app.documentImports.status();
        chooseImport.setEnabled(!status.running());
        chooseImport.setAlpha(status.running() ? 0.55f : 1f);
        fileImportStatus.setText(status.message());
        fileImportStatus.setVisibility(status.message().isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void fileImportChanged() {
        if (tab == Tab.IMPORT && reader == null) {
            refreshFileImportControls();
            return;
        }
        DocumentImports.Status status = app.documentImports.status();
        if (!status.running()) Toast.makeText(this, status.message(), Toast.LENGTH_SHORT).show();
    }

    private void pickFiles() {
        if (app.documentImports.status().running()) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_FILES);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILES || result != RESULT_OK || data == null) return;
        var documents = new LinkedHashSet<Uri>();
        addClipUris(data.getClipData(), documents);
        if (documents.isEmpty()) addDocumentUri(data.getData(), documents);
        app.documentImports.enqueue(List.copyOf(documents), data.getType());
    }

    private boolean receiveShare(Intent intent) {
        boolean multiple = Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction());
        if (!multiple && !Intent.ACTION_SEND.equals(intent.getAction())) return false;
        tab = Tab.IMPORT;
        var documents = new LinkedHashSet<Uri>();
        try {
            if (multiple) {
                List<Uri> streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
                if (streams != null) {
                    for (Uri uri : streams) addDocumentUri(uri, documents);
                }
            } else {
                addDocumentUri(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class), documents);
            }
        } catch (RuntimeException error) {
            Log.w("BeryfReader", "Could not read shared attachment data", error);
        }
        addClipUris(intent.getClipData(), documents);
        if (documents.isEmpty()) addDocumentUri(intent.getData(), documents);
        if (documents.isEmpty()) {
            Toast.makeText(this, "共有されたファイルが見つかりませんでした。", Toast.LENGTH_SHORT).show();
        } else {
            app.documentImports.enqueue(List.copyOf(documents), intent.getType());
        }
        return true;
    }

    private static void addClipUris(ClipData clip, Set<Uri> documents) {
        if (clip == null) return;
        for (int i = 0; i < clip.getItemCount(); i++) {
            addDocumentUri(clip.getItemAt(i).getUri(), documents);
        }
    }

    private static void addDocumentUri(Uri uri, Set<Uri> documents) {
        if (uri != null && ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            documents.add(uri);
        }
    }

    private void buildSettings(LinearLayout contents) {
        LinearLayout reading = section();
        ReadingStyle initial = ReadingStyle.read(preferences);
        TextView sample = new TextView(this);
        sample.setTextColor(getColor(INK));
        var preview = new SpannableStringBuilder("雨がやんだ。\n窓を開ける。\n\n");
        ReadingStyle.markParagraphEnd(preview, preview.length());
        preview.append("冷たい風が入ってきた。");
        Runnable showPreview = () -> ReadingStyle.read(preferences).display(sample, preview, false);

        addReadingSlider(reading, "本文の文字サイズ", ReadingStyle.TEXT_SIZE, initial.textSize(),
                ReadingStyle.MIN_TEXT_SIZE, ReadingStyle.MAX_TEXT_SIZE, "sp", showPreview);
        gap(reading, 10);
        addReadingSlider(reading, "行間", ReadingStyle.LINE_GAP, initial.lineGap(),
                ReadingStyle.STANDARD, ReadingStyle.MAX_LINE_GAP, "dp", showPreview);
        gap(reading, 10);
        addReadingSlider(reading, "段落間の余白", ReadingStyle.PARAGRAPH_GAP, initial.paragraphGap(),
                ReadingStyle.STANDARD, ReadingStyle.MAX_PARAGRAPH_GAP, "dp", showPreview);
        gap(reading, 12);
        reading.addView(sample);
        showPreview.run();
        contents.addView(reading);
        contents.addView(divider(this));
        gap(contents, 14);
        contents.addView(button(this, "ライセンス", false, this::showLicenses));
    }

    private void addReadingSlider(LinearLayout reading, String title, String key, int value, int min, int max,
            String unit, Runnable showPreview) {
        TextView label = label(this, settingLabel(title, value, unit), 17, INK);
        reading.addView(label);
        gap(reading, 10);
        SeekBar seek = new SeekBar(this);
        seek.setMin(min);
        seek.setMax(max);
        seek.setProgress(value);
        seek.setContentDescription(title);
        reading.addView(seek);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int progress, boolean user) {
                label.setText(settingLabel(title, progress, unit));
                if (user) {
                    preferences.edit().putInt(key, progress).apply();
                    showPreview.run();
                }
            }

            @Override public void onStartTrackingTouch(SeekBar view) {}

            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
    }

    private static String settingLabel(String title, int value, String unit) {
        return title + "  " + (value == ReadingStyle.STANDARD ? "標準" : value + " " + unit);
    }

    private void showLicenses() {
        try {
            String[] names = getAssets().list("licenses");
            if (names == null || names.length == 0) return;
            Arrays.sort(names);
            new AlertDialog.Builder(this).setTitle("ライセンス").setItems(names, (dialog, index) -> {
                try (InputStream input = getAssets().open("licenses/" + names[index])) {
                    String content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    new AlertDialog.Builder(this).setTitle(names[index]).setMessage(content)
                            .setPositiveButton("閉じる", null).show();
                } catch (IOException error) {
                    Toast.makeText(this, "ライセンスを表示できませんでした。", Toast.LENGTH_SHORT).show();
                }
            }).setNegativeButton("閉じる", null).show();
        } catch (IOException error) {
            Toast.makeText(this, "ライセンスを表示できませんでした。", Toast.LENGTH_SHORT).show();
        }
    }

    private void openBook(DocumentStore.Book book) {
        openBook(book, null);
    }

    private void openBook(DocumentStore.Book book, DocumentSearch.Selection searchSelection) {
        stopLan();
        tab = Tab.LIBRARY;
        libraryGrid = null;
        reader = new ReadingScreen(this, app, preferences, book, searchSelection, this::showHome);
        replaceContent(reader.view());
    }

    private void searchLibrary() {
        SearchDialog.show(this, app, null, libraryQuery, selection -> {
            libraryQuery = selection.query();
            DocumentStore.Book book = app.books.find(selection.hit().book().id());
            if (book != null) openBook(book, selection);
        });
    }

    private void bookChanged(DocumentStore.Book book) {
        if (reader != null) {
            reader.changed(book);
        } else if (tab == Tab.LIBRARY && (libraryGrid == null || !libraryGrid.updateBook(book))) {
            showHome();
        }
    }

    private void bookRemoved(String id) {
        if (reader != null && !reader.bookId().equals(id)) return;
        if (tab == Tab.LIBRARY) showHome();
    }

    private void back() {
        if (reader != null) {
            if (!reader.handleBack()) showHome();
        } else if (tab != Tab.LIBRARY) {
            selectTab(Tab.LIBRARY);
        } else {
            finish();
        }
    }
}
