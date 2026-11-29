package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.function.Consumer;

final class SearchDialog {
    private final Activity context;
    private final ReaderApp app;
    private final DocumentStore.Book scope;
    private final AlertDialog dialog;
    private final EditText input;
    private final TextView status;
    private final TextView more;
    private final ListView list;
    private final Results results = new Results();
    private Future<?> pending;
    private int request;
    private String query;
    private DocumentSearch search;

    static void show(Activity context, ReaderApp app, DocumentStore.Book scope, String previousQuery,
            Consumer<DocumentSearch.Selection> select) {
        new SearchDialog(context, app, scope, select).open(previousQuery);
    }

    private SearchDialog(Activity context, ReaderApp app, DocumentStore.Book scope,
            Consumer<DocumentSearch.Selection> select) {
        this.context = context;
        this.app = app;
        this.scope = scope;

        LinearLayout panel = column(context);
        panel.setPadding(dp(context, 18), dp(context, 12), dp(context, 18), dp(context, 10));
        panel.setBackgroundResource(PAPER);
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        input = new EditText(context);
        input.setSingleLine();
        input.setTextSize(16);
        input.setHint("検索語句");
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(dp(context, 12), 0, dp(context, 12), 0);
        input.setBackground(surface(context, CARD, STROKE, 10));
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            submit();
            return true;
        });
        LinearLayout.LayoutParams inputLayout = new LinearLayout.LayoutParams(0, dp(context, 48), 1);
        inputLayout.setMarginEnd(dp(context, 8));
        row.addView(input, inputLayout);
        row.addView(iconButton(context, R.drawable.ic_reader_search, "検索", this::submit));
        panel.addView(row);

        status = text(context, "", 13, MUTED);
        status.setPadding(0, dp(context, 10), 0, dp(context, 8));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        panel.addView(status);
        list = new ListView(context);
        list.setAdapter(results);
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        more = button(context, "さらに表示", false, () -> loadMore(search));
        more.setVisibility(View.GONE);
        panel.addView(more);

        dialog = new AlertDialog.Builder(context).setTitle(scope == null ? "全体検索" : "資料内検索")
                .setView(panel).create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            DocumentSearch.Hit hit = results.getItem(position);
            dialog.dismiss();
            select.accept(new DocumentSearch.Selection(query, hit));
        });
        dialog.setOnDismissListener(ignored -> cancel());
    }

    private void open(String previousQuery) {
        boolean first = previousQuery.isEmpty();
        if (!first) input.setText(previousQuery);
        input.requestFocus();
        var window = dialog.getWindow();
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | (first ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                         : WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN));
        dialog.show();
        int height = context.getWindowManager().getCurrentWindowMetrics().getBounds().height();
        window.setLayout(-1, Math.round(height * 0.8f));
        if (!first) {
            input.setSelection(input.length());
            submit();
        }
    }

    private void submit() {
        cancel();
        query = JapaneseSearch.cleanQuery(input.getText().toString());
        search = null;
        results.hits.clear();
        results.notifyDataSetChanged();
        list.setSelection(0);
        more.setVisibility(View.GONE);
        if (query.isEmpty()) {
            status.setVisibility(View.GONE);
            return;
        }
        context.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
        loadMore(null);
    }

    private void loadMore(DocumentSearch existing) {
        if (pending != null) return;
        int id = ++request;
        String term = query;
        status.setText("検索中…");
        status.setVisibility(View.VISIBLE);
        more.setEnabled(false);
        pending = app.searches.submit(() -> {
            try {
                DocumentSearch scanner = existing == null ? new DocumentSearch(app.books, app.searchIndex, scope, term) : existing;
                DocumentSearch.Page page = scanner.nextPage();
                context.runOnUiThread(() -> {
                    if (id == request && dialog.isShowing()) display(scanner, page);
                });
            } catch (CancellationException ignored) {
            } catch (RuntimeException | OutOfMemoryError error) {
                Log.e("BeryfReader", "Could not search documents", error);
                context.runOnUiThread(() -> {
                    if (id != request || !dialog.isShowing()) return;
                    pending = null;
                    more.setVisibility(View.GONE);
                    status.setText("検索できませんでした。");
                });
            }
        });
    }

    private void display(DocumentSearch scanner, DocumentSearch.Page page) {
        pending = null;
        search = scanner;
        int firstNew = results.getCount();
        results.hits.addAll(page.hits());
        results.notifyDataSetChanged();
        if (firstNew > 0) list.setSelection(firstNew);
        String summary = results.hits.isEmpty() ? "一致する箇所がありません。"
                : results.getCount() + (page.hasMore() ? " 件を表示中" : " 件");
        if (page.missingPdfPages() > 0) summary += "\nOCR 結果がない PDF " + page.missingPdfPages() + " ページを除きました。";
        if (page.unreadableParts() > 0) summary += "\n読み込めなかった箇所があります。";
        status.setText(summary);
        more.setVisibility(page.hasMore() ? View.VISIBLE : View.GONE);
        more.setEnabled(page.hasMore());
    }

    private void cancel() {
        request++;
        if (pending != null) pending.cancel(true);
        pending = null;
    }

    private final class Results extends BaseAdapter {
        final List<DocumentSearch.Hit> hits = new ArrayList<>();

        @Override public int getCount() { return hits.size(); }
        @Override public DocumentSearch.Hit getItem(int position) { return hits.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row = convertView instanceof LinearLayout old ? old : column(context);
            row.removeAllViews();
            row.setPadding(dp(context, 4), dp(context, 11), dp(context, 4), dp(context, 11));
            DocumentSearch.Hit hit = getItem(position);
            if (scope == null && hit.section() >= 0) row.addView(label(context, hit.book().title(), 15, INK));
            SpannableString snippet = new SpannableString(hit.snippet());
            snippet.setSpan(new BackgroundColorSpan(context.getColor(R.color.beryf_search_match)),
                    hit.snippetStart(), hit.snippetEnd(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            TextView preview = text(context, snippet, 15, INK);
            preview.setMaxLines(3);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(preview);
            if (hit.section() >= 0 && hit.book().format() != DocumentStore.Format.MD) {
                String unit = hit.book().format() == DocumentStore.Format.PDF ? " ページ" : " 章";
                row.addView(text(context, (hit.section() + 1) + unit, 13, MUTED));
            }
            return row;
        }
    }
}
