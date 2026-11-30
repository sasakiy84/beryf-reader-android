package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;

final class PdfThumbnails extends BaseAdapter {
    private final Activity context;
    private final File file;
    private final int count;
    private final int current;
    private final ExecutorService renderer = Executors.newSingleThreadExecutor();
    private final LruCache<Integer, Bitmap> thumbnails = new LruCache<>(32);
    private boolean dismissed;

    private PdfThumbnails(Activity context, File file, int count, int current) {
        this.context = context;
        this.file = file;
        this.count = count;
        this.current = current;
    }

    static void show(Activity context, File file, int count, int current, IntConsumer pick) {
        PdfThumbnails adapter = new PdfThumbnails(context, file, count, current);
        GridView grid = new GridView(context);
        var bounds = context.getWindowManager().getCurrentWindowMetrics().getBounds();
        int columns = Math.max(1, (bounds.width() - dp(context, 56)) / dp(context, 114));
        grid.setContentDescription("ページ一覧");
        grid.setBackgroundResource(PAPER);
        grid.setNumColumns(columns);
        grid.setHorizontalSpacing(dp(context, 8));
        grid.setVerticalSpacing(dp(context, 8));
        grid.setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12));
        grid.setAdapter(adapter);
        grid.setSelection(current);

        AlertDialog dialog = new AlertDialog.Builder(context).setView(grid).create();
        grid.setOnItemClickListener((parent, view, position, id) -> {
            dialog.dismiss();
            pick.accept(position);
        });
        dialog.setOnDismissListener(ignored -> {
            adapter.dismissed = true;
            adapter.renderer.shutdownNow();
            adapter.thumbnails.evictAll();
        });
        dialog.show();
        int rows = 1 + (count - 1) / columns;
        int maxHeight = Math.min(dp(context, 640), Math.round(bounds.height() * 0.8f));
        var window = dialog.getWindow();
        View decor = window.getDecorView();
        int inset = Math.max(dp(context, 32), decor.getPaddingTop() + decor.getPaddingBottom());
        int height = (int) Math.min(maxHeight, inset + dp(context, 24) + (long) rows * dp(context, 158));
        window.setLayout(-1, height);
    }

    @Override public int getCount() { return count; }
    @Override public Integer getItem(int position) { return position; }
    @Override public long getItemId(int position) { return position; }

    @Override public View getView(int position, View convertView, ViewGroup parent) {
        Cell cell = convertView instanceof Cell old ? old : new Cell();
        if (cell.request != null) cell.request.cancel(true);
        cell.position = position;
        cell.number.setText(String.valueOf(position + 1));
        cell.setContentDescription("ページ " + (position + 1));
        boolean selected = position == current;
        cell.setStateDescription(selected ? "表示中" : null);
        var border = surface(context, SURFACE, selected ? INK : STROKE);
        if (selected) border.setStroke(dp(context, 2), context.getColor(INK));
        cell.setBackground(border);

        Bitmap cached = thumbnails.get(position);
        cell.preview.setImageBitmap(cached);
        if (cached == null && !dismissed) {
            cell.request = renderer.submit(() -> render(position, cell));
        }
        return cell;
    }

    private void render(int position, Cell cell) {
        try {
            Bitmap bitmap = PdfPages.render(file, position, 256);
            context.runOnUiThread(() -> {
                if (dismissed || cell.position != position) {
                    bitmap.recycle();
                    return;
                }
                thumbnails.put(position, bitmap);
                cell.preview.setImageBitmap(bitmap);
            });
        } catch (Exception | OutOfMemoryError error) {
            android.util.Log.w("BeryfReader", "Could not render page thumbnail", error);
        }
    }

    private final class Cell extends LinearLayout {
        final ImageView preview;
        final TextView number;
        Future<?> request;
        int position;

        Cell() {
            super(context);
            setOrientation(VERTICAL);
            setPadding(dp(context, 7), dp(context, 7), dp(context, 7), dp(context, 4));
            preview = new ImageView(context);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(preview, new LinearLayout.LayoutParams(-1, dp(context, 115)));
            number = text(context, "", 13, INK);
            number.setGravity(Gravity.CENTER);
            number.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(number, new LinearLayout.LayoutParams(-1, dp(context, 24)));
        }
    }
}
