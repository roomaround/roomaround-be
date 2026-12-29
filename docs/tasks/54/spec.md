# 공개 테마 후기 작성과 조회, 별점 변경 및 내 후기 명세

이슈: `roomaround/roomaround-be#54`

## 범위

- `GET /api/v1/themes/{themeId}/reviews` (`themeReviews`): 테마별 공개 후기 목록 (게스트 허용, 최신순, 커서 페이지네이션)
- `POST /api/v1/themes/{themeId}/reviews` (`writeManualReview`): 등록된 테마에 파티 연결 없는 직접 후기 작성
- `GET /api/v1/reviews/{postId}` (`review`): 공개 후기 상세 조회 (게스트 허용, 본문 포함, 비참여자 `partyId` 마스킹)
- `PUT /api/v1/reviews/{postId}` (`editReview`): 작성자 본인의 후기 제목·본문·별점 수정
- `GET /api/v1/members/me/reviews` (`myReviews`): 내 후기 목록 (직접 작성과 파티 연결 후기 통합, 최신순)
- 파티 후기 작성(`writePartyReview`), 후기 공유 프레임(`reviewFrame`), Flyway 스키마 추가는 제외한다.

## 인수 조건

1. `GET /themes/{themeId}/reviews`와 `GET /reviews/{postId}`는 게스트와 인증 회원 모두 호출할 수 있다. 잘못된 토큰은 `401`로 거부한다.
2. `POST /themes/{themeId}/reviews`, `PUT /reviews/{postId}`, `GET /members/me/reviews`는 서비스 접근 토큰이 필수다. 미인증 요청은 `401 AUTH_REQUIRED`를 반환한다.
3. 테마 후기 목록은 테마 상세의 `recentReviews`와 같은 정렬(`created_at desc, id desc`)과 커서 범위(`reviewScope`)를 사용한다.
4. 후기 카드 목록(`themeReviews`, `myReviews`)에는 본문과 `partyId`를 포함하지 않으며, 본문은 상세 조회에서만 반환한다.
5. 후기 상세에서 `partyLinked`는 실제 파티 연결 여부를 유지하되, `partyId`는 작성자 또는 해당 파티의 현재 참여자에게만 노출하고 게스트·비참여자에게는 `null`로 반환한다.
6. 직접 후기 작성은 등록된 테마에만 허용(`404 NOT_FOUND`)하고, 제목(1~80자)·본문(1~3000자)·반점 단위 별점(`1..10`)을 검사하며, 동일 `(author_id, request_id)`와 동일 내용이면 멱등 응답(`201`)하고 내용이 다르면 `409 STATE_CONFLICT`를 반환한다.
7. 직접 후기 작성은 개인 기록(`play_record`)을 자동 생성하지 않는다.
8. 후기 수정은 작성자만 허용(`403 FORBIDDEN`)하고 일반·모집글은 `409 STATE_CONFLICT`로 거부하며, 연결된 `theme_id`와 `party_id`는 변경하지 않는다.
9. 공통 삭제(`DELETE /api/v1/posts/{postId}`)로 마지막 후기를 삭제하면 해당 테마의 평균 별점은 `null`이다.
10. 내 후기 목록은 직접 작성(`partyLinked: false`)과 파티 연결(`partyLinked: true`) 후기를 함께 최신순으로 반환한다.
