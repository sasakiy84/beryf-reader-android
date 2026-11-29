package com.sasakiy84.beryfreader;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class PdfPages {
    record Line(RectF box, String text, boolean vertical, OcrLine.Kind kind) {}

    private PdfPages() {}

    static PdfRenderer open(File file) throws IOException {
        ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        try {
            return new PdfRenderer(descriptor);
        } catch (SecurityException error) {
            descriptor.close();
            throw new IOException("パスワード付きの PDF は開けません。", error);
        } catch (RuntimeException | IOException error) {
            descriptor.close();
            throw new IOException("PDF を開けませんでした。", error);
        }
    }

    static int pageCount(File file) throws IOException {
        try (PdfRenderer renderer = open(file)) {
            int count = renderer.getPageCount();
            if (count < 1) throw new IOException("PDF にページがありません。");
            return count;
        }
    }

    static Bitmap render(File file, int index, int longEdge) throws IOException {
        try (PdfRenderer renderer = open(file)) {
            return render(renderer, index, longEdge);
        }
    }

    static Bitmap render(PdfRenderer renderer, int index, int longEdge) {
        return renderRegion(renderer, index, null, longEdge);
    }

    static Bitmap renderRegion(PdfRenderer renderer, int index, RectF region, int longEdge) {
        try (PdfRenderer.Page page = renderer.openPage(index)) {
            RectF area = new RectF(0, 0, page.getWidth(), page.getHeight());
            if (region != null && !area.intersect(region.left * page.getWidth(), region.top * page.getHeight(),
                    region.right * page.getWidth(), region.bottom * page.getHeight())) {
                throw new IllegalArgumentException("PDF region is outside the page");
            }
            float scale = longEdge / Math.max(area.width(), area.height());
            int width = Math.max(1, Math.round(area.width() * scale));
            int height = Math.max(1, Math.round(area.height() * scale));
            Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            image.eraseColor(Color.WHITE);
            Matrix transform = new Matrix();
            transform.setTranslate(-area.left, -area.top);
            transform.postScale(scale, scale);
            try {
                page.render(image, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return image;
            } catch (RuntimeException error) {
                image.recycle();
                throw error;
            }
        }
    }

    static void save(File file, Bitmap page, List<OcrLine> lines) throws IOException, JSONException {
        JSONArray result = new JSONArray();
        for (OcrLine line : lines) {
            result.put(new JSONArray()
                    .put(line.left() / page.getWidth()).put(line.top() / page.getHeight())
                    .put(line.right() / page.getWidth()).put(line.bottom() / page.getHeight())
                    .put(line.text()).put(line.vertical()).put(line.kind().name()));
        }
        DocumentStore.writeAtomic(file, result.toString());
    }

    static List<Line> read(File file) throws IOException, JSONException {
        JSONArray result = new JSONArray(DocumentStore.readUtf8(file));
        List<Line> lines = new ArrayList<>(result.length());
        Set<RectF> imageRegions = new HashSet<>();
        for (int i = 0; i < result.length(); i++) {
            JSONArray line = result.getJSONArray(i);
            RectF box = new RectF((float) line.getDouble(0), (float) line.getDouble(1),
                    (float) line.getDouble(2), (float) line.getDouble(3));
            OcrLine.Kind kind = OcrLine.Kind.valueOf(line.getString(6));
            if (kind.isImage() && !imageRegions.add(box)) continue;
            lines.add(new Line(box, line.getString(4), line.getBoolean(5), kind));
        }
        return lines;
    }
}
