# API 이미지와 실행 환경

[명세](spec.md) · [계획](plan.md)

개발 서버에서 컴파일하지 않도록 Gradle이 만든 실행 JAR 하나만 이미지 빌드 입력으로 허용한다. JRE는 대상 CPU의 네이티브 이미지를 사용한다. Java를 PID 1로 실행하고 Spring의 종료 대기 시간보다 긴 Compose 유예 시간을 둔다.

서버는 외부 PostgreSQL과 이미 마이그레이션된 스키마를 전제로 한다. 로컬 검증만 일회용 PostgreSQL과 Flyway를 함께 실행한다. 기존 개발 DB의 볼륨과 호스트 포트를 재사용하지 않는다.
