package com.fairplay.assistant;

import com.fairplay.common.api.ApiException;
import com.fairplay.common.api.SignedCursor;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AssistantBriefingCursor {
    private static final String NAMESPACE = "assistant";
    private static final int MAX_CURSOR_LENGTH = 512;

    private final SignedCursor signedCursor;

    public String encode(UUID token, long position) {
        return signedCursor.encode(NAMESPACE + "|" + token + "|" + position);
    }

    public Long decode(UUID token, String cursor) {
        if (cursor == null) return null;
        String[] fields = signedCursor.verifyAndDecode(cursor, MAX_CURSOR_LENGTH).split("\\|", -1);
        if (fields.length != 3 || !fields[0].equals(NAMESPACE) || !fields[1].equals(token.toString())) {
            throw ApiException.invalidRequest();
        }
        try {
            long position = Long.parseLong(fields[2]);
            if (position < 1) throw ApiException.invalidRequest();
            return position;
        } catch (NumberFormatException invalidPosition) {
            throw ApiException.invalidRequest();
        }
    }
}
