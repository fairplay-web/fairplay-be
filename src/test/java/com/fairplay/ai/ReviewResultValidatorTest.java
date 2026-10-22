package com.fairplay.ai;

import com.fairplay.ai.client.ReviewFailure;
import com.fairplay.ai.client.ReviewInput;
import com.fairplay.ai.dto.AiReviewResponse.*;
import com.fairplay.ai.service.ReviewResultValidator.ModelResult;
import com.fairplay.ai.service.ReviewResultValidator;
import com.fairplay.deliverable.entity.DeliverableType;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;

class ReviewResultValidatorTest {
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final ReviewResultValidator validator = new ReviewResultValidator(jsonMapper);
    private final ReviewInput textInput = new ReviewInput("설문", "결과 작성", List.of(
            new ReviewInput.Source(1L, DeliverableType.TEXT, "첫 문장\r\n응답 20명 중 6명입니다.\n개선안은 검색 필터입니다.", null, null, null)));

    @Test @DisplayName("AI 검토는 잘된 점·보완 제안이 없어도 완료될 수 있다")
    void acceptsEmptyOptionalFeedback() throws Exception {
        var result = validate(new ModelResult(Status.COMPLETED, "설명한 결과가 정리되어 있습니다.", List.of(), List.of(), List.of(), null, null), textInput);
        assertThat(result.status()).isEqualTo(Status.COMPLETED);
        assertThat(result.feedback().strengths()).isEmpty();
        assertThat(result.feedback().improvements()).isEmpty();
    }

    @Test @DisplayName("TEXT 인용은 지정 자료의 연속 원문이고 줄바꿈 형식 차이만 허용한다")
    void validatesTextQuotesAndSources() throws Exception {
        var reference = new Reference(1L, "첫 문장\n응답 20명 중 6명입니다.", null, "설문 결과");
        var valid = completed(reference);
        assertThat(validate(valid, textInput).feedback().strengths()).hasSize(1);
        for (Reference invalid : List.of(
                new Reference(2L, "응답 20명 중 6명입니다.", null, null),
                new Reference(1L, "첫 문장개선안은 검색 필터입니다.", null, null),
                new Reference(1L, "응답 20명 중 7명입니다.", null, null),
                new Reference(1L, null, null, null))) {
            assertInvalid(completed(invalid), textInput);
        }
    }

    @Test @DisplayName("FILE 인용·위치는 모델의 원문 탐색 안내이며 서버 내용 대조를 요구하지 않는다")
    void fileReferencesRemainModelGuidance() throws Exception {
        var input = new ReviewInput("보고서", "결과 작성", List.of(new ReviewInput.Source(2L, DeliverableType.FILE, null,
                "deliverable-2.pdf", "application/pdf", new byte[]{1, 2, 3})));
        var result = validate(completed(new Reference(2L, null, "표에 문항별 결과가 있습니다.", "2쪽 표1")), input);
        assertThat(result.feedback().strengths().get(0).references().get(0).location()).isEqualTo("2쪽 표1");
    }

    @Test @DisplayName("확인한 문제와 질문을 구분하고 누락·설명 질문의 빈 근거 배열을 허용한다")
    void distinguishesQuestionsAndIssues() throws Exception {
        var output = new ModelResult(Status.COMPLETED, "보완할 내용을 확인해주세요.", List.of(), List.of(
                new Improvement(ImprovementType.ISSUE, "설명에서 약속한 개선안이 없습니다.", "개선안을 작성해주세요.", List.of()),
                new Improvement(ImprovementType.QUESTION, "어느 대상의 응답인가요?", "조사 대상을 명시해주세요.", List.of())),
                List.of("원 응답 자료는 대조하지 않았습니다."), null, null);
        assertThat(validate(output, textInput).feedback().improvements()).extracting(Improvement::type)
                .containsExactly(ImprovementType.ISSUE, ImprovementType.QUESTION);
    }

    @Test @DisplayName("판독 불가는 피드백 없이 실패하며 식별 가능한 입력 산출물만 실패 대상으로 반환한다")
    void validatesUnreadableResult() throws Exception {
        var valid = new ModelResult(Status.FAILED, null, List.of(), List.of(), List.of(), FailureCode.DOCUMENT_UNREADABLE, 1L);
        assertThat(validate(valid, textInput).failureDeliverableId()).isEqualTo(1L);
        assertInvalid(new ModelResult(Status.FAILED, "부분 요약", List.of(), List.of(), List.of(), FailureCode.DOCUMENT_UNREADABLE, 1L), textInput);
        assertInvalid(new ModelResult(Status.FAILED, null, List.of(), List.of(), List.of(), FailureCode.DOCUMENT_UNREADABLE, 999L), textInput);
        assertInvalid(new ModelResult(Status.COMPLETED, "요약", List.of(), List.of(), List.of(), FailureCode.DOCUMENT_UNREADABLE, null), textInput);
    }

    @Test @DisplayName("잘못된 JSON·추가 객체·누락 배열·알 수 없는 필드는 유효 피드백으로 저장하지 않는다")
    void rejectsInvalidResponseShapes() throws Exception {
        String valid = jsonMapper.writeValueAsString(new ModelResult(Status.COMPLETED, "요약", List.of(), List.of(), List.of(), null, null));
        for (String invalid : List.of("[]", valid + " {}", valid.replace("\"strengths\":[]", "\"strengths\":null"),
                valid.replace("\"status\":\"COMPLETED\"", "\"status\":\"PENDING\""), "{\"unexpected\":true}")) {
            assertThatThrownBy(() -> validator.validate(invalid, textInput)).isInstanceOf(ReviewFailure.class)
                    .extracting(failure -> ((ReviewFailure) failure).getCode()).isEqualTo(FailureCode.INVALID_REVIEW_RESPONSE);
        }
    }

    private ModelResult completed(Reference reference) {
        return new ModelResult(Status.COMPLETED, "제출 내용 확인", List.of(new Strength("결과가 정리되어 있습니다.", List.of(reference))), List.of(), List.of(), null, null);
    }
    private ReviewResultValidator.ValidatedResult validate(ModelResult result, ReviewInput input) throws Exception {
        return validator.validate(jsonMapper.writeValueAsString(result), input);
    }
    private void assertInvalid(ModelResult result, ReviewInput input) throws Exception {
        String output = jsonMapper.writeValueAsString(result);
        assertThatThrownBy(() -> validator.validate(output, input)).isInstanceOf(ReviewFailure.class)
                .extracting(failure -> ((ReviewFailure) failure).getCode()).isEqualTo(FailureCode.INVALID_REVIEW_RESPONSE);
    }
}
