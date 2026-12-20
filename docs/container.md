# API 컨테이너 실행과 진단

## 로컬 검증

JDK 21, Python 3.9 이상, Docker와 Compose 2.30 이상을 사용한다. [기존 PostgreSQL 단독 실행과 bootRun](../README.md#로컬-실행)은 그대로 사용할 수 있다.

```sh
./gradlew bootJar
scripts/test_container.sh
```

스크립트는 현재 CPU용 이미지를 만들고 고유한 Compose 프로젝트에서 임시 PostgreSQL과 API만 실행한다. 호스트에 포트를 열지 않는다. 일회용 DB에서만 앱과 함께 Flyway를 실행한다. 상태 확인과 정상 종료, 재시작 검증이 끝나면 테스트 프로젝트의 볼륨과 이미지 태그를 정리한다. 실패하면 어떤 단계에서 종료했는지 확인한다. 새 리소스를 추가할 때는 Gradle의 `processResources`와 검증 스크립트 양쪽에서 포함 범위를 검토한다.

## 외부 DB로 실행

EC2에는 검증한 이미지와 [Compose 설정](../compose.api.yaml)만 전달한다. 이행 계정으로 마이그레이션을 먼저 끝낸다. 다음 환경변수를 제공한다.

| 위치 | 변수 | 용도 |
| --- | --- | --- |
| 호스트 셸 | `ROOMAROUND_IMAGE` | 게시한 이미지의 다이제스트 포함 참조 |
| 호스트 셸 | `ROOMAROUND_ENV_FILE` | 저장소 밖에 둔 읽기 제한 파일의 절대 경로 |
| 위 파일 | `SPRING_DATASOURCE_URL` | TLS를 적용한 외부 PostgreSQL JDBC 주소 |
| 위 파일 | `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | 이행 권한이 없는 앱 계정 |
| 위 파일 | `SPRING_APPLICATION_JSON` | 필요한 경우 [인증 설정](api/auth.md#서버-설정과-배포)의 앱 ID와 정책 등을 한 줄 JSON으로 전달 |

파일은 소유자만 읽게 하고 줄마다 `이름=값`으로 작성한다. [raw 형식](https://docs.docker.com/reference/compose-file/services/#format)은 따옴표와 달러 기호도 그대로 전달한다. 값을 인용 부호로 감싸지 않는다. Docker 관리자에게 환경변수가 보일 수 있어 설정 전체나 inspect 출력은 공유하지 않는다. DB 이행 계정이나 AWS 키는 전달하지 않는다.

```sh
docker compose -f compose.api.yaml config --quiet
docker compose -f compose.api.yaml up -d --wait --wait-timeout 180
docker compose -f compose.api.yaml exec -T api wget -qO- http://127.0.0.1:8080/actuator/health
docker compose -f compose.api.yaml stop api
```

상태 확인은 컨테이너 안에서만 실행한다. 같은 네트워크의 프록시는 `api:8080`으로 전달한다. 서버에서는 Flyway가 꺼져 있고 현재 JDBC 쿼리가 사용하는 테이블은 Hibernate가 검증하지 않는다. 빈 DB도 상태 조회에 성공할 수 있다. 배포 전에 이행 계정으로 Flyway 이력과 체크섬, 미적용 버전이 없는지 확인하고 앱 계정의 실제 쿼리 권한을 검사한다. [DB 이행](https://github.com/roomaround/roomaround-be/issues/24)과 [프록시 뒤 로그인 요청의 IP 구분](https://github.com/roomaround/roomaround-be/issues/25)을 검증한 뒤 외부에 공개한다. 전달 헤더를 임의로 신뢰하지 않는다.

실행 JAR에는 로컬 프로필의 기본 접속값이 없으므로 기존에 직접 JAR를 사용했다면 접속 설정을 주입한다.

## 장애 확인과 복구

- `no matching manifest` 또는 `exec format error`가 나면 서버 CPU와 이미지의 플랫폼을 확인한다. 빌드한 머신이 x86-64라면 ARM64용 이미지를 별도로 만들어 검증한다.
- API 시작이 늦으면 `docker compose -f compose.api.yaml ps -a`로 종료 여부부터 확인한다. DB 연결, TLS, 이행 버전과 CPU 크레딧을 점검한다. `UP`만으로 외부 로그인이 검증되지는 않는다.
- 메모리 부족은 `docker stats --no-stream`과 컨테이너의 `/sys/fs/cgroup/memory.events`에서 확인한다. 종료 코드 137만으로 OOM으로 단정하지 않는다. 호스트 여유가 지속해서 부족하면 같은 아키텍처의 상위 사양을 검토한다.
- 실패하면 새 컨테이너를 중지하고 현재 스키마와 호환되는 직전 이미지 다이제스트와 설정으로 다시 기동한다. 자동으로 DB를 되돌리지 않는다.
