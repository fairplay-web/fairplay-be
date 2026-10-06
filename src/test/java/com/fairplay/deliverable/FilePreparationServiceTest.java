package com.fairplay.deliverable;

import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.FilePreparationService;
import com.fairplay.deliverable.storage.LocalFileStore;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.AdditionalMatchers.aryEq;

class FilePreparationServiceTest {
    @Test @DisplayName("한글·오피스 원본은 내부 파싱 없이 시그니처 검사 후 바이트·해시를 그대로 저장한다")
    void preservesOfficeOriginalsAndResolvesMimeType() throws Exception {
        var files = mock(LocalFileStore.class);
        var cleanup = mock(FileCleanupService.class);
        var preparation = new FilePreparationService(cleanup, files);
        byte[] ole = {(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,(byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1,1,2,3};
        byte[] zip = {'P','K',3,4,1,2,3};
        var types = Map.of("hwp", "application/x-hwp", "hwpx", "application/hwp+zip",
                "ppt", "application/vnd.ms-powerpoint", "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "xls", "application/vnd.ms-excel", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        for (var format : types.entrySet()) {
            byte[] original = format.getKey().endsWith("x") ? zip : ole;
            var prepared = preparation.prepare(new MockMultipartFile("file", "result." + format.getKey(), "wrong/client-mime", original));
            assertThat(prepared.contentType()).isEqualTo(format.getValue());
            assertThat(prepared.sizeBytes()).isEqualTo(original.length);
            assertThat(prepared.sha256()).isEqualTo(HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(original)));
            verify(files).write(eq(prepared.fileKey()), aryEq(original));
        }
    }
}
