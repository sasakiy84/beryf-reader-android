package com.sasakiy84.beryfreader;

import android.graphics.RectF;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.view.View;

import java.util.List;
import java.util.function.Consumer;

final class PdfText {
    private PdfText() {}

    static CharSequence reflow(List<PdfPages.Line> lines, Consumer<RectF> showOriginal) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        PdfPages.Line previous = null;
        for (PdfPages.Line line : lines) {
            if (line.text().isBlank() || line.kind() == OcrLine.Kind.RUBY) continue;
            if (previous != null) text.append(separator(previous, line));
            int start = text.length();
            text.append(line.text().strip());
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

    private static String separator(PdfPages.Line previous, PdfPages.Line next) {
        RectF a = previous.box();
        RectF b = next.box();
        if (previous.kind() != OcrLine.Kind.TEXT || next.kind() != OcrLine.Kind.TEXT
                || previous.vertical() != next.vertical()) return "\n";
        if (next.vertical()) {
            float width = Math.max(a.width(), b.width());
            if (a.left - b.right > width * 1.3f || b.right > a.right + width
                    || Math.abs(b.top - a.top) > width * 1.9f) return "\n\n";
        } else {
            float height = Math.max(a.height(), b.height());
            if (b.top - a.bottom > height * 0.85f || b.top < a.top - height * 0.4f
                    || Math.abs(b.left - a.left) > height * 1.1f) return "\n\n";
        }
        int last = previous.text().stripTrailing().codePointBefore(previous.text().stripTrailing().length());
        int first = next.text().stripLeading().codePointAt(0);
        return japanese(last) || japanese(first) ? "" : " ";
    }

    private static boolean japanese(int point) {
        Character.UnicodeScript script = Character.UnicodeScript.of(point);
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA || (point >= 0x3000 && point <= 0x303f)
                || (point >= 0xff01 && point <= 0xff60);
    }
}
