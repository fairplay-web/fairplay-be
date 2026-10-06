package com.fairplay.deliverable.storage;

import com.fairplay.deliverable.exception.DeliverableException;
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
import lombok.RequiredArgsConstructor;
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
                    yield "application/pdf";
                }
                case "hwp", "ppt", "xls" -> {
                    if (!hasFileSignature(fileBytes, new byte[]{(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,
                            (byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1})) throw DeliverableException.invalidFile();
                    yield switch (extension) {
                        case "hwp" -> "application/x-hwp";
                        case "ppt" -> "application/vnd.ms-powerpoint";
                        default -> "application/vnd.ms-excel";
                    };
                }
                case "hwpx", "pptx", "xlsx" -> {
                    if (!hasFileSignature(fileBytes, new byte[]{'P','K',3,4})) throw DeliverableException.invalidFile();
                    yield switch (extension) {
                        case "hwpx" -> "application/hwp+zip";
                        case "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
                        default -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
                    };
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
