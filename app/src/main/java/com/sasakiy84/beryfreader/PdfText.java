package com.sasakiy84.beryfreader;

import android.graphics.RectF;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.text.style.StyleSpan;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class PdfText {
    private PdfText() {}

    record Block(List<PdfPages.Line> text, PdfPages.Line image) {}

    static List<Block> blocks(List<PdfPages.Line> lines) {
        PdfCaptions.Layout captions = PdfCaptions.find(lines);
        List<Block> blocks = new ArrayList<>();
        List<PdfPages.Line> text = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            PdfPages.Line line = lines.get(i);
            List<PdfPages.Line> labels = captions.crops().get(i);
            if (line.kind().isImage() || labels != null) {
                if (!text.isEmpty()) {
                    blocks.add(new Block(text, null));
                    text = new ArrayList<>();
                }
                if (labels == null) {
                    blocks.add(new Block(List.of(), line));
                } else {
                    RectF crop = new RectF(line.box());
                    for (PdfPages.Line label : labels) crop.union(label.box());
                    blocks.add(new Block(labels, new PdfPages.Line(crop, "", line.vertical(), line.kind())));
                }
            } else if (line.kind() != OcrLine.Kind.CAPTION && isReadable(line)
                    && !captions.duplicateText().contains(i)) {
                text.add(line);
            }
        }
        if (!text.isEmpty()) blocks.add(new Block(text, null));
        return blocks;
    }

    static CharSequence reflow(List<PdfPages.Line> lines, Consumer<RectF> showOriginal) {
        return reflow(lines, showOriginal, false);
    }

    static CharSequence reflow(List<PdfPages.Line> lines, Consumer<RectF> showOriginal, boolean markParagraphs) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        LineSpacing horizontal = spacing(lines, false);
        LineSpacing vertical = spacing(lines, true);
        PdfPages.Line previous = null;
        for (PdfPages.Line line : lines) {
            if (!isReadable(line)) continue;
            if (previous != null) {
                String separator = separator(previous, line, line.vertical() ? vertical : horizontal);
                text.append(separator);
                if (markParagraphs && separator.equals("\n\n")) ReadingStyle.markParagraphEnd(text, text.length());
            }
            int start = text.length();
            text.append(line.text().strip());
            if (line.kind() == OcrLine.Kind.HEADING) {
                text.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), start, text.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (showOriginal != null) {
                text.setSpan(new ClickableSpan() {
                    @Override public void onClick(View widget) {
                        showOriginal.accept(line.box());
                    }

                    @Override public void updateDrawState(TextPaint paint) {
                        paint.setUnderlineText(false);
                    }
                }, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            previous = line;
        }
        return text;
    }

    static boolean isReadable(PdfPages.Line line) {
        return !line.text().isBlank() && line.kind() != OcrLine.Kind.PAGE_NUMBER
                && line.kind() != OcrLine.Kind.RUBY && !line.kind().isImage();
    }

    private record LineSpacing(float gap, float width) {}

    private static LineSpacing spacing(List<PdfPages.Line> lines, boolean vertical) {
        List<Float> gaps = new ArrayList<>();
        List<Float> widths = new ArrayList<>();
        PdfPages.Line previous = null;
        for (PdfPages.Line line : lines) {
            if (line.vertical() != vertical || line.kind() != OcrLine.Kind.TEXT || !isReadable(line)) {
                previous = null;
                continue;
            }
            widths.add(length(line));
            if (previous != null) {
                float thickness = Math.max(thickness(previous), thickness(line));
                float gap = gap(previous, line) / thickness;
                if (gap >= -0.25f && gap < 1.1f && Math.abs(leading(line) - leading(previous)) < thickness) {
                    gaps.add(gap);
                }
            }
            previous = line;
        }
        gaps.sort(Float::compare);
        widths.sort(Float::compare);
        return new LineSpacing(gaps.isEmpty() ? 0.2f : gaps.get((gaps.size() - 1) / 2),
                widths.size() < 3 ? 0 : widths.get(widths.size() / 2));
    }

    private static String separator(PdfPages.Line previous, PdfPages.Line next, LineSpacing spacing) {
        if (previous.kind() != next.kind() || previous.vertical() != next.vertical()) return "\n\n";
        if (next.kind() == OcrLine.Kind.TABLE) return "\n";
        float thickness = Math.max(thickness(previous), thickness(next));
        float gapRatio = gap(previous, next) / thickness;
        float indent = leading(next) - leading(previous);
        String preceding = previous.text().strip();
        int last = preceding.codePointBefore(preceding.length());
        int first = next.text().strip().codePointAt(0);
        boolean endsSentence = "。！？.!?」』".indexOf(last) >= 0;
        boolean shortLine = length(previous) < spacing.width * 0.79f;
        if (gapRatio > Math.max(0.8f, spacing.gap + 0.5f) || gapRatio < -0.75f
                || indent > thickness * 1.6f || indent < -thickness * 2.1f
                || next.text().startsWith("　") || (endsSentence && (shortLine || indent > thickness * 0.45f))) {
            return "\n\n";
        }
        return japanese(last) || japanese(first) || (last == '-' && Character.isLetter(first)) ? "" : " ";
    }

    private static float thickness(PdfPages.Line line) {
        return Math.max(0.001f, line.vertical() ? line.box().width() : line.box().height());
    }

    private static float length(PdfPages.Line line) {
        return line.vertical() ? line.box().height() : line.box().width();
    }

    private static float leading(PdfPages.Line line) {
        return line.vertical() ? line.box().top : line.box().left;
    }

    private static float gap(PdfPages.Line previous, PdfPages.Line next) {
        return next.vertical() ? previous.box().left - next.box().right : next.box().top - previous.box().bottom;
    }

    private static boolean japanese(int point) {
        Character.UnicodeScript script = Character.UnicodeScript.of(point);
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA || (point >= 0x3000 && point <= 0x303f)
                || (point >= 0xff01 && point <= 0xff60);
    }
}
