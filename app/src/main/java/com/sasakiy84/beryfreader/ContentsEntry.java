package com.sasakiy84.beryfreader;

import java.util.ArrayList;
import java.util.List;

record ContentsEntry(String title, int depth, int section, String fragment) {
    boolean hasDestination() {
        return section >= 0;
    }

    static List<ContentsEntry> visible(List<ContentsEntry> entries) {
        List<ContentsEntry> result = new ArrayList<>();
        int nextDepth = -1;
        for (int index = entries.size() - 1; index >= 0; index--) {
            ContentsEntry entry = entries.get(index);
            boolean named = entry.title() != null && !entry.title().isBlank();
            if ((named && entry.hasDestination()) || nextDepth > entry.depth()) {
                if (named) result.add(entry);
                nextDepth = entry.depth();
            }
        }
        return List.copyOf(result.reversed());
    }
}
