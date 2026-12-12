# cowork-preference

## 역할

사용자·팀·채널의 설정과 사용자 정의 역할 정책을 전담 관리합니다.

- 사용자 상태·표시 설정, 팀·채널 설정과 채널별 알림 설정
- 프로젝트 역할과 팀 사용자 정의 역할·권한·멤버 할당
- 역할 기본 권한, 채널별 역할 권한 덮어쓰기 정책과 GitHub 저장소 라벨 정책
- 요청자 본인의 계정/팀/채널/프로젝트 유효 권한과 판정 근거 조회
- 채널 웹훅 설정·비밀키 해시 소유, 보안 모드 변경과 Kafka 상태 발행
- 설정 캐시·상태 만료 처리와 변경 이벤트 발행

## 스택

- Kotlin / Java 26 / vaxcer 1.4.0-SNAPSHOT (검증한 빌드 `1.4.0-20261211.175141-4`)
- Kotlin Toolchain / vaxcer-ksp (의존성 주입, HTTP 핸들러 호출, `@Select` 저장소 구현 생성)
- Jakarta Validation / Hibernate Validator
- vaxcer-data / R2DBC / PostgreSQL / Flyway
- vaxcer-data-redis / vaxcer-data-kafka / vaxcer-data-flyway / vaxcer-openapi

같은 버전의 이전 스냅샷이 로컬에 캐시되어 새 API를 찾지 못하면, 모듈 디렉터리에서 `./kotlin --shared-cache-dir="$PWD/build/kotlin-cache" package`로 새 캐시를 사용해 빌드합니다.

## 포트

| 용도 | 컨테이너 포트 |
|------|---------------|
| HTTP | `9001` |

Gateway의 `GET /api/preference/health`는 프로세스 생존 확인용 `/health/live`로 연결됩니다.
기본 배포에서 `/health`와 Nomad가 호출하는 `/health/ready`는 PostgreSQL과 팀 멤버 프로젝션이 준비되면 `200`을 반환합니다. `REDIS_HOST`와 `REDIS_PORT`로 연결한 캐시에 장애가 발생하면 설정은 PostgreSQL에서 조회하고 캐시 실패는 `preference.cache.failures` 지표에 기록합니다.
`vaxcer.data.redis.url` 또는 `VAXCER_DATA_REDIS_URL`을 직접 지정하면 vaxcer가 Redis 연결을 관리하며 준비 상태에 Redis 검사도 포함합니다.

## 환경변수

운영 설정 입력은 [서비스 선언](../deploy/production/config/services.json)에 정의되어 있습니다.

| 변수                                                       | 설명                                   |
|------------------------------------------------------------|----------------------------------------|
| `APP_CONFIG_PROFILE`                                       | 설정 프로파일                          |
| `DB_HOST`                                                  | 데이터베이스 호스트                    |
| `DB_PORT`                                                  | 데이터베이스 포트                      |
| `DB_NAME`                                                  | 데이터베이스 이름                      |
| `DB_USERNAME`                                              | 데이터베이스 사용자명                  |
| `DB_PASSWORD`                                              | 데이터베이스 비밀번호                  |
| `KAFKA_BOOTSTRAP_SERVERS`                                  | Kafka broker 주소                      |
| `KAFKA_SECURITY_PROTOCOL`                                  | 운영에서는 `SASL_SSL`                  |
| `KAFKA_SASL_MECHANISM`                                     | SCRAM 인증 방식                        |
| `KAFKA_SASL_USERNAME`                                      | Kafka SASL 사용자명. SASL 사용 시 필수 |
| `KAFKA_SASL_PASSWORD`                                      | Kafka SASL 비밀번호. SASL 사용 시 필수 |
| `KAFKA_SSL_CA_LOCATION`                                    | Kafka CA PEM 파일 경로                 |
| `REDIS_HOST`                                               | 설정 캐시 Redis 호스트                 |
| `REDIS_PORT`                                               | 설정 캐시 Redis 포트                   |
| `WEBHOOK_SECRET_ENCRYPTION_KEY`                            | 웹훅 비밀키 재생을 위한 암호화 키      |
| `WEBHOOK_URL_SIGNING_KEY`                                  | 웹훅 URL 서명 키                       |
