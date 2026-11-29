package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class MainActivity extends Activity {
    private static final int PICK_FILES = 1;
    private static final int DEFAULT_TEXT_SIZE = 20;
    private enum Tab { LIBRARY, IMPORT, SETTINGS }

    private ReaderApp app;
    private SharedPreferences preferences;
    private FrameLayout windowContent;
    private Tab tab = Tab.LIBRARY;
    private ReadingScreen reader;
    private final Map<String, TextView> shelfStatus = new HashMap<>();
    private boolean importing;
    private String importMessage = "";
    private String lanMessage = "";
    private int lanRequest;
    private boolean startingLan;
    private UploadServer uploadServer;
    private LinearLayout importNetworkControls;
    private final ReaderApp.Listener listener = this::bookChanged;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        app = (ReaderApp) getApplication();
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
                        new ColorDrawable(getColor(GREEN)),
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

    @Override protected void onStart() {
        super.onStart();
        if (tab == Tab.IMPORT && reader == null) refreshNetworkControls();
    }

    @Override protected void onStop() {
        if (reader != null) reader.savePosition();
        stopLan();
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
        shelfStatus.clear();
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
        header.addView(heading);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout contents = column(this);
        contents.setPadding(dp(this, 18), dp(this, 7), dp(this, 18), dp(this, 18));
        switch (tab) {
            case LIBRARY -> buildLibrary(contents);
            case IMPORT -> buildImport(contents);
            case SETTINGS -> buildSettings(contents);
        }
        scroll.addView(contents);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout navigation = new LinearLayout(this);
        navigation.setPadding(dp(this, 12), dp(this, 5), dp(this, 12), dp(this, 8));
        addTab(navigation, "一覧", Tab.LIBRARY);
        addTab(navigation, "インポート", Tab.IMPORT);
        addTab(navigation, "設定", Tab.SETTINGS);
        root.addView(navigation);
        replaceContent(root);
    }

    private void addTab(LinearLayout navigation, String title, Tab destination) {
        TextView control = button(this, title, tab == destination, () -> selectTab(destination));
        if (tab != destination) clickable(control, PAPER, 0, 12);
        control.setSelected(tab == destination);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, -2, 1);
        layout.setMargins(dp(this, 3), 0, dp(this, 3), 0);
        navigation.addView(control, layout);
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

    private void buildLibrary(LinearLayout contents) {
        List<DocumentStore.Book> books = app.books.list();
        if (books.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(label(this, "本棚は空です", 20, INK));
            gap(empty, 8);
            empty.addView(text(this, "PDF・EPUB・Markdown を追加できます。", 15, MUTED));
            gap(empty, 18);
            empty.addView(button(this, "インポートへ", true, () -> selectTab(Tab.IMPORT)));
            contents.addView(empty);
            return;
        }

        for (DocumentStore.Book book : books) {
            LinearLayout row = card();
            clickable(row, CARD, STROKE, 16);
            TextView title = label(this, book.title(), 18, INK);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(title);
            gap(row, 5);
            TextView details = text(this, bookSummary(book), 13, MUTED);
            row.addView(details);
            row.setFocusable(true);
            row.setOnClickListener(view -> openBook(book));
            shelfStatus.put(book.id(), details);
            contents.addView(row);
            gap(contents, 10);
        }
    }

    private String bookSummary(DocumentStore.Book book) {
        return switch (book.format()) {
            case MD -> "Markdown";
            case EPUB -> "EPUB  ·  " + book.sections() + " 章";
            case PDF -> {
                int finished = app.completedPages(book);
                if (finished == book.sections()) yield "PDF  ·  " + book.sections() + " ページ";
                String stage = app.books.indexError(book).isFile() ? "OCR 失敗" : "認識済み";
                yield "PDF  ·  " + stage + " " + finished + " / " + book.sections() + " ページ";
            }
        };
    }

    private LinearLayout card() {
        LinearLayout box = column(this);
        box.setPadding(dp(this, 16), dp(this, 16), dp(this, 16), dp(this, 16));
        box.setBackground(surface(this, CARD, STROKE, 16));
        return box;
    }

    private void buildImport(LinearLayout contents) {
        LinearLayout device = card();
        device.addView(label(this, "端末のファイル", 19, INK));
        gap(device, 6);
        device.addView(text(this, "PDF・EPUB・Markdown", 14, MUTED));
        gap(device, 14);
        TextView choose = button(this, "ファイルを選ぶ", true, this::pickFiles);
        choose.setEnabled(!importing);
        choose.setAlpha(importing ? 0.55f : 1f);
        device.addView(choose);
        TextView importStatus = text(this, importMessage, 14, MUTED);
        importStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (!importMessage.isEmpty()) {
            importStatus.setPadding(0, dp(this, 10), 0, 0);
            device.addView(importStatus);
        }
        contents.addView(device);

        gap(contents, 14);
        LinearLayout network = card();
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
        if (uploadServer == null) {
            TextView start = button(this, startingLan ? "準備中…" : "受け付けを開始", false, this::startLan);
            start.setEnabled(!startingLan);
            importNetworkControls.addView(start);
            if (!lanMessage.isEmpty()) {
                gap(importNetworkControls, 8);
                importNetworkControls.addView(text(this, lanMessage, 14, MUTED));
            }
            return;
        }
        String url = uploadServer.url();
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
        actions.addView(button(this, "停止", false, () -> {
            stopLan();
            refreshNetworkControls();
        }), end);
        importNetworkControls.addView(actions);
    }

    private void startLan() {
        if (startingLan || uploadServer != null) return;
        startingLan = true;
        lanMessage = "";
        int id = ++lanRequest;
        refreshNetworkControls();
        app.files.execute(() -> {
            UploadServer server = null;
            String message = "";
            try {
                server = new UploadServer(app);
            } catch (IOException error) {
                message = error.getMessage();
                if (message == null || !message.contains("接続してください")) message = "受け付けを開始できませんでした。";
                Log.e("BeryfReader", "Could not start LAN import", error);
            }
            UploadServer result = server;
            String failure = message;
            runOnUiThread(() -> {
                if (id != lanRequest || isDestroyed()) {
                    if (result != null) result.close();
                    return;
                }
                uploadServer = result;
                startingLan = false;
                lanMessage = failure;
                refreshNetworkControls();
            });
        });
    }

    private void stopLan() {
        ++lanRequest;
        startingLan = false;
        if (uploadServer != null) {
            uploadServer.close();
            uploadServer = null;
        }
    }

    private void pickFiles() {
        if (importing) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_FILES);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILES || result != RESULT_OK || data == null || importing) return;
        List<Uri> documents = new ArrayList<>();
        ClipData batch = data.getClipData();
        if (batch != null) {
            for (int i = 0; i < batch.getItemCount(); i++) {
                Uri uri = batch.getItemAt(i).getUri();
                if (uri != null) documents.add(uri);
            }
        } else if (data.getData() != null) {
            documents.add(data.getData());
        }
        if (documents.isEmpty()) return;

        importing = true;
        importMessage = "取り込み中…";
        if (tab == Tab.IMPORT) showHome();
        app.files.execute(() -> importDocuments(documents));
    }

    private void importDocuments(List<Uri> documents) {
        List<String> failures = new ArrayList<>();
        int imported = 0;
        for (Uri uri : documents) {
            String name = "選択したファイル";
            try {
                name = displayName(uri);
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("ファイルを開けませんでした。");
                    app.imported(app.books.add(name, input));
                    imported++;
                }
            } catch (IOException | RuntimeException error) {
                Log.e("BeryfReader", "Could not import a document", error);
                failures.add(name);
            }
        }
        String status = imported + " 件取り込みました。";
        if (!failures.isEmpty()) {
            status += "\n取り込めなかったファイル  " + String.join("、", failures);
        }
        String summary = status;
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            importing = false;
            importMessage = summary;
            if (tab == Tab.IMPORT && reader == null) showHome();
            else Toast.makeText(this, summary, Toast.LENGTH_SHORT).show();
        });
    }

    private String displayName(Uri uri) throws IOException {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isBlank()) return name;
            }
        }
        String suffix = switch (String.valueOf(getContentResolver().getType(uri))) {
            case "application/pdf" -> ".pdf";
            case "application/epub+zip" -> ".epub";
            case "text/markdown" -> ".md";
            default -> throw new IOException("ファイル名が見つかりません。");
        };
        return "取り込んだ書類" + suffix;
    }

    private void buildSettings(LinearLayout contents) {
        LinearLayout reading = card();
        TextView font = label(this, fontLabel(textSize()), 19, INK);
        reading.addView(font);
        gap(reading, 10);
        SeekBar seek = new SeekBar(this);
        seek.setMin(14);
        seek.setMax(32);
        seek.setProgress(textSize());
        seek.setContentDescription("本文の文字サイズ");
        reading.addView(seek);
        gap(reading, 12);
        TextView sample = text(this, "ページをめくるたび、新しい景色が広がる。", textSize(), INK);
        reading.addView(sample);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int size, boolean user) {
                font.setText(fontLabel(size));
                sample.setTextSize(size);
                if (user) preferences.edit().putInt("textSize", size).apply();
            }

            @Override public void onStartTrackingTouch(SeekBar view) {}

            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        contents.addView(reading);
        gap(contents, 14);
        contents.addView(button(this, "ライセンス", false, this::showLicenses));
    }

    private String fontLabel(int size) {
        return "本文の文字サイズ  " + size;
    }

    private int textSize() {
        return preferences.getInt("textSize", DEFAULT_TEXT_SIZE);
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
        stopLan();
        tab = Tab.LIBRARY;
        reader = new ReadingScreen(this, app, preferences, book, textSize(), this::showHome);
        replaceContent(reader.view());
    }

    private void bookChanged(DocumentStore.Book book) {
        if (reader != null) {
            reader.changed(book);
        } else if (tab == Tab.LIBRARY) {
            TextView status = shelfStatus.get(book.id());
            if (status == null) showHome();
            else status.setText(bookSummary(book));
        }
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
