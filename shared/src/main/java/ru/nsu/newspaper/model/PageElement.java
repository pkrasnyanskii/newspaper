package ru.nsu.newspaper.model;

import java.util.UUID;

public sealed interface PageElement permits Article, Advertisement, ImageElement {
    UUID id();
}
