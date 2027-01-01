# 출시 대상 모바일 흐름 통합 검증과 성능 점검 명세

## 배경과 범위

- 관련 이슈: `#63` (`roomaround/roomaround-be#63`)
- 기준 커밋: `origin/develop` `4fdb4e8` (Flyway `V1`~`V19`)
- 기준 문서: [모바일 연동 가이드](../../api/mobile.md), [모바일 화면과 출시 범위 대조표](../62/design.md)
- 목표: 합성 계정과 전용 PostgreSQL 17 Testcontainers 환경에서 출시 대상 모바일 핵심 흐름 전체와 실패·경합 조건을 HTTP 경계로 검증하고, 대표 합성 데이터 환경에서 홈과 테마 탐색의 응답 시간·SQL 실행 수·HikariCP 풀 상태를 실측한다.
- 제외 범위: 프로덕션 코드, Flyway SQL, OpenAPI YAML은 실제 결함이 발견되지 않는 한 수정하지 않는다. 실제 AWS/개발 서버 배포 및 실기기 OAuth 검증은 이 작업의 범위 밖이다.

## 인수 조건

1. 합성 계정으로 다음 E2E 흐름이 실제 HTTP(MockMvc)와 PostgreSQL 경계를 통과한다.
   - 소셜 로그인 시도 → 가입 완료 → 내 정보 조회 → 취향 저장
   - 필터·테마 목록·테마 상세·찜 저장 및 목록 조회
   - 파티 생성 → 지명 초대 발송·수락 → 초대링크 발급·게스트 미리보기·수락
   - 추천 회차 생성 → 투표 개시·투표 제출 → 동률 후 방장 후보 확정
   - 예약 확정 → 예약 수정 → 소요 시간 존재 시 `409 STATE_CONFLICT` → 소요 시간 미상 시 개인 종료 확인 `204`
   - 파티 후기·직접 후기·공유 프레임·파티 기록·직접 기록 작성
   - 게시글·댓글·신고 접수(`202 RECEIVED`)
   - 알림 미확인 수·목록·읽음, 홈 통합 조회, 마이페이지 요약 통계 대조
   - 방장 탈퇴 차단(`409 OWNER_ACTION_REQUIRED`) → 참여자 탈퇴 및 세션 만료(`401`) → 방장 파티 해산 후 탈퇴 및 세션 만료(`401`) → 동일 소셜 식별자 즉시 재가입
2. 다음 실패·경합 조건이 재현 가능하게 검증된다.
   - 비인증 홈 조회 `401`, 비참여자 파티 상세 조회 `404`, 비방장 예약 수정 `403`
   - 지명 초대 동시 수락 경합(`CyclicBarrier`): 정확히 `200` 1건 + `409 PARTY_FULL` 1건
   - 초대링크 동시 수락 경합(`CyclicBarrier`): 정확히 `200` 1건 + `409 PARTY_FULL` 1건
   - 예약 확정 동일 `requestId`+동일 본문 재전송 멱등성(동일 `revision`), 동일 `requestId`+다른 본문 충돌(`409 REQUEST_REUSED`)
   - 이전 예약 `revision` 수정 시도 시 `409 STALE_BOOKING`
3. 대표 합성 데이터(3개 지역, 6개 지점, 30개 테마, 8개 활성 파티, 15개 모집글, 24개 후기, 찜 5건)로 홈(`GET /api/v1/home`)과 테마 탐색(`GET /api/v1/themes`)의 응답 시간(ms), 실행 SQL 쿼리 수, HikariCP 풀 상태(`active`, `idle`, `total`, `waiting`)를 실측한다.
4. `ktlintCheck`, `detektCheck`, `ArchitectureTest`, `ReleaseFlowE2eTest`, `ReleaseFlowPerformanceTest`, `scripts/check_docs.py`를 통과한다.
