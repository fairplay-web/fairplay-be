package com.fairplay.deliverable.storage;

import com.fairplay.deliverable.exception.DeliverableException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import javax.imageio.ImageIO;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class FilePreparationService {
    public static final long MAX_FILE_BYTES = 10485760;
    private final FileCleanupService cleanup;
    private final LocalFileStore files;

    public PreparedFile prepare(MultipartFile file) {
        if (file == null || file.isEmpty()) throw DeliverableException.invalidRequest();
        if (file.getSize() > MAX_FILE_BYTES) throw DeliverableException.tooLarge();
        String filename = file.getOriginalFilename();
        if (filename == null || filename.isBlank() || filename.length() > 255 || filename.contains("/")
                || filename.contains("\\") || filename.codePoints().anyMatch(Character::isISOControl)) {
            throw DeliverableException.invalidFile();
        }
        byte[] bytes;
        try (var stream = file.getInputStream()) { bytes = stream.readNBytes((int) MAX_FILE_BYTES + 1); }
        catch (IOException exception) { throw DeliverableException.invalidFile(); }
        if (bytes.length > MAX_FILE_BYTES) throw DeliverableException.tooLarge();
        if (bytes.length == 0) throw DeliverableException.invalidRequest();
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String mime = validate(bytes, extension);
        String hash;
        try { hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
        String key = "originals/" + UUID.randomUUID();
        cleanup.reserve(key);
        try { files.write(key, bytes); }
        catch (RuntimeException exception) { cleanup.discard(key); throw exception; }
        return new PreparedFile(key, filename, mime, (long) bytes.length, hash);
    }

    private String validate(byte[] bytes, String extension) {
        try {
            return switch (extension) {
                case "pdf" -> {
                    if (!starts(bytes, new byte[]{'%', 'P', 'D', 'F', '-'})) throw DeliverableException.invalidFile();
                    try (PDDocument pdf = Loader.loadPDF(bytes)) {
                        if (pdf.getNumberOfPages() < 1) throw DeliverableException.invalidFile();
                        for (var page : pdf.getPages()) page.getMediaBox();
                    }
                    yield "application/pdf";
                }
                case "png", "jpg", "jpeg" -> {
                    byte[] signature = extension.equals("png") ? new byte[]{(byte)137,80,78,71,13,10,26,10}
                            : new byte[]{(byte)255,(byte)216,(byte)255};
                    if (!starts(bytes, signature)) throw DeliverableException.invalidFile();
                    try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                        var readers = ImageIO.getImageReaders(input);
                        if (!readers.hasNext()) throw DeliverableException.invalidFile();
                        var reader = readers.next();
                        try {
                            reader.setInput(input);
                            if ((long) reader.getWidth(0) * reader.getHeight(0) > 40000000L) throw DeliverableException.invalidFile();
                            if (reader.read(0) == null) throw DeliverableException.invalidFile();
                        } finally { reader.dispose(); }
                    }
                    yield extension.equals("png") ? "image/png" : "image/jpeg";
                }
                case "txt", "md" -> {
                    String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
                    if (text.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
                        throw DeliverableException.invalidFile();
                    }
                    yield extension.equals("md") ? "text/markdown" : "text/plain";
                }
                default -> throw DeliverableException.invalidFile();
            };
        } catch (IOException | IllegalArgumentException exception) { throw DeliverableException.invalidFile(); }
    }
    private boolean starts(byte[] bytes, byte[] signature) {
        return bytes.length >= signature.length && Arrays.equals(Arrays.copyOf(bytes, signature.length), signature);
    }
}
