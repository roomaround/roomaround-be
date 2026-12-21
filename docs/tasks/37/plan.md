# 테마 탐색 작업 계획

상태: 진행 중 · 갱신: 2026-12-22

## 완료 조건

[명세](spec.md)의 조회와 격리 검증을 마치고 [설계](design.md)에 후속 계약을 남긴다.

## 진행 상황

- [x] V6과 공통 커서, 모듈 의존성을 확인했다.
- [x] 검색과 상세, 공개 후기 조회를 구현하고 격리된 합성 데이터로 검증했다.
- [x] 독립 검토에서 발견한 공백 처리 차이와 긴 이름의 커서 길이 초과를 수정하고 재검토했다. 공용 통합은 설계 문서에 남겼다.

## 발견과 결정

회원 조회는 외부 조합 계층에서 전달하고 공개 후기 집계는 community가 담당한다. 작성일이 없는 행은 최신순으로 나열하지 않는다.

## 검증 결과와 한계

ThemeDiscoveryTest 6건, ThemeRankingTest 2건, ArchitectureTest 1건과 ktlintCheck, detektCheck가 통과했다. PostgreSQL의 후기 집계와 작성일이 있는 합성 후기의 커서 검증을 분리했다. 첫 단계에서는 HTTP와 실제 환경을 확인하지 않았다.

## 회고

후기 저장 시각과 공개 기준이 확정되면 같은 조건으로 집계와 미리보기를 다시 검증한다.

## HTTP 통합 단계

- [x] 탐색 전용 HTTP, 보안 경로, 응답 모델을 연결한다.
- [x] 격리 요청과 임시 명세를 비교하고 독립 검토한다.


HTTP 단계는 ThemeDiscoveryApiTest 6건과 ThemeDiscoveryTest 6건, ThemeRankingTest 2건, ArchitectureTest 1건으로 검증했다. ktlintCheck와 detektCheck, 문서 검사 및 문서 검사 자체 테스트 5건, 모바일 계약 검사 자체 테스트 24건도 통과했다. 독립 리뷰에서 축약 UUID 허용, springdoc 배열 제약 및 빈 후기 스키마 누락, 고정 경로 임시 JSON 출력 세 건을 발견해 수정 및 재검토했다.

임시 모바일 명세와 실제 springdoc을 대조한 결과는 [설계](design.md)의 HTTP 통합 결과에 기록했다. FE 안내와 README의 링크 세 개가 같은 기존 SHA를 가리키고 구현 개수가 임시 명세와 일치함을 검증했다. 승인 범위상 공유 명세는 설계 상태이므로 기존 원본과 실제 springdoc의 비교는 세 구현 경로의 develop 상태 누락으로 실패한다. 공동 명세의 변경 및 실제 게시 링크 검증, 필수 데이터 계약 결정은 후속 통합 범위다.


## 공용 제공자와 계약 개선 단계

- [x] #35가 반영된 develop을 병합하고 신규 공용 조회 파일만 분리했다.
- [x] #37 탐색 필터 제공자 연결, 빈 필터 및 지점 출처 검증과 독립 리뷰를 끝냈다.
- [ ] Flyway 인계 이후 실제 작성일과 공개 후기 집계·목록·응답 및 공동 명세를 완성한다.

공용 커밋 2919793f910c59cce63b32022aad9d5b446d06e9는 #39에서 독립 사용 가능하다. 최신 develop 임시 사본으로 단독 적용을 검증했고 별도 리뷰에서 결함이 발견되지 않았다.

필터와 출처 통합 후 SharedPublicReadsTest 2건, ThemeDiscoveryApiTest 6건, ThemeDiscoveryTest 6건, ThemeRankingTest 2건, ArchitectureTest 1건 및 ktlintCheck, detektCheck, 문서 검사가 통과했다. 독립 리뷰에서 추가 결함을 발견하지 못했다. Flyway 인계까지 후기 작성 시각과 실제 공개 상태 집계, 공동 명세 변경은 대기한다.
