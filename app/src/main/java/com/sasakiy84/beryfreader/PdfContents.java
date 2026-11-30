package com.sasakiy84.beryfreader;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.cos.COSDictionary;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

final class PdfContents {
    private record Node(PDOutlineItem item, int depth) {}

    private PdfContents() {}

    static List<ContentsEntry> read(Context context, File file, int sections) throws IOException {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        MemoryUsageSetting memory = MemoryUsageSetting.setupMixed(16 * 1024 * 1024)
                .setTempDir(context.getCacheDir());
        try (PDDocument document = PDDocument.load(file, memory)) {
            var outline = document.getDocumentCatalog().getDocumentOutline();
            if (outline == null || outline.getFirstChild() == null) return List.of();

            var pages = new IdentityHashMap<COSDictionary, Integer>();
            int index = 0;
            for (PDPage page : document.getPages()) {
                if (index >= sections || Thread.currentThread().isInterrupted()) break;
                pages.put(page.getCOSObject(), index++);
            }

            List<ContentsEntry> entries = new ArrayList<>();
            var visited = Collections.newSetFromMap(new IdentityHashMap<COSDictionary, Boolean>());
            var remaining = new ArrayDeque<Node>();
            remaining.push(new Node(outline.getFirstChild(), 0));
            while (!remaining.isEmpty() && !Thread.currentThread().isInterrupted()) {
                Node node = remaining.pop();
                PDOutlineItem item = node.item();
                if (!visited.add(item.getCOSObject())) continue;
                entries.add(new ContentsEntry(item.getTitle(), node.depth(), destination(document, item, pages), null));
                PDOutlineItem sibling = item.getNextSibling();
                PDOutlineItem child = item.getFirstChild();
                if (sibling != null) remaining.push(new Node(sibling, node.depth()));
                if (child != null) remaining.push(new Node(child, node.depth() + 1));
            }
            return ContentsEntry.visible(entries);
        }
    }

    private static int destination(PDDocument document, PDOutlineItem item, IdentityHashMap<COSDictionary, Integer> pages) {
        try {
            PDPage page = item.findDestinationPage(document);
            return page == null ? -1 : pages.getOrDefault(page.getCOSObject(), -1);
        } catch (IOException | RuntimeException error) {
            return -1;
        }
    }
}
