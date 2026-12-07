package ru.nsu.newspaper.model;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;

public final class TableOfContents {
    private TableOfContents() {}

    public static List<TocEntry> of(Issue issue) {
        var numbers = new HashMap<UUID, Integer>();
        for (int i = 0; i < issue.pages().size(); i++) {
            for (Page.Placement placement : issue.pages().get(i).placements()) {
                numbers.put(placement.elementId(), i + 1);
            }
        }
        return issue.articles().stream().map(article ->
                new TocEntry(article.id(), article.title(), numbers.get(article.id()))).toList();
    }
}
