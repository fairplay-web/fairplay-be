# Assistant 자료 검색과 후속 질문

`POST /api/teams/{teamId}/rag/questions`는 승인 팀원 및 해당 스페이스 관리자에게 허용한다. 관리자는 팀 하나를 선택한다. `question`은 최대 1,000자이고 `history`는 선택이다. history는 USER/ASSISTANT 교대 순서의 최대 6개 메시지로 마지막은 ASSISTANT이며 본문 합계는 6,000자 이하이다. 확인 질문도 history에 보낸다. 대화는 맥락 해석에만 사용하며 질문마다 현재 자료를 다시 검색한다.

응답은 `teamId, answerable, reason, clarification, parts, references, limitations`이다. `parts[].text`와 `parts[].referenceIds`를 함께 제공한다. references의 `id`는 응답 내 유일하며 각 부분의 근거 ID와 일치한다. 질문 대상이 불명확하면 reason=CLARIFICATION_REQUIRED 및 clarification을 반환하고 parts/references는 비운다. 근거 없음은 NO_EVIDENCE, 준비 자료 없음은 NO_READY_SOURCES다.

출처는 `id, deliverableId, deliverableVersion, title, type, format, sourceUrl, originalUrl, headingPath, startLine, endLine, pageNumber, quote`다. format은 TEXT/TXT/MD/PDF/DOCX다. sourceUrl과 파일의 originalUrl은 expectedVersion을 포함한다. 추출 원문과 파일에서 버전이 다르면 409 RAG_SOURCE_CHANGED다. PDF는 페이지별 줄, DOCX는 전체 추출문 줄 기준이다. 원본 사본은 저장하지 않는다.

관리자 읽기는 질문·준비 상태·추출문·자료 상세·원본 다운로드까지 허용하고 댓글과 자료 수정 권한은 확장하지 않는다. 전체 45초 제한에 맥락 해석도 포함한다. 기존 사용자별 동시 1건/60초 5건, 인스턴스 동시 2건 제한을 유지한다.
