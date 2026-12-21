# 선택 취향 서비스와 모바일 연동

상태: 진행 중 · 갱신: 2026-12-22

## 완료 조건

[명세](spec.md)의 조건을 서비스와 HTTP 경계에서 검증한다.

## 진행 상황

- [x] 회원 저장 계약으로 조회와 전체 교체를 구현한다.
- [x] 격리된 PostgreSQL로 거절 시 롤백, 본인 범위와 투표 보존을 확인한다.
- [ ] HTTP 연동 후 성공 및 거부 응답, 모바일 명세와 예시, FE 안내 및 Swagger 링크를 확인한다.

## 발견과 결정

장르와 난이도의 고정 목록은 아직 없다. 기준 데이터의 이름 규칙을 따르고 공포도는 FearLevel을 사용한다. 지역은 기존 외래 키로 검증한다. 회원 저장소가 지역의 상관없음을 별도 행으로 남기지 않으므로 저장 직후 다시 읽어 조회와 같은 값을 반환한다.

## 검증과 다음 작업

PostgreSQL 17에서 PreferencesServiceTest 4건과 ArchitectureTest 1건이 통과했다. ktlintCheck와 detektCheck도 통과했다. HTTP 연결 시 인증 실패, 잘못된 입력과 INVALID_REGION의 응답 매핑을 확인한다. 새 추천에서 취향을 사용하는 흐름은 별도 연동 검증이 필요하다.

## 회고와 호환성

독립 리뷰에서 현재 범위의 결함은 발견되지 않았다. 기존 가입 경로는 정해진 공포도 외의 문자열도 저장할 수 있다. 예를 들어 매우 높음은 조회되지만 그대로 다시 저장하면 거절된다. HTTP 연동 때 기존 값 표시와 재선택 안내를 확인한다.

## HTTP 연동 (2026-12-22)

- [x] GET/PUT 및 서비스 토큰 인증, 공통 오류 응답을 연결했다.
- [x] 실제 가입의 비표준 공포도는 본인에게 저장된 값으로 다시 요청할 때 허용한다. 이후 정규 값으로 바꾸면 이전 비표준 값은 거절한다.
- [x] HTTP 테스트 5건, 서비스 테스트 5건, ArchitectureTest 1건, ktlintCheck와 detektCheck가 통과했다.
- [x] 독립 리뷰에서 발견된 경합과 문자열 강제 변환을 수정했다. 회원 행을 잠근 뒤 이전 공포도를 읽어 같은 회원의 쓰기를 직렬화하며, PostgreSQL 잠금 대기 테스트로 확인했다. 입력 DTO에서 숫자와 불리언을 거절하는 HTTP 테스트도 통과했다. 리뷰어가 수정 사항을 재검토했다.
- [x] 공유 명세의 임시 사본을 실제 springdoc으로 검사했다.
- [ ] 공유 문서 예약 확보 후 최신 기준으로 반영하고 전체 검사 및 게시 승인을 확인한다.

### 모바일 계약 적용 지침

임시 사본은 워크스페이스 밖의 `/tmp/ra36-mobile.Dm4Ub3`에 있다. `mobile.patch`는 이 작업 시작 시점의 모바일 YAML, FE 가이드와 README 변경 초안이다. #35의 변경 이후에는 집계 및 버전, 링크를 최신 파일 기준으로 계산한다.

- myPreferences와 savePreferences의 x-status를 develop으로, 요약을 구현으로 바꾼다. 가입에 사용되는 Taste와 동일한 필드 및 배열 제한을 가진 PreferenceInput 스키마를 추가하고 PUT의 입력 참조만 교체한다. 응답 PreferencesView는 기존 Taste/null 계약을 유지한다.
- 지역 제한 없음이 빈 배열로 반환되는 점, 현재 저장된 비표준 공포도 재저장 조건과 전체 교체를 설명한다. E400InvalidRequestInvalidRegion의 INVALID_REQUEST 예시 errors는 실제 응답대로 빈 배열로 바꾼다.
- 기존 91개 작업 중 구현 9개에서 11개, 설계 82개에서 80개로 바뀌는 것을 확인했다. #35 반영 이후 집계와 초안 버전, 기준일 및 FE 흐름을 함께 갱신한다.
- 임시 Swagger 및 다운로드 링크의 MOBILE_YAML_COMMIT_SHA 표시는 최종 명세 커밋의 40자리 SHA를 넣는 자리다. 공유 링크 검증은 명세 반영 및 게시 이후 수행한다.

`scripts/check_mobile_api.py <임시 mobile.yaml> --actual <preferences-api.json>` 결과는 91 operations, 11 compared, develop 11, design 80, examples 262, live_examples 78이다. 실제 springdoc은 PreferencesApiTest에서 추출했다. 서비스 범위의 기존 추천 후보 및 투표 보존 테스트도 다시 통과했다. 새 추천 생성의 취향 반영은 후속 추천 연동 검증이 필요하다.
