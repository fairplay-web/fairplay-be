# 실행과 운영

[README로 돌아가기](../README.md)

## 실행 방법

PostgreSQL에 애플리케이션 전용 DB와 사용자를 생성합니다. DB 관리자로 대상 DB의 `public` 스키마에 [pgvector 확장](rag.md#팀-자료-질문과-검색-준비)을 준비한 뒤 [`.env.example`](../.env.example)을 참고해 환경변수를 설정합니다.
로컬 JDK와 IDE의 Gradle JVM, 운영 서버의 실행 JDK는 Java 21로 맞춥니다. Gradle toolchain도 Java 21을 사용합니다.
애플리케이션은 실행 디렉터리의 `.env`를 properties 형식으로 읽습니다.
IDE의 작업 디렉터리를 `fairplay-be`로 설정하고, `.env`에는 따옴표나 `export` 없이 `KEY=value` 형식으로 입력하세요.
IDE 또는 운영체제의 환경 변수가 있으면 `.env`보다 우선합니다. 설정 변경 후에는 백엔드를 재시작하세요.

```bash
./gradlew bootRun
```

기본 서버 주소는 `http://localhost:8080`입니다. 포트를 변경하려면
`SERVER_PORT` 환경 변수를 설정하세요.

## 환경 설정

| 환경변수 | 설명 | 기본값 |
| --- | --- | --- |
| `DB_URL` | PostgreSQL JDBC URL | `jdbc:postgresql://localhost:5432/fairplay` |
| `DB_USERNAME` | DB 사용자 | `fairplay` |
| `DB_PASSWORD` | DB 비밀번호 | 필수 |
| `GOOGLE_CLIENT_ID` | 웹 애플리케이션 OAuth 클라이언트 ID | 필수 |
| `GOOGLE_CLIENT_SECRET` | Google 클라이언트 비밀키, 백엔드에서만 사용 | 필수 |
| `FRONTEND_ORIGIN` | 쿠키를 포함한 CORS 요청을 허용할 정확한 origin. `https://fairplay-fe.vercel.app`은 이 설정과 함께 항상 허용 | `http://localhost:5173` |
| `GOOGLE_REDIRECT_URI` | 팝업을 실행한 페이지의 origin | `http://localhost:5173` |
| `SESSION_TIMEOUT` | 미사용 세션 만료 시간 | `30m` |
| `SESSION_COOKIE_SECURE` | HTTPS에서만 쿠키 전송 | `true` |
| `SESSION_COOKIE_SAME_SITE` | 세션 쿠키 SameSite | `lax` |
| `SERVER_PORT` | API 서버 포트 | `8080` |
| `DELIVERABLE_STORAGE_ROOT` | 산출물 비공개 저장 디렉터리. 운영에서는 전용 EBS 절대 경로 지정 | `./var/deliverables` |
| `AI_REVIEW_ENABLED` | 선택 AI 검토 실행 허용. 새 피드백의 실모델 검증 후 활성화 | `false` |
| `OPENAI_API_KEY` | AI 검토 또는 RAG 활성화 시 필요한 OpenAI 키. 서버에서만 보관 | 두 기능 비활성화 시 불필요 |
| `RAG_ENABLED` | 팀 자료 색인과 질문 실행 허용 | `false` |
| `AI_REVIEW_MODEL` | 검토 모델 | `gpt-6-luna` |
| `AI_REVIEW_SUPPORTED_EXTENSIONS` | 원본 입력의 실모델 검증을 마친 파일 확장자를 쉼표로 구분. TEXT 본문에는 적용하지 않음 | 빈 목록 |
| `AI_REVIEW_MAX_DELIVERABLES` | 작업에 연결된 검토 대상 수의 상한 | `10` |
| `AI_REVIEW_MAX_INPUT_BYTES` | TEXT UTF-8 본문과 파일 원본의 합계 바이트 상한 | `10485760` |
| `AI_REVIEW_REQUEST_TIMEOUT` | 모델 호출 제한 시간 | `60s` |
| `AI_REVIEW_EXECUTION_TIMEOUT` | 접수부터 대기·준비·호출을 포함한 전체 제한 시간 | `180s` |
| `OPENAI_REVIEW_MAX_OUTPUT_TOKENS` | 추론을 포함한 모델 출력 토큰 상한 | `8192` |

로컬 HTTP 개발에서는 `SESSION_COOKIE_SECURE=false`로 설정합니다. 운영에서는 HTTPS와 `true`를 사용합니다.
프론트엔드와 API가 서로 다른 사이트라면 `SameSite=none`과 `Secure=true`가 필요하며, 브라우저의 제3자 쿠키 제한을 고려해야 합니다.
프론트엔드와 API를 같은 사이트에 배포하면 이 제약을 줄일 수 있습니다.
리버스 프록시 사용 시 프록시의 HTTPS 및 전달 헤더 설정도 배포 환경에 맞춰 구성하세요.

OAuth 클라이언트 등록은 [Google Console 설정](auth.md#google-console-설정)을 따릅니다.

## EC2 자동 배포

`main`에 push가 발생하면 `Backend CI`가 전체 테스트와 실행 JAR 빌드를 수행합니다. 같은 실행의 `Build and test`가 성공한 뒤에만 `Deploy to EC2`가 동작합니다. PR, 실패한 CI, Actions 화면에서 수동 실행한 CI는 배포하지 않습니다.

1. CI에서 검증한 JAR을 `backend-release-<커밋 SHA>` 아티팩트로 1일간 보관합니다. 배포 서버에서 다시 빌드하지 않습니다. CI 전체를 재실행하면 같은 실행의 이전 아티팩트를 교체하고, 서버에서는 동일 커밋의 체크섬 일치를 다시 확인합니다.
2. 배포 직전에 GitHub의 최신 main 커밋을 확인합니다. 이미 더 최신 커밋이 있다면 이전 커밋의 배포를 건너뜁니다. 진행 중인 main 실행은 새 push로 취소하지 않습니다.
3. SHA256을 계산하고 전용 SSH 키로 JAR을 전달합니다. 서버의 호스트 키는 사전에 검증한 고정 값으로 확인합니다.
4. 서버의 고정 배포 명령이 커밋·체크섬·실행 JAR 형식을 검사하고, 서버 잠금으로 중복 배포를 차단합니다. 같은 커밋에 다른 JAR을 덮어쓰지 않습니다.
5. systemd 서비스를 중지하고 `current` 링크를 새 릴리스로 전환한 뒤 재시작합니다. `/api/auth/csrf`의 토큰 응답과 비로그인 `/api/me`의 401을 확인합니다. 확인이 끝나면 이전 릴리스를 `previous`로 기록합니다.

단일 인스턴스의 재시작 배포이므로 짧은 서비스 중단이 있습니다. 배포 제한 시간은 15분이며 서버 응답 대기는 최대 180초입니다. DB·산출물·`.env`는 전송하거나 교체하지 않습니다. 새 JAR 시작 시 Flyway가 미적용 DB 마이그레이션을 적용합니다.

### 접속 설정

저장소의 Actions Secrets에 아래 세 값을 설정합니다. 코드와 CI 보고서에 실제 접속 정보나 키를 넣지 않습니다.

| Secret | 값 |
| --- | --- |
| `EC2_HOST` | 운영 EC2의 접속 주소 |
| `EC2_DEPLOY_KEY` | 배포 전용 Ed25519 개인키 |
| `EC2_KNOWN_HOSTS` | 관리자 접속으로 확인한 서버의 SSH 호스트 키 행 |

배포 전용 공개키는 ubuntu의 `authorized_keys`에 `restrict,command="/usr/local/bin/fairplay-deploy"` 옵션과 함께 등록합니다. 이 키의 SSH 명령은 `deploy <40자리 커밋 SHA> <64자리 JAR SHA256>`만 받으며, 일반 셸·파일 복사·포트 전달을 허용하지 않습니다. JAR은 표준 입력으로 전달합니다. 기존 관리자 접속 키를 Actions에 등록하지 않습니다. GitHub 실행 환경에서 운영 서버의 SSH 포트로 연결할 수 있어야 합니다.

### 서버 최초 준비와 운영 확인

서버 경로는 `/home/ubuntu/fairplay-be`(기존 `.env`), `/home/ubuntu/fairplay-releases/<커밋 SHA>`(실행 파일), `/home/ubuntu/fairplay-releases/current`(현재 릴리스)입니다. 최초 서비스 전환 전에 current가 현재 실행 중인 정상 JAR을 가리키는지 확인합니다. 실행 버전은 current의 `release.json`으로 확인하며, 자동 배포 중 서버의 소스 checkout은 갱신하지 않습니다. 기존 서버의 수동 빌드·배포 스크립트 대신 이 워크플로와 systemd를 사용합니다.

```bash
sudo install -o root -g root -m 755 scripts/deploy.py /usr/local/bin/fairplay-deploy
sudo install -o root -g root -m 644 scripts/fairplay-be.service /etc/systemd/system/fairplay-be.service
sudo systemctl daemon-reload
```

기존 수동 프로세스가 있다면 같은 버전·설정으로 전환할 수 있는지 확인한 뒤 정상 종료하고 `sudo systemctl enable --now fairplay-be`로 서비스 관리에 전환합니다. 이 준비 없이 수동 프로세스와 서비스를 동시에 실행하지 않습니다. 서비스는 기존 작업 디렉터리에서 `.env`를 읽으며 재부팅 후에도 시작됩니다. 배포 스크립트의 이력 확인에는 기존 서버의 `sudo -n -u postgres psql` 읽기 권한이 필요합니다. 배포 스크립트와 서비스 설정을 변경하면 관리자가 위 설치 절차로 서버에도 반영해야 합니다.

```bash
systemctl status fairplay-be --no-pager
journalctl -u fairplay-be -n 100 --no-pager
readlink -f /home/ubuntu/fairplay-releases/current
```

### 실패와 복원

JAR 수신·체크섬·형식 검증이 실패하면 기존 서비스를 유지합니다. 시작·응답 확인이 실패하면 새 서비스를 중지하고 이전 릴리스로 current를 복원합니다. Flyway 이력이 배포 전과 같을 때만 이전 JAR을 자동 재시작하고 정상 응답을 확인합니다. 같은 커밋을 다시 배포해도 이미 정상 실행 중이라면 재시작하지 않습니다.

DB 마이그레이션이 적용돼 이력이 달라졌다면 이전 JAR의 DB 호환성을 보장할 수 없어 자동 재시작하지 않고 배포를 실패 처리합니다. 이 경우 current는 이전 릴리스를 가리키고 서비스는 중지 상태입니다. 관리자가 마이그레이션과 로그를 확인해 호환되는 수정 버전을 배포하거나 DB 복구 여부를 결정합니다. 이 자동화는 DB를 되돌리거나 데이터를 삭제하지 않습니다. 새로운 마이그레이션은 이전 실행 버전과의 호환성을 검토한 뒤 병합합니다.

일시적인 접속 실패라면 Actions에서 실패한 배포 작업만 재실행할 수 있습니다. 아티팩트가 만료됐다면 CI 전체를 재실행해야 합니다. 실행 파일은 EC2의 커밋별 릴리스 디렉터리에도 남아 있으며, 오래된 릴리스 정리는 현재·이전 릴리스와 복구에 필요한 버전을 확인한 뒤 수행합니다.

## DB 마이그레이션

- 서버를 시작하기 전에 대상 DB의 `public` 스키마에 pgvector 확장을 설치합니다. RAG를 비활성화한 환경에서도 Flyway가 검색 스키마를 적용합니다.
- 빈 DB에 Flyway가 V1–V42를 순서대로 적용합니다. 초기 V1–V36은 테이블별 정의이며 이후 버전은 변경을 순서대로 적용합니다. 새로운 스키마 변경은 V43부터 추가합니다. V42는 작업 마감 알림의 예약 마감일시와 조회 인덱스를 추가하며 기존 알림·읽음·업무 데이터를 보존합니다.
- Hibernate는 `ddl-auto=validate`로 스키마를 확인하며 Spring Session의 자동 테이블 생성은 비활성화합니다. 애플리케이션 DB 계정에는 Flyway 실행에 필요한 권한이 있어야 합니다.

### 테이블별 V50–V85를 적용한 환경 전환

기존 릴리스의 마이그레이션 파일로 Flyway 이력을 먼저 검증합니다. 서버를 중지한 상태에서 대상 DB에 [이력 전환 SQL](../scripts/renumber-migration-history.sql)을 한 번 실행한 뒤 V1–V36이 포함된 릴리스를 시작합니다. 이 SQL은 완료된 V50–V85 이력에서 버전과 파일명만 바꿉니다. 체크섬, 사용자, 세션과 업무 데이터는 보존합니다. 서버 시작 로그에서 새 Flyway 이력 검증과 Hibernate 초기화를 확인합니다.

### 통합 이전 마이그레이션을 사용한 환경 전환

통합 이전의 V1–V49를 적용한 환경은 빈 PostgreSQL DB를 별도로 준비하고 현재 애플리케이션으로 초기화합니다. 새 DB에 `users`의 UUID, Google 식별자, 프로필과 생성·수정·마지막 로그인 시각을 그대로 옮깁니다. 기존 세션, 업무 데이터와 파일 원본은 이관 범위에서 제외되므로 사용자는 다시 로그인합니다.

전환 직전에 기존 서버를 중지한 상태에서 사용자 행을 마지막으로 동기화하고, 새 DB의 스키마 검증 및 사용자 행 대조가 끝나면 DB와 파일 저장 경로를 전환합니다. 새 서버의 응답과 데이터 접근을 확인한 뒤 교체된 DB와 파일 원본을 정리합니다. 운영 예시 프로젝트는 대상 계정을 확인한 뒤 별도로 등록합니다.

## 파일과 워커 운영

- 작업 마감 개인 알림은 KST 날짜의 3일 전·1일 전·당일 00시부터 기본30초 주기로 예약하고 기존1초 주기 전달 워커를 사용합니다. `app.notifications.task-deadline-delay`로 확인 간격을 조정하며 신규 필수 환경 변수는 없습니다. 재시작 후 그날 알림은 보충하고 지난 날짜의 단계는 소급하지 않습니다. 프론트는 [추가 알림 유형](api.md#본인-담당-작업-마감-알림)을 기존 TASK 상세 이동·읽음·카운트 흐름으로 처리해야 합니다.
- 산출물은 비공개 디렉터리에 저장합니다. 운영에서 애플리케이션 실행 계정이 지정한 EBS 경로를 읽고 쓸 수 있어야 합니다. DB와 원본 파일의 백업 범위는 [산출물 파일 저장](domain.md#산출물-파일-저장)을 참고합니다.
- PostgreSQL 세션을 여러 서버에서 사용하려면 동일한 세션 테이블과 쿠키·인증 설정을 공유합니다. 만료 세션은 기본 1분 간격으로 정리합니다.
- AI 검토의 재시작 복구와 RAG 질문 제한은 단일 백엔드 인스턴스 기준입니다. [AI 검토 실행 조건](ai-review.md) · [RAG 운영 조건](rag.md)
- AI 검토와 RAG 활성화는 서비스 실행과 별도로 설정합니다. 기존 RAG 자료의 청크 규칙이 바뀌면 같은 원문 버전으로 다시 검색 준비해야 반영됩니다. [RAG 검색 준비 및 배포](rag.md#팀-자료-질문과-검색-준비)
