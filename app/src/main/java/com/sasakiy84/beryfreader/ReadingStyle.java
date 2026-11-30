package com.sasakiy84.beryfreader;

import android.content.SharedPreferences;
import android.graphics.Paint;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.LineHeightSpan;
import android.widget.TextView;

record ReadingStyle(int textSize, int lineGap, int paragraphGap) {
    static final String TEXT_SIZE = "textSize";
    static final String LINE_GAP = "lineGap";
    static final String PARAGRAPH_GAP = "paragraphGap";
    static final int STANDARD = -1;
    static final int MIN_TEXT_SIZE = 14;
    static final int MAX_TEXT_SIZE = 32;
    static final int MAX_LINE_GAP = 24;
    static final int MAX_PARAGRAPH_GAP = 48;

    private static final class ParagraphBreak {}

    static ReadingStyle read(SharedPreferences preferences) {
        return new ReadingStyle(
                Math.max(MIN_TEXT_SIZE, Math.min(MAX_TEXT_SIZE, preferences.getInt(TEXT_SIZE, 20))),
                Math.max(STANDARD, Math.min(MAX_LINE_GAP, preferences.getInt(LINE_GAP, STANDARD))),
                Math.max(STANDARD, Math.min(MAX_PARAGRAPH_GAP, preferences.getInt(PARAGRAPH_GAP, STANDARD))));
    }

    boolean adjustsParagraphs() {
        return paragraphGap != STANDARD;
    }

    static void markParagraphEnd(Spannable text, int end) {
        if (end > 0 && text.charAt(end - 1) == '\n') {
            text.setSpan(new ParagraphBreak(), end - 1, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    void display(TextView view, CharSequence text, boolean pdf) {
        int linePixels = ReaderUi.dp(view.getContext(), lineGap == STANDARD ? (pdf ? 7 : 6) : lineGap);
        float multiplier = lineGap == STANDARD ? (pdf ? 1.12f : 1.1f) : 1f;
        view.setTextSize(textSize);
        view.setLineSpacing(linePixels, multiplier);
        view.setText(adjustsParagraphs() && text instanceof Spanned spans
                ? withParagraphGaps(spans, ReaderUi.dp(view.getContext(), paragraphGap), linePixels, multiplier) : text);
    }

    private static CharSequence withParagraphGaps(Spanned source, int gap, int linePixels, float multiplier) {
        var breaks = source.getSpans(0, source.length(), ParagraphBreak.class);
        if (breaks.length == 0) return source;
        int bodyEnd = source.length();
        while (bodyEnd > 0 && source.charAt(bodyEnd - 1) == '\n') bodyEnd--;
        var text = new SpannableStringBuilder(source);
        for (ParagraphBreak boundary : breaks) {
            int position = source.getSpanStart(boundary);
            if (position >= bodyEnd) continue;
            boolean emptyLine = position > 0 && text.charAt(position - 1) == '\n';
            var height = new ParagraphHeight(position, gap, linePixels, multiplier, emptyLine);
            text.setSpan(height, position, position + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return text;
    }

    private record ParagraphHeight(int position, int gap, int linePixels, float multiplier, boolean emptyLine)
            implements LineHeightSpan {
        @Override public void chooseHeight(CharSequence text, int start, int end, int spanStart, int vertical,
                Paint.FontMetricsInt font) {
            if (position < start || position >= end) return;
            if (emptyLine) {
                // TextView adds its line spacing after applying spans, even to an empty line.
                int height = (int) Math.ceil((gap - linePixels) / multiplier);
                font.top = font.ascent = 0;
                font.bottom = font.descent = height;
            } else {
                int extra = Math.round(gap / multiplier);
                font.descent += extra;
                font.bottom += extra;
            }
        }
    }
}
