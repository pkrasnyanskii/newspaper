package ru.nsu.newspaper.model;

import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

public record Advertisement(UUID id, String text, ImageAsset image) implements PageElement {
    public Advertisement {
        Objects.requireNonNull(id);
        text = Objects.requireNonNull(text).strip();
        if (text.isEmpty() && image == null) throw new IllegalArgumentException("Enter advertisement text or choose an image.");
    }

    @Override
    public Stream<ImageAsset> imageAssets() {
        return Stream.ofNullable(image);
    }
}
