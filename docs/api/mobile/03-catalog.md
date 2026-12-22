# 홈과 탐색 모바일 연동 안내

카탈로그 필터, 테마 검색과 상세 조회를 구현했습니다. 토큰은 선택이며 잘못된 토큰은 401입니다. 테마 탐색은 개발 DB V7 이행 승인과 서버 배포가 완료된 환경에서 호출할 수 있습니다. 필터의 maxCapacity는 필수 nullable, 상세의 venue.sourceUrl과 venue.verifiedAt은 지점 출처입니다.
