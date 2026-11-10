package com.fairplay.assistant;

import com.fairplay.common.api.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AssistantBriefingCursor {
    private final AssistantBriefingRepository repository;

    public String encode(UUID token, long position) {
        byte[] payload = ("assistant|" + token + "|" + position).getBytes(StandardCharsets.UTF_8);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(payload));
    }

    public Long decode(UUID token, String cursor) {
        if (cursor == null) return null;
        if (cursor.isBlank() || cursor.length() > 512) throw ApiException.invalidRequest();
        try {
            String[] parts = cursor.split("\\.", -1);
            if (parts.length != 2) throw ApiException.invalidRequest();
            byte[] payload = Base64.getUrlDecoder().decode(parts[0]);
            if (!MessageDigest.isEqual(sign(payload), Base64.getUrlDecoder().decode(parts[1]))) throw ApiException.invalidRequest();
            String[] fields = new String(payload, StandardCharsets.UTF_8).split("\\|", -1);
            if (fields.length != 3 || !fields[0].equals("assistant") || !fields[1].equals(token.toString())) throw ApiException.invalidRequest();
            long position = Long.parseLong(fields[2]);
            if (position < 1) throw ApiException.invalidRequest();
            return position;
        } catch (IllegalArgumentException failure) { throw ApiException.invalidRequest(); }
    }

    private byte[] sign(byte[] payload) {
        byte[] key = repository.cursorKey();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(payload);
        } catch (GeneralSecurityException failure) { throw new IllegalStateException("브리핑 커서를 서명할 수 없습니다.", failure); }
    }
}
