# MVP 도메인 변경

상태: 완료 · 갱신: 2026-12-17

- [x] 기획 결정과 기존 저장 경로를 대조하고 [인수 조건](spec.md)을 정했다.
- [x] 회원, 파티, 후기와 기록 규칙을 수정하고 기존 데이터의 이행을 검증한다.
- [x] 문서, 정적 검사와 PostgreSQL 통합 테스트를 확인한다.

## 발견과 결정

상태와 결정 내용이 어긋나면 명시된 결정을 적용한다. 공란은 추정하지 않는다.

[설계와 ERD](design.md)에 후속 작업과 공란을 분리했다. [ADR 0004](../../decisions/0004-party-rounds.md)에 회차 이력과 현재 예약의 경계를 남겼다.

## 검증 결과

| 조건 | 검증한 내용 |
| --- | --- |
| A | [가입 API 테스트](../../../src/test/kotlin/com/roomaround/member/internal/auth/AuthApiTest.kt)에서 지원 조합, 가중 길이, 가입 토큰 재사용 차단, 대소문자 중복과 재입력을 확인했다. |
| B | [추천 정렬](../../../src/test/kotlin/com/roomaround/catalog/ThemeRankingTest.kt), [마감 경계](../../../src/test/kotlin/com/roomaround/party/ThemePollTest.kt)와 [저장 테스트](../../../src/test/kotlin/com/roomaround/party/DomainPersistenceTest.kt)로 후보 부족, 단일 선택, 재투표, 알림 중복과 이전 회차 요청 거절을 확인했다. |
| C, D | 같은 저장 테스트에서 예약 수정 실패 시 롤백, 취소, 소요 시간 변경, 본인 종료 확인, 후기와 기록의 중복, 평균 별점과 실패 기록을 검증했다. |
| E | 원본에서 Kotlin 정적 검사와 테스트 컴파일을 확인했다. Docker가 없어 임시 복사본에서 Testcontainers 연결만 로컬 PostgreSQL 15로 바꿔 전체 빌드와 42개 테스트를 통과했다. 기존 PostgreSQL 17 테스트 설정은 유지했다. 문서 검사 테스트 5개와 Wiki 생성도 확인했다. |

별도 임시 DB에 V1~V3과 합성 데이터를 넣었다. 닉네임 충돌 시 V4가 중단되고 중복을 정리한 뒤 재적용하면 회원 2명, 기존 알림의 읽음, 선택 결과, 별점 없는 후기와 결과 미상 기록이 유지됐다. 공유 DB, 외부 SDK, CI와 배포는 이 결과에 포함하지 않는다.

## 회고

저장소 안에서 입력을 검증하면 Spring이 입력 오류를 DB 예외로 변환하는 사례가 있었다. 후보 객체를 만들 때와 예약 명령을 처리할 때 검증하도록 경계를 바꿨다. 재추천을 도입하면서 기존 화면의 동률 확정과 예약 요청이 새 회차를 변경할 수 있어 두 요청에 회차 확인을 추가했다.
