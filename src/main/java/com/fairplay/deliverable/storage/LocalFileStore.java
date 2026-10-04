package com.fairplay.deliverable.storage;

import com.fairplay.deliverable.exception.DeliverableException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LocalFileStore {
    private final Path storageRoot;
    public LocalFileStore(@Value("${app.deliverables.storage-root}") String storageDirectory) {
        try {
            Path configuredStoragePath = Path.of(storageDirectory).toAbsolutePath().normalize();
            Files.createDirectories(configuredStoragePath);
            storageRoot = configuredStoragePath.toRealPath();
            Path originalFilesDirectory = storageRoot.resolve("originals");
            Files.createDirectories(originalFilesDirectory);
            if (Files.isSymbolicLink(originalFilesDirectory)) throw new IOException("Invalid storage directory");
        } catch (IOException exception) { throw new IllegalStateException("산출물 비공개 저장 디렉터리를 준비하지 못했습니다.", exception); }
    }
    private Path resolveValidatedFilePath(String fileKey) {
        if (fileKey == null || !fileKey.matches("originals/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw DeliverableException.storageFailure();
        }
        Path filePath = storageRoot.resolve(fileKey);
        if (Files.isSymbolicLink(filePath.getParent()) || Files.isSymbolicLink(filePath)) throw DeliverableException.storageFailure();
        return filePath;
    }
    public void write(String fileKey, byte[] fileBytes) {
        try { Files.write(resolveValidatedFilePath(fileKey), fileBytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE); }
        catch (IOException exception) { throw DeliverableException.storageFailure(); }
    }
    public boolean exists(String fileKey) { return Files.isRegularFile(resolveValidatedFilePath(fileKey), LinkOption.NOFOLLOW_LINKS); }
    public InputStream open(String fileKey) {
        try { return Files.newInputStream(resolveValidatedFilePath(fileKey)); }
        catch (IOException exception) { throw DeliverableException.fileNotFound(); }
    }
    public void delete(String fileKey) {
        try { Files.deleteIfExists(resolveValidatedFilePath(fileKey)); }
        catch (IOException exception) { throw DeliverableException.storageFailure(); }
    }
}
