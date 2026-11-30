package com.sasakiy84.beryfreader;

import android.net.Uri;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Resolves the container and spine without extracting an EPUB archive onto the filesystem. */
record EpubBook(File file, List<String> chapters, String navigation, String ncx) {
    private static final int MAX_XML = 2 * 1024 * 1024;
    private static final int MAX_CHAPTER = 8 * 1024 * 1024;
    private static final int MAX_RESOURCE = 20 * 1024 * 1024;

    static EpubBook open(File file) throws IOException {
        try (ZipFile archive = new ZipFile(file)) {
            String packagePath = null;
            XmlPullParser container = xml(readEntry(archive, "META-INF/container.xml", MAX_XML));
            for (int event = container.next(); event != XmlPullParser.END_DOCUMENT; event = container.next()) {
                if (event == XmlPullParser.START_TAG && container.getName().equals("rootfile")) {
                    packagePath = resolve("", container.getAttributeValue(null, "full-path"));
                    break;
                }
            }
            if (packagePath == null) throw new IOException("EPUB の書誌情報がありません。");

            XmlPullParser packageXml = xml(readEntry(archive, packagePath, MAX_XML));
            Map<String, String> manifest = new HashMap<>();
            Map<String, String> ncxItems = new HashMap<>();
            List<String> spine = new ArrayList<>();
            String navigation = null;
            String ncxId = null;
            for (int event = packageXml.next(); event != XmlPullParser.END_DOCUMENT; event = packageXml.next()) {
                if (event != XmlPullParser.START_TAG) continue;
                if (packageXml.getName().equals("item")) {
                    String id = packageXml.getAttributeValue(null, "id");
                    String type = packageXml.getAttributeValue(null, "media-type");
                    String path = resolve(packagePath, packageXml.getAttributeValue(null, "href"));
                    if (id != null && path != null && ("application/xhtml+xml".equals(type) || "text/html".equals(type))) {
                        manifest.put(id, path);
                        if (EpubContents.hasToken(packageXml.getAttributeValue(null, "properties"), "nav")) {
                            navigation = path;
                        }
                    } else if (id != null && path != null && "application/x-dtbncx+xml".equals(type)) {
                        ncxItems.put(id, path);
                    }
                } else if (packageXml.getName().equals("spine")) {
                    ncxId = packageXml.getAttributeValue(null, "toc");
                } else if (packageXml.getName().equals("itemref")
                        && !"no".equals(packageXml.getAttributeValue(null, "linear"))) {
                    spine.add(packageXml.getAttributeValue(null, "idref"));
                }
            }
            List<String> chapters = new ArrayList<>();
            for (String id : spine) {
                String path = manifest.get(id);
                if (path != null && archive.getEntry(path) != null) chapters.add(path);
            }
            if (chapters.isEmpty()) throw new IOException("EPUB に読める章がありません。");
            String ncx = ncxItems.get(ncxId);
            return new EpubBook(file, List.copyOf(chapters), navigation, ncx);
        } catch (XmlPullParserException error) {
            throw new IOException("EPUB の構成を読み込めませんでした。", error);
        }
    }

    List<ContentsEntry> contents() throws IOException {
        if (navigation == null && ncx == null) return List.of();
        try (ZipFile archive = new ZipFile(file)) {
            List<ContentsEntry> entries = readContents(archive, navigation, true);
            return entries.isEmpty() ? readContents(archive, ncx, false) : entries;
        }
    }

    private List<ContentsEntry> readContents(ZipFile archive, String path, boolean nav) {
        if (path == null) return List.of();
        try {
            return EpubContents.read(xml(readEntry(archive, path, MAX_XML)), path, nav, chapters);
        } catch (IOException | XmlPullParserException error) {
            return List.of();
        }
    }

    String chapter(int index) throws IOException {
        try (ZipFile archive = new ZipFile(file)) {
            return chapter(archive, index);
        }
    }

    String chapter(ZipFile archive, int index) throws IOException {
        byte[] bytes = readEntry(archive, chapters.get(index), MAX_CHAPTER);
        if (bytes.length >= 2 && ((bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe)
                || (bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff))) {
            return new String(bytes, StandardCharsets.UTF_16);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    byte[] resource(String path) throws IOException {
        try (ZipFile archive = new ZipFile(file)) {
            return readEntry(archive, path, MAX_RESOURCE);
        }
    }

    static String mimeForResource(String path) {
        int dot = path.lastIndexOf('.');
        if (dot == -1) return null;
        return switch (path.substring(dot).toLowerCase(Locale.ROOT)) {
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".gif" -> "image/gif";
            case ".webp" -> "image/webp";
            case ".avif" -> "image/avif";
            case ".svg" -> "image/svg+xml";
            default -> null;
        };
    }

    static String resolve(String base, String href) {
        if (href == null || href.isBlank()) return null;
        Uri uri = Uri.parse(href);
        String path = uri.getPath();
        if (uri.getScheme() != null || uri.getAuthority() != null || path == null || path.isEmpty()
                || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) return null;
        String joined = path.startsWith("/") ? path : base.substring(0, base.lastIndexOf('/') + 1) + path;
        ArrayDeque<String> entries = new ArrayDeque<>();
        for (String part : joined.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (entries.isEmpty()) return null;
                entries.removeLast();
            } else {
                entries.addLast(part);
            }
        }
        return entries.isEmpty() ? null : String.join("/", entries);
    }

    private static XmlPullParser xml(byte[] bytes) throws XmlPullParserException {
        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        parser.setInput(new ByteArrayInputStream(bytes), null);
        return parser;
    }

    private static byte[] readEntry(ZipFile archive, String path, int limit) throws IOException {
        ZipEntry entry = archive.getEntry(path);
        if (entry == null || entry.isDirectory() || entry.getSize() > limit) {
            throw new IOException("EPUB 内のファイルを読み込めませんでした。");
        }
        try (InputStream input = archive.getInputStream(entry)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("EPUB 内のファイルが大きすぎます。");
            return bytes;
        }
    }
}
