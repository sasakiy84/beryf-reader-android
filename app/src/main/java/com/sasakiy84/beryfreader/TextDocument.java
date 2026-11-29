package com.sasakiy84.beryfreader;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.Html;
import android.text.SpannableStringBuilder;

import com.caverock.androidsvg.SVG;
import com.caverock.androidsvg.SVGParseException;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

/** Converts Markdown and EPUB chapters into selectable text with local illustrations. */
final class TextDocument {
    private static final int MAX_IMAGE_EDGE = 1800;
    private static final Pattern HEAD = Pattern.compile("(?is)<head(?:\\s+[^>]*)?>.*?</head\\s*>");
    private static final Pattern HIDDEN = Pattern.compile("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>");

    static {
        SVG.setInternalEntitiesEnabled(false);
    }

    private TextDocument() {}

    static SpannableStringBuilder markdown(String source) {
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        var extensions = List.of(TablesExtension.create());
        var document = Parser.builder().extensions(extensions).maxOpenBlockParsers(100).build().parse(source);
        String markup = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true)
                .build().render(document);
        return parse(markup, null);
    }

    static SpannableStringBuilder epub(EpubBook book, int index, Resources resources, int width) throws IOException {
        String base = book.chapters().get(index);
        return parse(epubBody(book, index), new Illustrations(book, base, resources, Math.min(width, MAX_IMAGE_EDGE)));
    }

    static String epubText(EpubBook book, int index) throws IOException {
        return parse(epubBody(book, index), null).toString();
    }

    private static String epubBody(EpubBook book, int index) throws IOException {
        return HIDDEN.matcher(HEAD.matcher(book.chapter(index)).replaceFirst("")).replaceAll("");
    }

    private static SpannableStringBuilder parse(String markup, Html.ImageGetter images) {
        return new SpannableStringBuilder(Html.fromHtml(markup, Html.FROM_HTML_MODE_COMPACT,
                images, new TableRows()));
    }

    private static final class TableRows implements Html.TagHandler {
        private boolean hasCell;

        @Override public void handleTag(boolean opening, String tag, Editable text, org.xml.sax.XMLReader reader) {
            if (tag.equals("tr")) {
                if (opening) hasCell = false;
                else text.append('\n');
            } else if (opening && (tag.equals("td") || tag.equals("th"))) {
                if (hasCell) text.append("  │  ");
                hasCell = true;
            }
        }
    }

    private static final class Illustrations implements Html.ImageGetter {
        private final EpubBook book;
        private final String base;
        private final Resources resources;
        private final int maxWidth;
        private int remainingPixels = 8_000_000;

        Illustrations(EpubBook book, String base, Resources resources, int maxWidth) {
            this.book = book;
            this.base = base;
            this.resources = resources;
            this.maxWidth = Math.max(1, maxWidth);
        }

        @Override public Drawable getDrawable(String source) {
            String path = EpubBook.resolve(base, source);
            String mime = path == null ? null : EpubBook.mimeForResource(path);
            if (mime == null || remainingPixels <= 0) return null;
            try {
                byte[] contents = book.resource(path);
                Bitmap image = mime.equals("image/svg+xml") ? renderSvg(contents) : decodeRaster(contents);
                if (image == null) return null;
                remainingPixels -= image.getWidth() * image.getHeight();
                BitmapDrawable drawable = new BitmapDrawable(resources, image);
                float scale = Math.min(1f, maxWidth / (float) image.getWidth());
                drawable.setBounds(0, 0, Math.max(1, Math.round(image.getWidth() * scale)),
                        Math.max(1, Math.round(image.getHeight() * scale)));
                return drawable;
            } catch (IOException | SVGParseException | RuntimeException error) {
                return null;
            }
        }

        private Bitmap decodeRaster(byte[] contents) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(contents, 0, contents.length, options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(options.outWidth, options.outHeight) / sample > MAX_IMAGE_EDGE
                    || (long) (options.outWidth / sample) * (options.outHeight / sample) > remainingPixels) {
                sample *= 2;
            }
            options.inSampleSize = sample;
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(contents, 0, contents.length, options);
        }

        private Bitmap renderSvg(byte[] contents) throws SVGParseException {
            SVG svg = SVG.getFromInputStream(new ByteArrayInputStream(contents));
            RectF box = svg.getDocumentViewBox();
            float width = svg.getDocumentWidth();
            float height = svg.getDocumentHeight();
            if (width <= 0 || height <= 0) {
                width = box == null ? 1 : box.width();
                height = box == null ? 1 : box.height();
            }
            if (width <= 0 || height <= 0 || !Float.isFinite(width) || !Float.isFinite(height)) return null;
            float scale = Math.min(Math.min(maxWidth / width, MAX_IMAGE_EDGE / height),
                    (float) Math.sqrt(remainingPixels / ((double) width * height)));
            int pixelsWide = Math.max(1, (int) (width * scale));
            int pixelsHigh = Math.max(1, (int) (height * scale));
            Bitmap bitmap = Bitmap.createBitmap(pixelsWide, pixelsHigh, Bitmap.Config.ARGB_8888);
            try {
                new Canvas(bitmap).drawPicture(svg.renderToPicture(pixelsWide, pixelsHigh));
                return bitmap;
            } catch (RuntimeException error) {
                bitmap.recycle();
                throw error;
            }
        }
    }
}
