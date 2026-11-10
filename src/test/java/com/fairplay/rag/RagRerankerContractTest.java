package com.fairplay.rag;

import com.fairplay.deliverable.entity.DeliverableType;
import com.fairplay.rag.client.OpenAiRagClient;
import com.fairplay.rag.dto.RagContentGroup;
import com.fairplay.rag.dto.RagSource;
import com.fairplay.rag.service.RagReranker;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.EncodingType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RagRerankerContractTest {
    @Test
    @DisplayName("후보 입력 상한은 원문을 자르지 않고 적용하며 선택된 본문과 문서 출처를 보존한다")
    void boundedCandidatesPreserveOriginalsAndProvenance() {
        var jsonMapper = JsonMapper.builder().build();
        var client = mock(OpenAiRagClient.class);
        var reranker = new RagReranker(jsonMapper, client);
        var candidates = new ArrayList<RagContentGroup>();
        for (int index = 0; index < 40; index++) {
            String content = index + "가나다라마바사아자차카타파하".repeat(49);
            var sources = new ArrayList<RagSource>();
            for (int document = 0; document < 5; document++)
                sources.add(new RagSource(index * 5L + document, 2, "제목".repeat(50),
                        DeliverableType.FILE, "MD", content, List.of("제목 경로".repeat(40)), 1, 3, null));
            candidates.add(new RagContentGroup(content, sources, 6));
        }
        var input = reranker.prepare("질문", candidates);
        assertThat(input.groups()).hasSizeGreaterThanOrEqualTo(5).hasSizeLessThan(40);
        var request = jsonMapper.readTree(input.body());
        when(client.rerank(anyString(), anyString(), anyString(), any())).thenAnswer(call -> {
            String payload = call.<String>getArgument(0) + "\n" + call.<String>getArgument(1)
                    + "\n" + call.<String>getArgument(2);
            assertThat(payload.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(64 * 1024);
            assertThat(Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.O200K_BASE)
                    .countTokensOrdinary(payload)).isLessThanOrEqualTo(12_000);
            return jsonMapper.writeValueAsString(Map.of("groupIds", input.groups().keySet().stream().limit(5).toList()));
        });
        var result = reranker.rank(input, Duration.ofSeconds(1));
        assertThat(result).hasSize(5).allSatisfy(group -> {
            assertThat(candidates).contains(group);
            assertThat(group.sources()).hasSize(5);
            assertThat(group.totalSourceCount()).isEqualTo(6);
        });
    }
}
