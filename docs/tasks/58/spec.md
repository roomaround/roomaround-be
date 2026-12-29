# 마이페이지 프로필과 활동 통계 조회 인수 조건

## 배경

계정 확인용 내 정보 조회(`GET /api/v1/members/me`)와 별도로, 마이페이지에서 보여 줄 공개 프로필과 활동 통계를 한 번의 읽기 스냅샷으로 제공한다.

## 대상 API

- `GET /api/v1/members/me/summary` (`mySummary`)

## 인수 조건

1. 인증 토큰 없이 요청하면 `401 AUTH_REQUIRED`와 `WWW-Authenticate: Bearer`를 반환한다.
2. 활성 회원이 아닌 주체로 요청하면 `403 FORBIDDEN`을 반환한다.
3. 응답 `profile`은 본인의 공개 프로필(`id`, `nickname`, `avatarUrl`)이며 이메일 등 비공개 연락처를 포함하지 않는다.
4. `plays`는 직접 입력과 실패, 과거 `escaped = null` 기록을 포함한 본인의 전체 플레이 기록 수다.
5. `escaped`는 본인의 플레이 기록 중 `escaped = true`인 기록 수다.
6. `reviews`는 본인이 작성했고 삭제되지 않았으며 작성일이 확인된 공개 후기 수다. 일반 게시글은 제외한다.
7. `bookmarks`는 본인이 저장한 테마 찜 수다.
8. `activeParties`는 본인이 참여 중(`left_at is null`)이고 해산되지 않은(`disbanded_at is null`) 파티 수다.
9. 여러 목록을 동시에 집계해도 값이 곱해지거나 중복되지 않는다.
10. 기록·후기 삭제, 찜 해제, 파티 탈퇴·해산, 타인과의 양방향 차단 이후에도 본인의 유효 수치만 반환한다.
