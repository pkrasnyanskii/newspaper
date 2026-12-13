package ru.nsu.newspaper.server.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.nsu.newspaper.model.ImageAsset;
import ru.nsu.newspaper.model.Issue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import java.util.zip.CRC32;

/** Reads and writes the Stage 1 .issue archive. */
public final class IssueStorage {
    private static final int MAX_RECOVERY_BYTES = 4096;
    private static final int MAX_JSON_BYTES = 20 * 1024 * 1024;
    private static final long MAX_IMAGE_BYTES = 128L * 1024 * 1024;

    private final ObjectMapper mapper = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(MAX_JSON_BYTES).build())
            .build());
    private final IssueDocument document = new IssueDocument(mapper);

    public void validate(Issue issue) throws IOException {
        if (document.encode(issue).length > MAX_JSON_BYTES) {
            throw new IOException("Issue text exceeds the 20 MB file limit.");
        }
        if (images(issue).values().stream().mapToLong(ImageAsset::byteSize).sum() > MAX_IMAGE_BYTES) {
            throw new IOException("Issue images exceed the 128 MB file limit.");
        }
    }

    public void save(Issue issue, Path file) throws IOException {
        writeArchive(issue, file, null);
    }

    public void saveRecovery(Issue issue, Path file, String currentFile) throws IOException {
        var metadata = mapper.createObjectNode();
        metadata.put("currentFile", currentFile);
        metadata.put("savedAt", Instant.now().toString());
        writeArchive(issue, file, mapper.writeValueAsBytes(metadata));
    }

    private void writeArchive(Issue issue, Path file, byte[] recoveryMetadata) throws IOException {
        Objects.requireNonNull(issue, "issue");
        Objects.requireNonNull(file, "file");
        Path target = file.toAbsolutePath();
        Path parent = target.getParent();
        Path temporary = Files.createTempFile(parent, ".newspaper-", ".tmp");
        try {
            byte[] json = document.encode(issue);
            if (json.length > MAX_JSON_BYTES) {
                throw new IOException("Issue text exceeds the 20 MB file limit.");
            }
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temporary))) {
                zip.putNextEntry(new ZipEntry("issue.json"));
                zip.write(json);
                zip.closeEntry();
                if (recoveryMetadata != null) {
                    zip.putNextEntry(new ZipEntry("recovery.json"));
                    zip.write(recoveryMetadata);
                    zip.closeEntry();
                }
                long totalBytes = 0;
                for (ImageAsset image : images(issue).values()) {
                    byte[] bytes = image.bytes();
                    totalBytes += bytes.length;
                    if (totalBytes > MAX_IMAGE_BYTES) {
                        throw new IOException("Issue images exceed the 128 MB file limit.");
                    }
                    CRC32 crc = new CRC32();
                    crc.update(bytes);
                    ZipEntry imageEntry = new ZipEntry(image.archivePath());
                    imageEntry.setMethod(ZipEntry.STORED);
                    imageEntry.setSize(bytes.length);
                    imageEntry.setCompressedSize(bytes.length);
                    imageEntry.setCrc(crc.getValue());
                    zip.putNextEntry(imageEntry);
                    zip.write(bytes);
                    zip.closeEntry();
                }
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                throw new IOException("Atomic save is unavailable for " + parent, e);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public Issue open(Path file) throws IOException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            return readIssue(zip);
        }
    }

    public record RecoveryArchive(Issue issue, String currentFile) {}

    public RecoveryArchive openRecovery(Path path) throws IOException {
        try (ZipFile zip = new ZipFile(path.toFile())) {
            var entry = zip.getEntry("recovery.json");
            String currentFile = entry == null ? null : readRecoveryFileName(zip, entry);
            return new RecoveryArchive(readIssue(zip), currentFile);
        }
    }

    private String readRecoveryFileName(ZipFile zip, ZipEntry entry) throws IOException {
        JsonNode metadata = mapper.readTree(readEntry(zip, entry, MAX_RECOVERY_BYTES, "recovery.json"));
        if (metadata == null || !metadata.isObject()) throw new IOException("Invalid recovery metadata");
        JsonNode file = metadata.path("currentFile");
        if (!file.isNull() && !file.isTextual()) throw new IOException("Invalid recovery file name");
        JsonNode savedAt = metadata.path("savedAt");
        if (!savedAt.isTextual()) throw new IOException("Missing recovery timestamp");
        try {
            Instant.parse(savedAt.textValue());
        } catch (DateTimeParseException e) {
            throw new IOException("Invalid recovery timestamp", e);
        }
        return file.asText(null);
    }

    private Issue readIssue(ZipFile zip) throws IOException {
        byte[] data = readEntry(zip, zip.getEntry("issue.json"), MAX_JSON_BYTES, "issue.json");
        return document.decode(data, new ArchiveImages(zip)::read);
    }

    private static byte[] readEntry(ZipFile zip, ZipEntry entry, int limit, String name) throws IOException {
        if (entry == null || entry.isDirectory() || entry.getSize() > limit) {
            throw new IOException("Missing or invalid " + name);
        }
        try (InputStream input = zip.getInputStream(entry)) {
            byte[] data = input.readNBytes(limit + 1);
            if (data.length > limit) throw new IOException(name + " is too large");
            return data;
        }
    }

    private static Map<String, ImageAsset> images(Issue issue) {
        Map<String, ImageAsset> images = new LinkedHashMap<>();
        issue.imageAssets().forEach(image -> images.putIfAbsent(image.archivePath(), image));
        return images;
    }

    private static final class ArchiveImages {
        private final ZipFile zip;
        private final Map<String, ImageAsset> loaded = new LinkedHashMap<>();
        private long totalBytes;

        ArchiveImages(ZipFile zip) {
            this.zip = zip;
        }

        ImageAsset read(JsonNode reference) throws IOException {
            if (!reference.isTextual() || !reference.textValue().matches("images/[a-f0-9]{64}\\.(png|jpg)")) {
                throw new IOException("Invalid image reference");
            }
            String path = reference.textValue();
            ImageAsset existing = loaded.get(path);
            if (existing != null) return existing;
            ZipEntry entry = zip.getEntry(path);
            if (entry == null || entry.isDirectory() || entry.getSize() > ImageAsset.MAX_BYTES) {
                throw new IOException("Missing or oversized image: " + path);
            }
            byte[] bytes;
            try (InputStream input = zip.getInputStream(entry)) {
                bytes = input.readNBytes(ImageAsset.MAX_BYTES + 1);
            }
            totalBytes += bytes.length;
            if (totalBytes > MAX_IMAGE_BYTES) throw new IOException("Issue images exceed the 128 MB file limit.");
            ImageAsset image = ImageAsset.fromBytes(bytes);
            if (!image.archivePath().equals(path)) throw new IOException("Image content does not match its reference");
            loaded.put(path, image);
            return image;
        }
    }

}
