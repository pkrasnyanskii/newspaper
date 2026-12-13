package ru.nsu.newspaper.model;

import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

public record ImageElement(UUID id, ImageAsset image) implements PageElement {
    public ImageElement {
        Objects.requireNonNull(id);
        Objects.requireNonNull(image);
    }

    @Override
    public Stream<ImageAsset> imageAssets() {
        return Stream.of(image);
    }
}
