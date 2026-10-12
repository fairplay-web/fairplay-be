package com.fairplay.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fairplay.ai.client.EvaluationFailure;
import com.fairplay.ai.client.EvaluationInput;
import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;
import com.fairplay.ai.dto.AiEvaluationResponse.SourceType;
import com.fairplay.ai.service.EvaluationResultValidator;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class EvaluationResultValidatorTest {
    private final EvaluationResultValidator validator = new EvaluationResultValidator(new ObjectMapper());
    private final EvaluationInput input = new EvaluationInput("설문", "집계와 개선안",
            List.of(new EvaluationInput.Source(1L, SourceType.TEXT, "결과", null, null, null)));

    static String success(int level) {
        return """
                {"status":"COMPLETED","criteria":[
                {"code":"REQUIREMENT_FULFILLMENT","level":%d,"reason":"요구 확인","evidence":[]},
                {"code":"ACCURACY_CONSISTENCY","level":%d,"reason":"일관성 확인","evidence":[]},
                {"code":"EVIDENCE_SUPPORT","level":%d,"reason":"근거 확인","evidence":[]},
                {"code":"CLARITY_USABILITY","level":%d,"reason":"활용 확인","evidence":[]}],
                "reason":"제출 자료 품질을 확인했습니다","unverified":[],"failureCode":null}
                """.formatted(level, level, level, level);
    }
    @Test @DisplayName("서버는 40·30·20·10 배점으로 수준을 계산하고 유효한 0점을 보존한다")
    void computesScoreIncludingZero() {
        assertThat(validator.validate(success(3), input).score()).isEqualByComparingTo("75");
        assertThat(validator.validate(success(0), input).score()).isEqualByComparingTo("0");
        assertThat(validator.validate(success(4), input).criteria().get(0).maxPoints()).isEqualTo(40);
    }
    @Test @DisplayName("평가 응답은 단일 JSON과 네 기준·타입·점수 계약을 만족해야 한다")
    void rejectsInvalidOutput() {
        for (String invalid : List.of(success(5), success(3).replace("\"level\":3", "\"level\":\"3\""),
                success(3).replace("\"level\":3", "\"level\":3.0"), success(3).replace("\"level\":3", "\"level\":null"),
                success(3).replace("CLARITY_USABILITY", "EVIDENCE_SUPPORT"),
                success(3).replace("\"failureCode\":null", "\"failureCode\":null,\"score\":100"),
                success(3).replace("\"unverified\":[],", ""), "not json",
                success(3) + " trailing text", success(3) + " {\"score\":100}")) {
            assertThatThrownBy(() -> validator.validate(invalid, input)).isInstanceOf(EvaluationFailure.class);
        }
    }
    @ParameterizedTest
    @ValueSource(strings = {"EVALUATION_INPUT_INSUFFICIENT", "INPUT_FORMAT_UNSUPPORTED",
            "DOCUMENT_UNREADABLE", "INPUT_LIMIT_EXCEEDED"})
    @DisplayName("자료 평가 불가는 항목 없이 사유·확인 한계를 제공하고 총점은 null이다")
    void returnsNullForNeedsReview(String failureCode) {
        var result = validator.validate("""
                {"status":"NEEDS_REVIEW","criteria":[],"reason":"핵심 자료를 평가할 수 없습니다",
                "unverified":["핵심 자료 내용을 확인하지 못했습니다"],"failureCode":"%s"}
                """.formatted(failureCode), input);
        assertThat(result.score()).isNull();
        assertThat(result.criteria()).isEmpty();
        assertThat(result.reason()).isEqualTo("핵심 자료를 평가할 수 없습니다");
        assertThat(result.unverified()).containsExactly("핵심 자료 내용을 확인하지 못했습니다");
        assertThat(result.failureCode()).isEqualTo(FailureCode.valueOf(failureCode));
    }
    @ParameterizedTest
    @ValueSource(strings = {"0", "1", "4", "null"})
    @DisplayName("평가 불가 응답에는 항목별 수준이나 부분 평가를 포함할 수 없다")
    void rejectsCriteriaForNeedsReview(String level) {
        String response = """
                {"status":"NEEDS_REVIEW","criteria":[
                {"code":"REQUIREMENT_FULFILLMENT","level":%s,"reason":"판단 불가","evidence":[]}],
                "reason":"핵심 표를 읽을 수 없습니다","unverified":[],"failureCode":"DOCUMENT_UNREADABLE"}
                """.formatted(level);
        assertThatThrownBy(() -> validator.validate(response, input))
                .isInstanceOfSatisfying(EvaluationFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(FailureCode.OUTPUT_VALIDATION_FAILED));
    }
    @Test @DisplayName("모델은 자료 실패만 판단하며 연동·출력·제공자 거절 코드를 생성할 수 없다")
    void rejectsProviderFailuresFromModelOutput() {
        for (String code : List.of("UPSTREAM_UNAVAILABLE", "OUTPUT_VALIDATION_FAILED", "PROVIDER_REQUEST_REJECTED")) {
            String response = """
                    {"status":"NEEDS_REVIEW","criteria":[],"reason":"판단 불가",
                    "unverified":[],"failureCode":"%s"}
                    """.formatted(code);
            assertThatThrownBy(() -> validator.validate(response, input))
                    .isInstanceOfSatisfying(EvaluationFailure.class, failure ->
                            assertThat(failure.code()).isEqualTo(FailureCode.OUTPUT_VALIDATION_FAILED));
        }
    }
    @Test @DisplayName("근거는 입력 산출물·유형·인용과 관찰·위치 규칙을 만족해야 한다")
    void validatesEvidence() {
        String evidence = """
                {"deliverableId":1,"sourceType":"TEXT","kind":"TEXT_QUOTE","quote":"결과","observation":null,
                "location":{"page":null,"section":"결론","slide":null,"sheetName":null,"cellRange":null}}
                """;
        String valid = success(3).replace("\"evidence\":[]", "\"evidence\":[" + evidence + "]");
        assertThat(validator.validate(valid, input).criteria()).allSatisfy(criterion ->
                assertThat(criterion.evidence()).hasSize(1));
        for (String invalid : List.of(valid.replace("\"deliverableId\":1", "\"deliverableId\":99"),
                valid.replace("\"sourceType\":\"TEXT\"", "\"sourceType\":\"FILE\""),
                valid.replace("\"observation\":null", "\"observation\":\"추측\""),
                valid.replace("\"page\":null", "\"page\":0"),
                valid.replace("\"cellRange\":null", "\"cellRange\":\"A1\""))) {
            assertThatThrownBy(() -> validator.validate(invalid, input)).isInstanceOf(EvaluationFailure.class);
        }
    }

    @Test @DisplayName("TEXT 인용은 지정 산출물의 연속 원문을 보존하고 줄바꿈 형식 차이만 허용한다")
    void acceptsContiguousTextQuotes() throws Exception {
        var input = new EvaluationInput("집계", "분석", List.of(new EvaluationInput.Source(1L,
                SourceType.TEXT, "집계\r\n속도: 10명\r메뉴: 6명\n끝", null, null, null)));
        var response = responseWithQuote("속도: 10명\n메뉴: 6명");
        assertThat(validator.validate(response, input).criteria().get(0).evidence().get(0).quote())
                .isEqualTo("속도: 10명\n메뉴: 6명");
    }

    @ParameterizedTest
    @ValueSource(strings = {"작업 설명", "첫째\n셋째", "첫째 … 셋째", "첫째 셋째", "첫째!", "둘째  항목"})
    @DisplayName("작업 설명·다른 산출물·생략·공백 변경은 TEXT 원문 인용으로 저장할 수 없다")
    void rejectsQuotesOutsideReferencedText(String quote) throws Exception {
        var input = new EvaluationInput("제목", "작업 설명", List.of(
                new EvaluationInput.Source(1L, SourceType.TEXT, "첫째\n둘째 항목\n셋째", null, null, null),
                new EvaluationInput.Source(2L, SourceType.TEXT, quote, null, null, null)));
        String response = responseWithQuote(quote);
        assertThatThrownBy(() -> validator.validate(response, input))
                .isInstanceOfSatisfying(EvaluationFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(FailureCode.OUTPUT_VALIDATION_FAILED));
    }

    private String responseWithQuote(String quote) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var response = mapper.readTree(success(3));
        var evidence = mapper.createObjectNode().put("deliverableId", 1L).put("sourceType", "TEXT")
                .put("kind", "TEXT_QUOTE").put("quote", quote).putNull("observation").putNull("location");
        ((ArrayNode) response.path("criteria").get(0).path("evidence")).add(evidence);
        return response.toString();
    }
}
