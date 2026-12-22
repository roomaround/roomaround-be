# 파티 추천과 재추천, 회차 이력 및 후보 확정 명세

이슈: #45 · 참고: [도메인 설계](../15/design.md), [ADR 0004](../../decisions/0004-party-rounds.md), [추천 API](../../api/mobile/06-recommendation.yaml)

## 범위

- 대상 API (`/api/v1` 접두사)
  - `POST /parties/{partyId}/rounds` (`recommendThemes`)
  - `GET /parties/{partyId}/rounds` (`roundHistory`)
  - `GET /parties/{partyId}/rounds/{roundId}` (`roundDetail`)
  - `POST /parties/{partyId}/rounds/{roundId}/selection` (`selectTheme`)
- 제외 범위: 투표 시작(`startPoll`), 투표 제출(`castVote`), 일정 재설정(`reschedulePoll`), 회원 취향/동의 변경, 공유 DB 적용과 배포.

## 인수 조건

1. **추천과 재추천 (`POST /parties/{partyId}/rounds`)**
   - 방장만 호출할 수 있다. 비참여자는 `404 NOT_FOUND`, 방장이 아닌 참여자는 `403 FORBIDDEN`, 미인증은 `401 AUTH_REQUIRED`를 반환한다.
   - 정원이 차 있고 예정 시각이 남아 있어야 한다. 미충족 시 `409 STATE_CONFLICT`를 반환한다.
   - 최초 추천은 `previousRoundId: null`, 재추천은 유효한 최신 회차 ID가 필요하다. 불일치 시 `409 STALE_ROUND`를 반환한다.
   - 같은 `requestId`와 같은 `previousRoundId`로 재시도하면 새 회차를 만들지 않고 처음 만든 회차를 반환한다. 무효화되었거나 다른 `previousRoundId`로 재사용하면 `409 STATE_CONFLICT`를 반환한다.
   - 재추천은 최신 회차가 `RECOMMENDED`, `SELECTED`(예약 없음), `INVALID`일 때만 허용한다. `VOTING`, `TIED`, 예약이 있는 `SELECTED`는 `409 STATE_CONFLICT`로 거부한다.
   - 검증된 카탈로그에서 인원 범위와 지역(하위 지역 포함)을 먼저 거르고, 이전 유효 회차에서 노출된 후보를 제외한 뒤 미경험, 파티 조건 일치, 참여자 취향 평균, 테마 ID 순으로 최대 3개를 선정한다.
   - 조건에 맞는 후보가 없으면 `round: null, reason: NO_MATCH`, 이전 후보를 빼면 남지 않을 때는 `round: null, reason: EXHAUSTED`를 반환하며 기존 회차를 유지한다.
2. **회차 이력과 상세 (`GET /parties/{partyId}/rounds`, `GET /parties/{partyId}/rounds/{roundId}`)**
   - 파티 참여자만 최신순 커서 페이지네이션(`limit` 1~50, 서명 커서)으로 조회할 수 있다. 무효화된 회차는 노출하지 않는다.
   - 진행 중(`VOTING`)에는 `myVote`에 조회자 본인의 선택만 표시하고 `totals: null`, `leaders: []`, `voteProgress`만 제공한다.
   - 마감 후(`INVALID`, `TIED`, `SELECTED`)에도 개별 참여자의 투표 내역은 노출하지 않는다. 투표 없이 단독 확정한 회차는 `totals: null`, `voteProgress: null`이며, 0표 무효 회차는 후보별 0표 `totals`와 `leaders: []`를 반환한다.
3. **단일 후보 및 동률 후보 확정 (`POST /parties/{partyId}/rounds/{roundId}/selection`)**
   - 방장만 최신 회차에 대해 호출할 수 있다. 최신 회차가 아니면 `409 STALE_ROUND`를 반환한다.
   - 후보가 1개인 `RECOMMENDED` 회차는 투표와 알림 없이 확정한다. 후보가 2개 이상인 `RECOMMENDED` 회차나 `VOTING`/`INVALID` 회차는 `409 STATE_CONFLICT`로 거부한다.
   - `TIED` 회차는 공동 최다 득표 후보(`leaders`)만 허용한다. 후보가 아니거나 공동 1위가 아니면 `400 INVALID_CANDIDATE`를 반환한다.
4. **계약과 검증**
   - `docs/api/mobile/06-recommendation.yaml`의 4개 연산을 `x-status: develop`으로 갱신하고, 실제 `/v3/api-docs` 스키마와 예시가 일치해야 한다.
