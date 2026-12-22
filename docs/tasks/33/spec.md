# 모바일 목록의 커서 검증과 공통 오류 응답 적용

[이슈 #33](https://github.com/roomaround/roomaround-be/issues/33) · [공통 HTTP 계약](../../api/conventions.md) · [모바일 계약](https://github.com/roomaround/roomaround-be/blob/33d46c74524be0bd2793e2b506d09d68e5ca53e4/docs/api/mobile.yaml)

## 범위와 인수 조건

- 공통 목록 조회는 기본 20건, 1~50건을 허용한다. 범위를 벗어난 limit은 400 INVALID_REQUEST다.
- 버전, 목록 대상(리소스 포함), 조회 회원 또는 비로그인 상태, 정규화한 필터, 정렬, 마지막 정렬 값과 고유 ID를 연결한다. 변조, 빈 커서, 조건 변경은 400 INVALID_CURSOR다.
- 반환할 항목보다 한 건 더 조회하고 반환한 마지막 항목의 키로 다음 커서를 발급한다. 마지막 또는 빈 페이지에는 nextCursor가 null이다. 동일 시각의 항목과 첫 페이지 이후 추가된 항목이 있어도 배타적 키 조회에서 이미 반환한 항목을 반복하지 않는다.
- 리소스 접근 여부는 첫 페이지와 이후 페이지마다 별도로 확인한다. 권한이 없거나 존재를 숨겨야 하는 대상은 계약에 따라 403 FORBIDDEN 또는 404 NOT_FOUND를 반환한다.
- 기존 인증 오류 및 MVC 오류가 공통 ApiProblem과 응답 헤더를 사용한다. 인증 누락, 만료, 무효 토큰의 401 코드와 요청별 서버 생성 요청 ID를 검증한다.
- 현재 구현된 모바일 업무 HTTP API는 인증 관련 7개다. 목록 공통 구성 요소를 Kotlin에 구현하고 테스트용 컨트롤러에서 검증한다. 모바일 계약의 91개 operation, 생산 HTTP 경로, DB 스키마와 배포 설정을 바꾸지 않는다.
