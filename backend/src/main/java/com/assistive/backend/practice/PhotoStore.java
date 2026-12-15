package com.assistive.backend.practice;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

@Component
public class PhotoStore {
    private final Path directory;

    public PhotoStore(@Value("${assistive.grading.directory:data/grading-photos}") String directory) {
        this.directory = Path.of(directory);
    }

    public String save(byte[] bytes, String contentType) throws IOException {
        Files.createDirectories(directory);
        String name = UUID.randomUUID() + extension(contentType);
        Files.write(directory.resolve(name), bytes);
        return name;
    }

    public byte[] read(String storedName) throws IOException {
        if (storedName == null || storedName.isBlank() || storedName.contains("/") || storedName.contains("\\")
                || storedName.contains("..")) {
            throw new IOException("照片不存在");
        }
        Path root = directory.toAbsolutePath().normalize();
        Path path = root.resolve(storedName).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            throw new IOException("照片不存在");
        }
        return Files.readAllBytes(path);
    }

    private static String extension(String contentType) {
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (type.contains("png")) {
            return ".png";
        }
        if (type.contains("webp")) {
            return ".webp";
        }
        return ".jpg";
    }
}
