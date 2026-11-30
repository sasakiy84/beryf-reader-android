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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Converts Markdown and EPUB chapters into selectable text with local illustrations. */
final class TextDocument {
    private static final int MAX_IMAGE_EDGE = 1800;
    private static final Pattern HEAD = Pattern.compile("(?is)<head(?:\\s+[^>]*)?>.*?</head\\s*>");
    private static final Pattern HIDDEN = Pattern.compile("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>");
    static final Pattern TAG = Pattern.compile(
            "<!--(?s:.*?)-->|<\\?(?s:.*?)\\?>|<!(?i:doctype)[^>]*>"
                    + "|<(/?)([a-zA-Z][\\w:.-]*)(?:[^<>\"']++|\"[^\"]*\"|'[^']*')*+>");
    private static final Pattern PRE_START = Pattern.compile("(?i)<pre(?=[\\s/>])");
    private static final Pattern TAG_OR_LINE_BREAK = Pattern.compile(TAG.pattern() + "|\\r\\n?|\\n");
    static final Pattern ATTRIBUTE = Pattern.compile(
            "\\s+([\\w:.-]+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?");
    static final Set<String> VOID_TAGS = Set.of("area", "base", "br", "col", "embed", "hr",
            "img", "input", "link", "meta", "param", "source", "track", "wbr");
    private static final String ANCHOR_TAG = "beryf-jump";
    private static final String BEFORE_PARAGRAPH = "beryf-paragraph-before";
    private static final String AFTER_PARAGRAPH = "beryf-paragraph-after";
    private static final Set<String> PARAGRAPH_TAGS = Set.of("p", "div", "blockquote",
            "h1", "h2", "h3", "h4", "h5", "h6");

    record EpubSection(SpannableStringBuilder text, int anchor) {}

    static {
        SVG.setInternalEntitiesEnabled(false);
    }

    private TextDocument() {}

    static SpannableStringBuilder markdown(String source) {
        return markdown(source, false);
    }

