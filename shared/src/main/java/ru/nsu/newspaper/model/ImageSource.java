package ru.nsu.newspaper.model;

import java.util.stream.Stream;

/** Provides image assets owned by an object and its composed parts. */
public interface ImageSource {
    Stream<ImageAsset> imageAssets();
}
