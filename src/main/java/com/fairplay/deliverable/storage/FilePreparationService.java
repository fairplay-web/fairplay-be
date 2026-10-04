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
    private final FileCleanupService fileCleanupService;
    private final LocalFileStore localFileStore;

    public PreparedFile prepare(MultipartFile uploadedFile) {
        if (uploadedFile == null || uploadedFile.isEmpty()) throw DeliverableException.invalidRequest();
        if (uploadedFile.getSize() > MAX_FILE_BYTES) throw DeliverableException.tooLarge();
        String originalFilename = uploadedFile.getOriginalFilename();
        if (originalFilename == null || originalFilename.isBlank() || originalFilename.length() > 255 || originalFilename.contains("/")
                || originalFilename.contains("\\") || originalFilename.codePoints().anyMatch(Character::isISOControl)) {
            throw DeliverableException.invalidFile();
        }
        byte[] fileBytes;
        try (var stream = uploadedFile.getInputStream()) { fileBytes = stream.readNBytes((int) MAX_FILE_BYTES + 1); }
        catch (IOException exception) { throw DeliverableException.invalidFile(); }
        if (fileBytes.length > MAX_FILE_BYTES) throw DeliverableException.tooLarge();
        if (fileBytes.length == 0) throw DeliverableException.invalidRequest();
        String extension = originalFilename.substring(originalFilename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String contentType = validateFileAndResolveContentType(fileBytes, extension);
        String sha256;
        try { sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(fileBytes)); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
        String fileKey = "originals/" + UUID.randomUUID();
        fileCleanupService.reservePreparedFileCleanup(fileKey);
        try { localFileStore.write(fileKey, fileBytes); }
        catch (RuntimeException exception) { fileCleanupService.schedulePreparedFileCleanupNow(fileKey); throw exception; }
        return new PreparedFile(fileKey, originalFilename, contentType, (long) fileBytes.length, sha256);
    }

    private String validateFileAndResolveContentType(byte[] fileBytes, String extension) {
        try {
            return switch (extension) {
                case "pdf" -> {
                    if (!hasFileSignature(fileBytes, new byte[]{'%', 'P', 'D', 'F', '-'})) throw DeliverableException.invalidFile();
                    try (PDDocument pdf = Loader.loadPDF(fileBytes)) {
                        if (pdf.getNumberOfPages() < 1) throw DeliverableException.invalidFile();
                        for (var page : pdf.getPages()) page.getMediaBox();
                    }
                    yield "application/pdf";
                }
                case "png", "jpg", "jpeg" -> {
                    byte[] signature = extension.equals("png") ? new byte[]{(byte)137,80,78,71,13,10,26,10}
                            : new byte[]{(byte)255,(byte)216,(byte)255};
                    if (!hasFileSignature(fileBytes, signature)) throw DeliverableException.invalidFile();
                    try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(fileBytes))) {
                        var imageReaders = ImageIO.getImageReaders(input);
                        if (!imageReaders.hasNext()) throw DeliverableException.invalidFile();
                        var imageReader = imageReaders.next();
                        try {
                            imageReader.setInput(input);
                            if ((long) imageReader.getWidth(0) * imageReader.getHeight(0) > 40000000L) throw DeliverableException.invalidFile();
                            if (imageReader.read(0) == null) throw DeliverableException.invalidFile();
                        } finally { imageReader.dispose(); }
                    }
                    yield extension.equals("png") ? "image/png" : "image/jpeg";
                }
                case "txt", "md" -> {
                    String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(fileBytes)).toString();
                    if (text.codePoints().anyMatch(codePoint -> Character.isISOControl(codePoint) && codePoint != '\n' && codePoint != '\r' && codePoint != '\t')) {
                        throw DeliverableException.invalidFile();
                    }
                    yield extension.equals("md") ? "text/markdown" : "text/plain";
                }
                default -> throw DeliverableException.invalidFile();
            };
        } catch (IOException | IllegalArgumentException exception) { throw DeliverableException.invalidFile(); }
    }
    private boolean hasFileSignature(byte[] fileBytes, byte[] signature) {
        return fileBytes.length >= signature.length && Arrays.equals(Arrays.copyOf(fileBytes, signature.length), signature);
    }
}
