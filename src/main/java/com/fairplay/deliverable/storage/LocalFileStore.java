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
    private final Path root;
    public LocalFileStore(@Value("${app.deliverables.storage-root}") String directory) {
        try {
            Path configured = Path.of(directory).toAbsolutePath().normalize();
            Files.createDirectories(configured);
            root = configured.toRealPath();
            Path originals = root.resolve("originals");
            Files.createDirectories(originals);
            if (Files.isSymbolicLink(originals)) throw new IOException("Invalid storage directory");
        } catch (IOException exception) { throw new IllegalStateException("산출물 비공개 저장 디렉터리를 준비하지 못했습니다.", exception); }
    }
    private Path path(String key) {
        if (key == null || !key.matches("originals/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw DeliverableException.storageFailure();
        }
        Path path = root.resolve(key);
        if (Files.isSymbolicLink(path.getParent()) || Files.isSymbolicLink(path)) throw DeliverableException.storageFailure();
        return path;
    }
    public void write(String key, byte[] bytes) {
        try { Files.write(path(key), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE); }
        catch (IOException exception) { throw DeliverableException.storageFailure(); }
    }
    public boolean exists(String key) { return Files.isRegularFile(path(key), LinkOption.NOFOLLOW_LINKS); }
    public InputStream open(String key) {
        try { return Files.newInputStream(path(key)); }
        catch (IOException exception) { throw DeliverableException.fileNotFound(); }
    }
    public void delete(String key) {
        try { Files.deleteIfExists(path(key)); }
        catch (IOException exception) { throw DeliverableException.storageFailure(); }
    }
}
