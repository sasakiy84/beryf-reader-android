package com.sasakiy84.beryfreader;

import android.graphics.RectF;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Associates OCR captions with adjacent figures and tables on the original page. */
final class PdfCaptions {
    private static final Pattern NUMBERED_LABEL = Pattern.compile(
            "^(図|表|Fig(?:ure)?\\.?|Table)[\\s　]*\\p{Nd}", Pattern.CASE_INSENSITIVE);

    record Layout(Map<Integer, List<PdfPages.Line>> crops, Set<Integer> duplicateText) {}

    private PdfCaptions() {}

    static Layout find(List<PdfPages.Line> lines) {
        var captionLines = lines.stream().filter(line -> line.kind() == OcrLine.Kind.CAPTION).toList();
        if (captionLines.isEmpty()) return new Layout(Map.of(), Set.of());

        var duplicates = new HashSet<Integer>();
        var images = new ArrayList<Integer>();
        var obstacles = new ArrayList<PdfPages.Line>();
        for (int i = 0; i < lines.size(); i++) {
            PdfPages.Line line = lines.get(i);
            if (line.kind().isImage()) {
                images.add(i);
                obstacles.add(line);
            } else if (line.kind() != OcrLine.Kind.CAPTION && PdfText.isReadable(line)) {
                if (captionLines.stream().anyMatch(caption -> coversLine(caption.box(), line.box()))) {
                    duplicates.add(i);
                } else {
                    obstacles.add(line);
                }
            }
        }

        var groups = new ArrayList<Caption>();
        for (int i = 0; i < lines.size(); i++) {
            PdfPages.Line line = lines.get(i);
            if (line.kind() != OcrLine.Kind.CAPTION) continue;
            Caption group = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            if (group != null && group.canAppend(line, obstacles)) group.append(line);
            else groups.add(new Caption(i, line));
        }

        var crops = new HashMap<Integer, List<PdfPages.Line>>();
        for (Caption caption : groups) {
            int anchor = caption.anchor;
            float best = Float.POSITIVE_INFINITY;
            for (int index : images) {
                float score = caption.distanceTo(lines.get(index), obstacles);
                if (score < best) {
                    anchor = index;
                    best = score;
                }
            }
            crops.computeIfAbsent(anchor, ignored -> new ArrayList<>()).addAll(caption.lines);
        }
        return new Layout(crops, duplicates);
    }

    private static final class Caption {
        final int anchor;
        final boolean vertical;
        final RectF bounds = new RectF();
        final List<PdfPages.Line> lines = new ArrayList<>();
        private final OcrLine.Kind labelledKind;
        private float thickness;

        Caption(int anchor, PdfPages.Line line) {
            this.anchor = anchor;
            vertical = line.vertical();
            labelledKind = kindFromLabel(line);
            append(line);
        }

        boolean canAppend(PdfPages.Line line, List<PdfPages.Line> obstacles) {
            if (line.vertical() != vertical || kindFromLabel(line) != null) return false;
            RectF box = inReadingAxes(line.box(), vertical);
            float distance = gap(bounds, box);
            return alignment(bounds, box) >= 0.6f
                    && distance <= Math.max(thickness, box.height()) * 1.15f
                    && (distance == 0 || !obstructed(box, obstacles));
        }

        void append(PdfPages.Line line) {
            RectF box = inReadingAxes(line.box(), vertical);
            bounds.union(box);
            thickness = Math.max(thickness, box.height());
            lines.add(line);
        }

        float distanceTo(PdfPages.Line image, List<PdfPages.Line> obstacles) {
            RectF box = inReadingAxes(image.box(), vertical);
            float alignment = alignment(bounds, box);
            float distance = gap(bounds, box);
            float limit = Math.min(0.065f, Math.max(0.012f, thickness * 2.5f));
            if (alignment < 0.55f || distance > limit || (distance > 0 && obstructed(box, obstacles))) {
                return Float.POSITIVE_INFINITY;
            }
            float labelPenalty = labelledKind != null && labelledKind != image.kind() ? 0.45f : 0f;
            return distance / limit + (1f - alignment) * 0.35f + labelPenalty;
        }

        private boolean obstructed(RectF box, List<PdfPages.Line> obstacles) {
            RectF between = new RectF(Math.max(box.left, bounds.left), Math.min(box.bottom, bounds.bottom),
                    Math.min(box.right, bounds.right), Math.max(box.top, bounds.top));
            for (PdfPages.Line obstacle : obstacles) {
                if (RectF.intersects(between, inReadingAxes(obstacle.box(), vertical))) return true;
            }
            return false;
        }
    }

    private static OcrLine.Kind kindFromLabel(PdfPages.Line line) {
        var matcher = NUMBERED_LABEL.matcher(line.text().stripLeading());
        if (!matcher.find()) return null;
        String label = matcher.group(1);
        return label.equals("表") || label.equalsIgnoreCase("Table") ? OcrLine.Kind.TABLE_IMAGE : OcrLine.Kind.FIGURE;
    }

    private static RectF inReadingAxes(RectF box, boolean vertical) {
        return vertical ? new RectF(box.top, box.left, box.bottom, box.right) : box;
    }

    private static float alignment(RectF first, RectF second) {
        float shared = Math.min(first.right, second.right) - Math.max(first.left, second.left);
        return shared / Math.max(0.001f, Math.min(first.width(), second.width()));
    }

    private static float gap(RectF first, RectF second) {
        return Math.max(0, Math.max(first.top, second.top) - Math.min(first.bottom, second.bottom));
    }

    private static boolean coversLine(RectF caption, RectF line) {
        float width = Math.min(caption.right, line.right) - Math.max(caption.left, line.left);
        float height = Math.min(caption.bottom, line.bottom) - Math.max(caption.top, line.top);
        return width > 0 && height > 0 && width * height >= line.width() * line.height() * 0.75f;
    }
}
