package com.sasakiy84.beryfreader;

import android.net.Uri;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipFile;

final class EpubPages {
    private static final Set<String> UNSPLITTABLE = Set.of("pre", "table", "svg", "math", "figure");

    private record Element(String tag, int start, int end, Element outer, boolean unsplittable) {}
    private record Boundary(int position, int heading, Element outer) {
        boolean canSplit() { return outer == null || !outer.unsplittable(); }
    }
    private record OutlineLink(int depth, Boundary boundary) {}
    private record Page(int chapter, int start, int end, Element outer) {}
    private record Chapter(List<Page> pages, Map<String, Boundary> anchors) {}

    record Link(int page, String fragment) {}

    private final EpubBook book;
    private final List<Page> pages = new ArrayList<>();
    private final List<Integer> chapterStarts = new ArrayList<>();
    private final List<Map<String, Integer>> chapterLinks = new ArrayList<>();
    private final List<ContentsEntry> contents;
    private int cachedChapter = -1;
    private String cachedMarkup;

    private EpubPages(EpubBook book) throws IOException {
        this.book = book;
        List<ContentsEntry> outline = book.contents();
        Map<Integer, List<ContentsEntry>> chapterOutlines = new HashMap<>();
        for (ContentsEntry entry : outline) {
            if (entry.hasDestination()) {
                chapterOutlines.computeIfAbsent(entry.section(), ignored -> new ArrayList<>()).add(entry);
            }
        }
        try (ZipFile archive = new ZipFile(book.file())) {
            for (int index = 0; index < book.chapters().size(); index++) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                var entries = chapterOutlines.getOrDefault(index, List.of());
                Chapter chapter;
                try {
                    chapter = split(TextDocument.epubBody(book.chapter(archive, index)), index, entries);
                } catch (IOException error) {
                    // Keep the spine position of a chapter that fails to load.
                    chapter = new Chapter(List.of(new Page(index, 0, Integer.MAX_VALUE, null)), Map.of());
                }
                int first = pages.size();
                chapterStarts.add(first);
                var links = new HashMap<String, Integer>();
                for (var anchor : chapter.anchors().entrySet()) {
                    links.put(anchor.getKey(), first + containingPage(chapter.pages(), anchor.getValue().position()));
                }
                chapterLinks.add(links);
                pages.addAll(chapter.pages());
            }
        }
        contents = outline.stream().map(entry -> entry.hasDestination()
                ? new ContentsEntry(entry.title(), entry.depth(), pageFor(entry.section(), entry.fragment()), entry.fragment())
                : entry).toList();
    }

    static EpubPages open(EpubBook book) throws IOException {
        return new EpubPages(book);
    }

    EpubBook book() { return book; }
    int count() { return pages.size(); }
    int chapter(int page) { return pages.get(page).chapter(); }
    int firstPage(int chapter) { return chapterStarts.get(chapter); }
    String path(int page) { return book.chapters().get(chapter(page)); }
    List<ContentsEntry> contents() { return contents; }

    Link link(int page, String href) {
        String reference = href.strip();
        String path = reference.startsWith("#") ? path(page) : EpubBook.resolve(path(page), reference);
        int chapter = path == null ? -1 : book.chapters().indexOf(path);
        if (chapter < 0) return null;
        String fragment = Uri.parse(reference).getFragment();
        return new Link(pageFor(chapter, fragment), fragment == null || fragment.isEmpty() ? null : fragment);
    }

    private int pageFor(int chapter, String fragment) {
        return fragment == null ? firstPage(chapter) : chapterLinks.get(chapter).getOrDefault(fragment, firstPage(chapter));
    }

    synchronized String markup(int index) throws IOException {
        Page page = pages.get(index);
        if (cachedChapter != page.chapter()) {
            cachedMarkup = TextDocument.epubBody(book, page.chapter());
            cachedChapter = page.chapter();
        }
        return slice(cachedMarkup, page);
    }

    static String firstPageMarkup(EpubBook book) throws IOException {
        String markup = TextDocument.epubBody(book, 0);
        List<ContentsEntry> outline = book.contents().stream().filter(entry -> entry.section() == 0).toList();
        return slice(markup, split(markup, 0, outline).pages().getFirst());
    }

    private static String slice(String markup, Page page) {
        int end = Math.min(markup.length(), page.end());
        if (page.outer() == null) return markup.substring(page.start(), end);
        var openings = new ArrayList<Element>();
        for (Element parent = page.outer(); parent != null; parent = parent.outer()) openings.add(parent);
        var result = new StringBuilder();
        for (Element opening : openings.reversed()) result.append(markup, opening.start(), opening.end());
        return result.append(markup, page.start(), end).toString();
    }

    private static int containingPage(List<Page> pages, int position) {
        int low = 0;
        int high = pages.size();
        while (low + 1 < high) {
            int middle = low + (high - low) / 2;
            if (pages.get(middle).start() <= position) low = middle;
            else high = middle;
        }
        return low;
    }

    private static Chapter split(String markup, int chapter, List<ContentsEntry> outline) {
        var anchors = new HashMap<String, Boundary>();
        var headings = new ArrayList<Boundary>();
        var content = new BitSet();
        var tags = TextDocument.TAG.matcher(markup);
        var attributes = TextDocument.ATTRIBUTE.matcher(markup);
        Element outer = null;
        int previous = 0;
        while (tags.find()) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            markText(content, markup, previous, tags.start());
            previous = tags.end();
            String name = tags.group(2);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            if (!tags.group(1).isEmpty()) {
                outer = close(outer, name);
                continue;
            }
            if (name.equals("img") || name.equals("svg")) content.set(tags.start());
            int heading = headingLevel(name);
            var ids = TextDocument.anchorNames(tags, attributes);
            if (heading > 0 || !ids.isEmpty()) {
                var boundary = new Boundary(tags.start(), heading, outer);
                if (heading > 0 && boundary.canSplit()) headings.add(boundary);
                for (String id : ids) anchors.putIfAbsent(id, boundary);
            }
            if (!TextDocument.VOID_TAGS.contains(name) && markup.charAt(tags.end() - 2) != '/') {
                boolean unsplittable = UNSPLITTABLE.contains(name) || outer != null && outer.unsplittable();
                outer = new Element(name, tags.start(), tags.end(), outer, unsplittable);
            }
        }
        markText(content, markup, previous, markup.length());

        var pages = new ArrayList<Page>();
        int start = 0;
        Element parents = null;
        for (Boundary boundary : boundaries(outline, anchors, headings).values()) {
            int first = content.nextSetBit(start);
            if (first < 0 || first >= boundary.position() || content.nextSetBit(boundary.position()) < 0) continue;
            pages.add(new Page(chapter, start, boundary.position(), parents));
            start = boundary.position();
            parents = boundary.outer();
        }
        pages.add(new Page(chapter, start, markup.length(), parents));
        return new Chapter(pages, anchors);
    }

    private static TreeMap<Integer, Boundary> boundaries(List<ContentsEntry> outline, Map<String, Boundary> anchors,
            List<Boundary> headings) {
        var links = new ArrayList<OutlineLink>();
        int depth = Integer.MAX_VALUE;
        for (ContentsEntry entry : outline) {
            String fragment = entry.fragment();
            Boundary target = fragment == null || fragment.isEmpty() ? null : anchors.get(fragment);
            if (target != null || fragment == null || fragment.isEmpty()) depth = Math.min(depth, entry.depth());
            if (target != null && target.canSplit()) links.add(new OutlineLink(entry.depth(), target));
        }
        var result = new TreeMap<Integer, Boundary>();
        boolean nested = false;
        int heading = Integer.MAX_VALUE;
        for (OutlineLink link : links) {
            if (link.depth() > depth + 1) continue;
            Boundary target = link.boundary();
            result.put(target.position(), target);
            if (link.depth() > depth) nested = true;
            else if (target.heading() > 0) heading = Math.min(heading, target.heading());
        }
        if (!nested) {
            if (heading == Integer.MAX_VALUE) {
                for (Boundary item : headings) heading = Math.min(heading, item.heading());
            }
            int subheading = Integer.MAX_VALUE;
            for (Boundary item : headings) {
                if (item.heading() > heading) subheading = Math.min(subheading, item.heading());
            }
            for (Boundary item : headings) {
                if (item.heading() == heading || item.heading() == subheading) result.put(item.position(), item);
            }
        }
        return result;
    }

    private static int headingLevel(String tag) {
        if (tag.length() != 2 || tag.charAt(0) != 'h') return 0;
        int level = tag.charAt(1) - '0';
        return level >= 1 && level <= 6 ? level : 0;
    }

    private static Element close(Element outer, String tag) {
        for (Element element = outer; element != null; element = element.outer()) {
            if (element.tag().equals(tag)) return element.outer();
        }
        return outer;
    }

    private static void markText(BitSet content, String markup, int start, int end) {
        for (int index = start; index < end; index++) {
            char character = markup.charAt(index);
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character)) {
                content.set(index);
                return;
            }
        }
    }
}
