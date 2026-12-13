package ru.nsu.newspaper.model;

import java.util.UUID;

public sealed interface PageElement extends ImageSource permits Article, Advertisement, ImageElement {
    UUID id();
}
