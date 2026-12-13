package ru.nsu.newspaper.model;

import java.util.Objects;
import java.util.stream.Stream;

public record Cover(String title, ImageAsset image) implements ImageSource {
    public Cover(String title) {
        this(title, null);
    }

    public Cover {
        Objects.requireNonNull(title, "title");
    }

    @Override
    public Stream<ImageAsset> imageAssets() {
        return Stream.ofNullable(image);
    }
}
