package com.sasakiy84.beryfreader;

import android.icu.text.Edits;
import android.icu.text.Normalizer2;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class JapaneseSearch {
    private static final Normalizer2 NORMALIZER = Normalizer2.getNFKCCasefoldInstance();
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}\u0085]+");

    record Range(int start, int end) {}

    private JapaneseSearch() {}

    static String fold(CharSequence text) {
        StringBuilder result = new StringBuilder(text.length());
        appendKanaFolded(result, NORMALIZER.normalize(text));
        return result.toString();
    }

    static String cleanQuery(String query) { return WHITESPACE.matcher(query).replaceAll(" ").strip(); }

    static List<String> terms(String query) {
        String folded = cleanQuery(fold(query));
        if (folded.isEmpty()) return List.of();
        return Arrays.stream(folded.split(" ")).distinct()
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    static Pattern matches(List<String> terms) {
        if (terms.isEmpty()) return Pattern.compile("(?!)");
        String alternatives = terms.stream().map(Pattern::quote).collect(Collectors.joining("|"));
        return Pattern.compile("(?:" + alternatives + ")(?![\u3099\u309A])");
    }

    static int findTerm(String source, String term) {
        for (int start = source.indexOf(term); start >= 0; start = source.indexOf(term, start + 1)) {
            int end = start + term.length();
            if (end == source.length() || (source.charAt(end) != '\u3099' && source.charAt(end) != '\u309A')) return start;
        }
        return -1;
    }

    static final class Text {
        final String original;
        final String folded;
        private final Edits.Iterator offsets;

        Text(CharSequence source) {
            original = source.toString();
            StringBuilder value = new StringBuilder(original.length());
            Edits edits = new Edits();
            int nextCancellationCheck = 0;
            for (int start = 0; start < original.length(); ) {
                if (start >= nextCancellationCheck) {
                    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                    nextCancellationCheck = start + 1024;
                }
                int first = original.codePointAt(start);
                int firstEnd = start + Character.charCount(first);
                int end = firstEnd;
                while (end < original.length() && !NORMALIZER.hasBoundaryBefore(original.codePointAt(end))) {
                    end += Character.charCount(original.codePointAt(end));
                }
                int before = value.length();
                if (end == firstEnd && first < 128) {
                    value.append((char) Character.toLowerCase(first));
                } else if (end == firstEnd && NORMALIZER.isInert(first)) {
                    appendKanaFolded(value, first);
                } else {
                    appendKanaFolded(value, NORMALIZER.normalize(original.subSequence(start, end)));
                }
                int length = value.length() - before;
                if (length == end - start && end == firstEnd) edits.addUnchanged(length);
                else edits.addReplace(end - start, length);
                start = end;
            }
            folded = value.toString();
            offsets = edits.getFineIterator();
        }

        Range originalRange(int start, int end) {
            offsets.findDestinationIndex(start);
            int first = offsets.sourceIndex() + (offsets.hasChange() ? 0 : start - offsets.destinationIndex());
            offsets.findDestinationIndex(end - 1);
            int last = offsets.sourceIndex() + (offsets.hasChange() ? offsets.oldLength() : end - offsets.destinationIndex());
            return new Range(first, last);
        }
    }

    private static void appendKanaFolded(StringBuilder target, String input) {
        for (int offset = 0; offset < input.length(); ) {
            int cp = input.codePointAt(offset);
            appendKanaFolded(target, cp);
            offset += Character.charCount(cp);
        }
    }

    private static void appendKanaFolded(StringBuilder target, int cp) {
        if ((cp >= 0x30A1 && cp <= 0x30F6) || cp == 0x30FD || cp == 0x30FE) {
            target.appendCodePoint(cp - 0x60);
        } else if (cp >= 0x30F7 && cp <= 0x30FA) {
            target.appendCodePoint(cp - 0x68).append('\u3099');
        } else {
            target.appendCodePoint(cp);
        }
    }
}
