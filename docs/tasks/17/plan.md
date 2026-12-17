# 모바일 API 명세 전달

상태: 완료 · 갱신: 2026-12-17

- [x] [인수 조건](spec.md)과 기존 도메인, 인증 응답을 대조했다.
- [x] 모바일 화면별 계약, 예시와 연동 안내를 작성한다.
- [x] 문법과 스키마, 구현된 경로, 공유 화면을 확인한다.

## 판단

구현 시점과 앱 작업 시점이 다르다. 설계용 문서와 실행 중인 서버 계약을 분리하고, 모바일 문서에서 경로별 상태를 보이도록 한다.

## 검증과 회고

- [모바일 계약](../../api/mobile.yaml)에서 94개 작업과 요청, 성공, 공통 오류 예시 253개를 검사했다. [앱 연동 가이드](../../api/mobile.md)에서 화면별 순서와 복구 방법을 확인할 수 있다.
- `develop@0a7b0cc`에 포함된 6개와 [PR #16](https://github.com/roomaround/roomaround-be/pull/16)의 닉네임 조회 1개를 구분했다. 격리한 PostgreSQL에서 두 버전의 인증 테스트로 springdoc 응답을 추출하고 경로, 인증, 모델명, 필드와 필수값, 헤더, 상태와 오류 코드를 대조했다. 공통 오류를 각 경로에 적용한 요청과 응답 예시가 각각 48개, 55개 통과했다. 실제 SDK와 개발 서버 배포는 확인하지 않았다.
- Swagger UI의 전체 목록과 인증 상태별 필터, 투표 예시 전환을 로컬에서 확인했다. 앱에서 직접 사용할 수 있도록 수신 데이터와 발신 요청에 합성 예시를 넣었다. 설계 작업은 공통 DTO만으로 구현 여부를 판단하기 어려워 각 연산에도 상태를 표시했다.
- 독립 리뷰로 예약 확정, 수정, 취소의 버전 연결과 매장 ID 출처를 바로잡았다. 재추천 조건과 초대 미리보기, 중복 기록 수정 시 확인 필드도 보완했다. 오류 요청 ID의 UUID 형식과 Retry-After 타입을 수정했다. 명세 자체만 검사하면 같은 오류를 예시와 스키마에 반복해도 통과하므로 실제 서버 스키마에도 예시를 대조한다. 잘못된 요청 ID를 넣은 대조용 문서가 거부되는 것을 확인했다.

재검증은 별도의 Python 환경에 아래 패키지를 설치하고 저장소 루트에서 실행한다. 실제 계약 대조에는 각 버전의 /v3/api-docs 응답을 JSON으로 저장해 사용한다. 이후 구현이 늘어나면 상태 분류와 대상 검사를 함께 갱신한다.

```sh
python3 -m pip install openapi-spec-validator==0.8.5 PyYAML jsonschema
python3 scripts/check_mobile_api.py
python3 scripts/check_mobile_api.py --scope develop --actual /tmp/develop.json
python3 scripts/check_mobile_api.py --scope pr-16 --actual /tmp/pr-16.json
```
