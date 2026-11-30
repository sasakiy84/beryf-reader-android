package com.sasakiy84.beryfreader;

import android.net.Uri;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class EpubContents {
    private static final String EPUB_NAMESPACE = "http://www.idpf.org/2007/ops";

    private static final class Item {
        final int xmlDepth;
        final int position;
        String title;
        String href;

        Item(int xmlDepth, int position) {
            this.xmlDepth = xmlDepth;
            this.position = position;
        }
    }

    private EpubContents() {}

    static List<ContentsEntry> read(XmlPullParser xml, String base, boolean nav, List<String> chapters)
            throws IOException, XmlPullParserException {
        for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next()) {
            if (event != XmlPullParser.START_TAG) continue;
            boolean contents = nav
                    ? xml.getName().equals("nav") && hasToken(xml.getAttributeValue(EPUB_NAMESPACE, "type"), "toc")
                    : xml.getName().equals("navMap");
            if (contents) {
                var positions = new HashMap<String, Integer>();
                for (int index = 0; index < chapters.size(); index++) positions.putIfAbsent(chapters.get(index), index);
                return ContentsEntry.visible(readItems(xml, base, nav, positions));
            }
        }
        return List.of();
    }

    static boolean hasToken(String value, String token) {
        if (value == null) return false;
        for (String part : value.split("\\s+")) {
            if (part.equals(token)) return true;
        }
        return false;
    }

    private static List<ContentsEntry> readItems(XmlPullParser xml, String base, boolean nav,
            Map<String, Integer> positions) throws IOException, XmlPullParserException {
        int container = xml.getDepth();
        String itemTag = nav ? "li" : "navPoint";
        List<ContentsEntry> entries = new ArrayList<>();
        var items = new ArrayDeque<Item>();
        for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next()) {
            if (event == XmlPullParser.END_TAG && xml.getDepth() == container) break;
            if (event == XmlPullParser.START_TAG && xml.getName().equals(itemTag)) {
                items.push(new Item(xml.getDepth(), entries.size()));
                entries.add(null);
            } else if (!items.isEmpty()) {
                Item item = items.peek();
                if (event == XmlPullParser.END_TAG && xml.getDepth() == item.xmlDepth) {
                    items.pop();
                    entries.set(item.position, entry(item, items.size(), base, positions));
                } else if (event == XmlPullParser.START_TAG && xml.getDepth() == item.xmlDepth + 1) {
                    readItem(xml, nav, item);
                }
            }
        }
        return entries;
    }

    private static void readItem(XmlPullParser xml, boolean nav, Item item) throws IOException, XmlPullParserException {
        String tag = xml.getName();
        if (nav && tag.equals("a")) {
            item.href = xml.getAttributeValue(null, "href");
            item.title = readLabel(xml);
        } else if ((nav && tag.equals("span")) || (!nav && tag.equals("navLabel") && item.title == null)) {
            item.title = readLabel(xml);
        } else if (!nav && tag.equals("content")) {
            item.href = xml.getAttributeValue(null, "src");
        }
    }

    private static String readLabel(XmlPullParser xml) throws IOException, XmlPullParserException {
        int depth = xml.getDepth();
        var label = new StringBuilder();
        for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next()) {
            if (event == XmlPullParser.END_TAG && xml.getDepth() == depth) break;
            if (event == XmlPullParser.TEXT) label.append(xml.getText());
            if (event == XmlPullParser.START_TAG && xml.getName().equals("img")) {
                String alt = xml.getAttributeValue(null, "alt");
                if (alt != null) label.append(alt);
            }
        }
        return label.toString().strip().replaceAll("\\s+", " ");
    }

    private static ContentsEntry entry(Item item, int depth, String base, Map<String, Integer> positions) {
        String href = item.href == null ? "" : item.href.strip();
        String path = href.startsWith("#") ? base : EpubBook.resolve(base, href);
        int section = path == null ? -1 : positions.getOrDefault(path, -1);
        return new ContentsEntry(item.title, depth, section, section < 0 ? null : Uri.parse(href).getFragment());
    }
}
