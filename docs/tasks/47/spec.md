# 초대와 투표 알림 조회, 배지 및 읽음 처리 명세

이슈: `roomaround/roomaround-be#47`

## 범위

- `GET /api/v1/notifications` (`notifications`): 내 알림 목록 (최신순, 서명 커서 페이지네이션, `unreadOnly`, `limit` 1..50 기본 20)
- `GET /api/v1/notifications/unread-count` (`unreadCount`): 읽지 않은 알림 수
- `PUT /api/v1/notifications/{notificationId}/read` (`readNotification`): 본인 알림 단건 읽음 처리 (멱등, `204 No Content`)
- `PUT /api/v1/notifications/read-all` (`readAll`): 본인 미확인 알림 전체 읽음 처리 (멱등, `204 No Content`)
- 외부 푸시는 제외한다.

## 인수 조건

1. 모든 경로는 서비스 접근 토큰이 필수다. 미인증 요청은 `401 AUTH_REQUIRED`를 반환한다.
2. 목록은 `created_at desc, coalesce(invitation_id, round_id) desc` 순서로 정렬되며 서명된 커서를 사용한다.
3. 커서는 조회자(`viewer`)와 필터(`unreadOnly`), 정렬 기준에 묶인다. 변조·불일치 커서는 `400 INVALID_CURSOR`를 반환한다.
4. `unreadOnly`, `limit`(1..50), `cursor`(비어 있지 않음), `notificationId`(정규 UUID) 형식 위반 및 중복 쿼리 파라미터는 `400 INVALID_REQUEST`를 반환한다.
5. 각 알림 항목은 `partyId`, `invitationId`, `roundId`를 포함해 클라이언트가 만료 여부와 최신 상태를 다시 조회할 수 있다.
6. 미확인 수(`GET /notifications/unread-count`)는 `GET /notifications?unreadOnly=true`와 동일한 `recipient_id = ? and read_at is null` 기준을 사용한다.
7. 단건·전체 읽음은 본인 알림에만 적용되고 최초 읽음 시각(`read_at`)을 덮어쓰지 않는다.
8. 존재하지 않거나 타인 소유의 알림 ID로 단건 읽음을 요청하면 `404 NOT_FOUND`를 반환한다.
9. 알림 읽음 처리는 초대 수락·거절이나 투표 제출을 유발하지 않는다.
