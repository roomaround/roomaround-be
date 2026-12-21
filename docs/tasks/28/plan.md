# 약관 조회 구현 계획

상태: 진행 중 · 갱신: 2026-12-21

## 완료 조건

[명세](spec.md)의 인수 조건을 HTTP 테스트와 계약 비교로 확인한다.

## 진행 상황

- [x] 현행 가입 버전 및 오류 계약 확인.
- [x] 설정 기반 조회, 가입 검증 및 공개 경로 추가.
- [x] 정상, 거부, 정책 변경 복구 테스트 및 모바일 계약 갱신.
- [x] 실제 springdoc 계약, 전체 로컬 빌드, 문서 검사.
- [ ] Swagger 링크 고정 및 최종 독립 리뷰.

## 발견과 결정

기존 버전 설정을 현행 게시본의 선택 기준으로 유지한다. 버전별 게시본 데이터는 서버 설정에 둔다. 같은 버전의 URL과 적용 시각은 함께 유지한다. 실제 배포 환경의 설정을 변경하지 않는다.


## 검증 결과와 한계

- `ra-dev build` 통과. Kotlin lint, detekt, 전용 PostgreSQL 통합 테스트 포함 66개 성공. 현행/과거 조회, 미등록/잘못된 버전, 공개 GET 한정, 이전 설정에서 발급한 가입 토큰의 `POLICY_CHANGED`와 재로그인 후 동의 저장을 검증했다.
- `scripts/check_mobile_api.py --actual build/test-results/test/mobile-api.json` 통과. 전체 연산 91개, 구현 9개 springdoc 비교와 262개 명세 예시를 검사했다. `scripts/test_mobile_api.py` 24개 테스트 통과.
- `scripts/test_check_docs.py` 5개 테스트 및 `scripts/check_docs.py` 통과.
- 독립 리뷰에서 URL 경로에 쓸 수 없는 버전 설정 위험을 발견했다. 설정과 요청, 모바일 및 springdoc 계약에 동일한 버전 패턴을 적용하고 위 검사를 다시 통과했다.
- 실제 게시본과 URL, 개발/운영 배포 및 실제 앱 연동은 팀 확정 이후 확인한다.
