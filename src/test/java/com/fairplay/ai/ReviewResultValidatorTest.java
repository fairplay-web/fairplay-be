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
    private final ReviewInput textInput = new ReviewInput("설문", "문항별 집계와 개선안 작성", List.of(
            new ReviewInput.Source(1L, "설문 결과", 2L, DeliverableType.TEXT,
                    "첫 문장\r\n응답 20명 중 6명입니다.\n개선안은 검색 필터입니다.", null, null, null)));

    @Test @DisplayName("보완점을 채우지 않아도 완료되며 검토 자료 정보는 실제 입력에서 제공한다")
    void acceptsEmptyFeedbackAndRecordsReviewedSources() throws Exception {
        var result = validate(completed(List.of()), textInput);
        assertThat(result.status()).isEqualTo(Status.COMPLETED);
        assertThat(result.feedback().strengths()).isEmpty();
        assertThat(result.feedback().findings()).isEmpty();
        assertThat(result.feedback().reviewedSources()).containsExactly(new ReviewedSource(1L, "설문 결과", DeliverableType.TEXT, 2L));
    }

    @Test @DisplayName("문제·선택 제안·질문은 모델이 선택한 순서를 유지하며 제안·질문의 자료 근거는 비어도 된다")
    void preservesFindingTypesAndImportanceOrder() throws Exception {
        var findings = List.of(
                new Finding(FindingType.QUESTION, "대상 확인", "대상에 따라 해석이 달라집니다.", "어떤 집단의 응답인가요?", null, List.of()),
                new Finding(FindingType.ISSUE, "문항별 집계 누락", "설명에서 요구한 집계를 확인할 수 없습니다.", "문항별 집계를 추가해주세요.", "문항별 집계", List.of()),
                new Finding(FindingType.SUGGESTION, "해석 범위 보완", "대표성을 이해하는 데 도움이 됩니다.", "가능하면 응답자 특성을 덧붙여 보세요.", null, List.of()));
        assertThat(validate(completed(findings), textInput).feedback().findings()).containsExactlyElementsOf(findings);
    }

    @Test @DisplayName("자료 근거 없는 문제에는 실제 작업 설명 인용이 필요하고 다른 입력의 인용은 허용하지 않는다")
    void validatesRequirementQuoteAndMissingRequirementEvidence() throws Exception {
        var issue = new Finding(FindingType.ISSUE, "집계 누락", "문항별 집계가 없습니다.", "집계를 추가해주세요.", "문항별 집계", List.of());
        assertThat(validate(completed(List.of(issue)), textInput).feedback().findings()).hasSize(1);
        for (String quote : java.util.Arrays.asList(null, " ", "표본 100명 이상", "설문 결과")) {
            assertInvalid(completed(List.of(new Finding(FindingType.ISSUE, issue.title(), issue.description(), issue.action(), quote, List.of()))), textInput);
        }
        // 요구 인용을 선택으로 사용해도 실제 설명과 일치해야 한다.
        assertInvalid(completed(List.of(new Finding(FindingType.SUGGESTION, "권장", "이유", "방법", "외부 실험 필수", List.of()))), textInput);
        var input = new ReviewInput("제목", "문항별 집계\r\n개선안 작성", textInput.sources());
        assertThat(validate(completed(List.of(new Finding(FindingType.ISSUE, "요구", "누락", "보완", "문항별 집계\n개선안 작성", List.of()))), input).status())
                .isEqualTo(Status.COMPLETED);
    }

    @Test @DisplayName("요구 인용이 없는 자료 오류는 산출물 근거가 있으면 허용한다")
    void acceptsSourceIssueWithoutRequirementQuote() throws Exception {
        var reference = new Reference(1L, "응답 20명 중 6명입니다.", null, "설문 결과");
        var finding = new Finding(FindingType.ISSUE, "계산 확인", "집계와 비율이 다릅니다.", "비율을 대조해주세요.", null, List.of(reference));
        assertThat(validate(completed(List.of(finding)), textInput).feedback().findings()).containsExactly(finding);
    }

    @Test @DisplayName("TEXT 인용은 지정 자료의 연속 원문이며 근거는 직접 인용과 관찰 중 하나만 사용한다")
    void validatesReferencesAndTextQuotes() throws Exception {
        var valid = new Reference(1L, "응답 20명 중 6명입니다.", null, "설문 결과");
        assertThat(validate(withStrength(valid), textInput).feedback().strengths()).hasSize(1);
        var newlineQuote = new Reference(1L, "첫 문장\n응답 20명 중 6명입니다.", null, null);
        assertThat(validate(withStrength(newlineQuote), textInput).status()).isEqualTo(Status.COMPLETED);
        for (Reference invalid : List.of(
                new Reference(2L, "응답 20명 중 6명입니다.", null, null),
                new Reference(1L, "첫 문장개선안은 검색 필터입니다.", null, null),
                new Reference(1L, "응답 20명 중 7명입니다.", null, null),
                new Reference(1L, null, null, null),
                new Reference(1L, "응답 20명 중 6명입니다.", "관찰을 중복함", null),
                new Reference(1L, " ", "관찰 내용", null),
                new Reference(1L, null, "표 관찰", " "))) {
            assertInvalid(withStrength(invalid), textInput);
        }
    }

    @Test @DisplayName("FILE 인용·위치는 모델의 탐색 안내이며 여러 자료 근거와 검토 당시 메타데이터를 각각 유지한다")
    void recordsEachSourceWithoutInventingFileContentChecks() throws Exception {
        var input = new ReviewInput("보고서", "결과 작성", List.of(textInput.sources().get(0), new ReviewInput.Source(2L,
                "응답 집계표", 7L, DeliverableType.FILE, null, "deliverable-2.pdf", "application/pdf", new byte[]{1, 2, 3})));
        var references = List.of(new Reference(1L, "응답 20명 중 6명입니다.", null, "설문 결과"),
                new Reference(2L, null, "표에는 20명으로 기재되어 있습니다.", "2쪽 표1"));
        var finding = new Finding(FindingType.ISSUE, "자료 대조", "자료 사이의 값이 다릅니다.", "값을 통일해주세요.", null, references);
        var result = validate(completed(List.of(finding)), input).feedback();
        assertThat(result.findings().get(0).references()).containsExactlyElementsOf(references);
        assertThat(result.reviewedSources()).containsExactly(new ReviewedSource(1L, "설문 결과", DeliverableType.TEXT, 2L),
                new ReviewedSource(2L, "응답 집계표", DeliverableType.FILE, 7L));
    }

    @Test @DisplayName("판독 불가는 부분 피드백 없이 실패하며 입력에 없는 실패 자료를 반환하지 않는다")
    void validatesUnreadableResult() throws Exception {
        var valid = new ModelResult(Status.FAILED, null, List.of(), List.of(), List.of(), FailureCode.DOCUMENT_UNREADABLE, 1L);
        assertThat(validate(valid, textInput).failureDeliverableId()).isEqualTo(1L);
        assertInvalid(new ModelResult(Status.FAILED, "부분 요약", List.of(), List.of(), List.of(), FailureCode.DOCUMENT_UNREADABLE, 1L), textInput);
        assertInvalid(new ModelResult(Status.FAILED, null, List.of(), List.of(), List.of(), FailureCode.DOCUMENT_UNREADABLE, 999L), textInput);
        assertInvalid(new ModelResult(Status.COMPLETED, "요약", List.of(), List.of(), List.of(), FailureCode.DOCUMENT_UNREADABLE, null), textInput);
    }

    @Test @DisplayName("잘못된 JSON·추가 객체·누락 배열·빈 필수 문구·미정의 유형·서버 메타데이터 출력을 거절한다")
    void rejectsInvalidResponseShapes() throws Exception {
        String valid = jsonMapper.writeValueAsString(completed(List.of(new Finding(FindingType.QUESTION, "제목", "설명", "질문", null, List.of()))));
        for (String invalid : List.of("[]", valid + " {}", valid.replace("\"strengths\":[]", "\"strengths\":null"),
                valid.replace("\"status\":\"COMPLETED\"", "\"status\":\"PENDING\""),
                valid.replace("\"type\":\"QUESTION\"", "\"type\":\"UNKNOWN\""),
                valid.replace("\"type\":\"QUESTION\"", "\"type\":2"),
                valid.replace("\"title\":\"제목\"", "\"title\":\" \""),
                valid.replace("\"title\":\"제목\"", "\"title\":42"),
                valid.replace("\"description\":\"설명\"", "\"description\":null"),
                valid.replace("\"action\":\"질문\"", "\"action\":\"\""),
                valid.replace("\"references\":[]", "\"references\":null"),
                valid.replace("\"summary\":", "\"reviewedSources\":[],\"summary\":"),
                valid.replace("\"summary\":", "\"completedAt\":\"2026-01-01T00:00:00\",\"summary\":"))) {
            assertThatThrownBy(() -> validator.validate(invalid, textInput)).isInstanceOf(ReviewFailure.class)
                    .extracting(failure -> ((ReviewFailure) failure).getCode()).isEqualTo(FailureCode.INVALID_REVIEW_RESPONSE);
        }
    }

    private ModelResult completed(List<Finding> findings) {
        return new ModelResult(Status.COMPLETED, "자료 확인", List.of(), findings, List.of(), null, null);
    }
    private ModelResult withStrength(Reference reference) {
        return new ModelResult(Status.COMPLETED, "자료 확인", List.of(new Strength("유지할 내용", List.of(reference))), List.of(), List.of(), null, null);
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