    static SpannableStringBuilder markdown(String source, boolean markParagraphs) {
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        var extensions = List.of(TablesExtension.create());
        var document = Parser.builder().extensions(extensions).maxOpenBlockParsers(100).build().parse(source);
        String markup = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true)
                .build().render(document);
        if (markParagraphs) markup = trackParagraphBreaks(markup);
        return new SpannableStringBuilder(Html.fromHtml(markup, Html.FROM_HTML_MODE_COMPACT, null,
                new DocumentTags(false, markParagraphs)));
    }

    static EpubSection epub(EpubPages pages, int index, Resources resources, int width, String fragment,
            boolean markParagraphs) throws IOException {
        var images = new Illustrations(pages.book(), pages.path(index), resources, Math.min(width, MAX_IMAGE_EDGE),
                MAX_IMAGE_EDGE, 8_000_000);
        return parseEpub(pages.markup(index), images, fragment, markParagraphs);
    }

    static SpannableStringBuilder epubPreview(EpubBook book, Resources resources, int width, int height, int length)
            throws IOException {
        String body = EpubPages.firstPageMarkup(book);
        return parseEpub(body.substring(0, Math.min(length, body.length())),
                new Illustrations(book, book.chapters().get(0), resources, width, height, 900_000), null, false).text();
    }

    static String epubText(EpubPages pages, int index) throws IOException {
        return parseEpub(pages.markup(index), null, null, false).text().toString();
    }

    static String epubBody(EpubBook book, int index) throws IOException {
        return epubBody(book.chapter(index));
    }

    static String epubBody(String markup) {
        return HIDDEN.matcher(HEAD.matcher(markup).replaceFirst("")).replaceAll("");
    }

    private static EpubSection parseEpub(String markup, Html.ImageGetter images, String fragment, boolean markParagraphs) {
        String body = preservePreformattedLineBreaks(markup);
        int marker = fragment == null || fragment.isEmpty() ? -1 : anchorPosition(body, fragment);
        if (marker >= 0) {
            body = body.substring(0, marker) + "<" + ANCHOR_TAG + "></" + ANCHOR_TAG + ">"
                    + body.substring(marker);
        }
        if (markParagraphs) body = trackParagraphBreaks(body);
        DocumentTags tags = new DocumentTags(marker >= 0, markParagraphs);
        var text = Html.fromHtml(body, Html.FROM_HTML_MODE_LEGACY, images, tags);
        return new EpubSection(new SpannableStringBuilder(text), tags.anchor);
    }

    private static String trackParagraphBreaks(String markup) {
        Matcher tags = TAG.matcher(markup);
        StringBuilder result = new StringBuilder(markup.length());
        while (tags.find()) {
            String name = tags.group(2);
            if (name == null || !PARAGRAPH_TAGS.contains(name.toLowerCase(Locale.ROOT))) continue;
            String block = "<" + BEFORE_PARAGRAPH + "></" + BEFORE_PARAGRAPH + ">"
                    + tags.group() + "<" + AFTER_PARAGRAPH + "></" + AFTER_PARAGRAPH + ">";
            tags.appendReplacement(result, Matcher.quoteReplacement(block));
        }
        return tags.appendTail(result).toString();
    }

    private static String preservePreformattedLineBreaks(String markup) {
        if (!PRE_START.matcher(markup).find()) return markup;
        // Html.fromHtml collapses newlines even inside pre elements.
        Matcher tokens = TAG_OR_LINE_BREAK.matcher(markup);
        StringBuilder result = new StringBuilder(markup.length());
        boolean preformatted = false;
        while (tokens.find()) {
            if ("pre".equalsIgnoreCase(tokens.group(2))) {
                preformatted = tokens.group(1).isEmpty() && markup.charAt(tokens.end() - 2) != '/';
                String block = "<" + tokens.group(1) + "div" + markup.substring(tokens.end(2), tokens.end());
                tokens.appendReplacement(result, Matcher.quoteReplacement(block));
            } else if (preformatted && markup.charAt(tokens.start()) != '<') {
                tokens.appendReplacement(result, "<br>");
            }
        }
        return tokens.appendTail(result).toString();
    }

    private static int anchorPosition(String body, String fragment) {
        Matcher tags = TAG.matcher(body);
        Matcher attributes = ATTRIBUTE.matcher(body);
        while (tags.find()) {
            String tag = tags.group(2);
            if (tag == null || !tags.group(1).isEmpty()) continue;
            if (anchorNames(tags, attributes).contains(fragment)) {
                return body.charAt(tags.end() - 2) == '/' || VOID_TAGS.contains(tag) ? tags.start() : tags.end();
            }
        }
        return -1;
    }

    static List<String> anchorNames(Matcher tag, Matcher attributes) {
        List<String> names = null;
        attributes.region(tag.end(2), tag.end() - 1);
        while (attributes.find()) {
            String name = attributes.group(1);
            if (!name.equals("id") && !name.equals("xml:id") && !(tag.group(2).equalsIgnoreCase("a") && name.equals("name"))) {
                continue;
            }
            String value = attributes.group(2);
            if (value == null) value = attributes.group(3);
            if (value == null) value = attributes.group(4);
            if (value == null || value.isEmpty()) continue;
            if (value.contains("&")) value = Html.fromHtml(value, Html.FROM_HTML_MODE_COMPACT).toString();
            if (names == null) names = new ArrayList<>();
            names.add(value);
        }
        return names == null ? List.of() : names;
    }

    private static final class DocumentTags implements Html.TagHandler {
        private final boolean locateAnchor;
        private final boolean markParagraphs;
        private boolean hasCell;
        private int anchor = -1;
        private int beforeParagraph = -1;

        DocumentTags(boolean locateAnchor, boolean markParagraphs) {
            this.locateAnchor = locateAnchor;
            this.markParagraphs = markParagraphs;
        }

        @Override public void handleTag(boolean opening, String tag, Editable text, org.xml.sax.XMLReader reader) {
            if (locateAnchor && opening && anchor == -1 && tag.equals(ANCHOR_TAG)) {
                anchor = text.length();
            } else if (markParagraphs && opening && tag.equals(BEFORE_PARAGRAPH)) {
                beforeParagraph = text.length();
            } else if (markParagraphs && opening && tag.equals(AFTER_PARAGRAPH)) {
                if (beforeParagraph >= 0 && text.length() > beforeParagraph) {
                    ReadingStyle.markParagraphEnd(text, text.length());
                }
                beforeParagraph = -1;
            } else if (tag.equals("tr")) {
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
        private final int maxHeight;
        private int remainingPixels;

        Illustrations(EpubBook book, String base, Resources resources, int maxWidth, int maxHeight, int maxPixels) {
            this.book = book;
            this.base = base;
            this.resources = resources;
            this.maxWidth = Math.max(1, maxWidth);
            this.maxHeight = maxHeight;
            remainingPixels = maxPixels;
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
                float scale = Math.min(1f, Math.min(maxWidth / (float) image.getWidth(), maxHeight / (float) image.getHeight()));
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
            float scale = Math.min(Math.min(maxWidth / width, maxHeight / height),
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
