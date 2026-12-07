package ru.nsu.newspaper.model;

import java.util.Objects;
import java.util.UUID;

public record ImageElement(UUID id, ImageAsset image) implements PageElement {
    public ImageElement {
        Objects.requireNonNull(id);
        Objects.requireNonNull(image);
    }
}
