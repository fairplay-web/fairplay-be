package com.fairplay.common.api;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SignedCursor {
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final JdbcTemplate jdbcTemplate;

    public String encode(String payload) {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        return ENCODER.encodeToString(bytes) + "." + ENCODER.encodeToString(sign(bytes));
    }

    public String verifyAndDecode(String cursor, int maxLength) {
        if (cursor.isBlank() || cursor.length() > maxLength) throw ApiException.invalidRequest();
        String[] segments = cursor.split("\\.", -1);
        if (segments.length != 2) throw ApiException.invalidRequest();

        try {
            byte[] payload = DECODER.decode(segments[0]);
            byte[] signature = DECODER.decode(segments[1]);
            if (!MessageDigest.isEqual(sign(payload), signature)) throw ApiException.invalidRequest();
            return new String(payload, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalidEncoding) {
            throw ApiException.invalidRequest();
        }
    }

    private byte[] sign(byte[] payload) {
        byte[] secret = jdbcTemplate.queryForObject(
                "SELECT secret FROM personal_notification_cursor_key WHERE id=1", byte[].class);
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            return mac.doFinal(payload);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("목록 커서를 서명할 수 없습니다.", failure);
        }
    }
}
