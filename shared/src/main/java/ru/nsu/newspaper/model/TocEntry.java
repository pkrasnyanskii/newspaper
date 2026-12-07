package ru.nsu.newspaper.model;

import java.util.UUID;

/** An unplaced article has no page number. */
public record TocEntry(UUID articleId, String title, Integer pageNumber) {}
