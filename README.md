# MCSI

국내 마인크래프트 서버의 접속자 수를 1분마다 모아 보여주는 통계 사이트입니다.
[mc-server.info](https://mc-server.info)를 새로 만든 버전입니다.

## 기능
- 대시보드: 전체 동시 접속자, 오늘·역대 최고, 24시간 그래프, 버전 분포
- 순위: 현재 접속자, 역대·오늘·어제 최고 접속자
- 서버 상세: 접속자 그래프, 장기 기록(7일 · 유료 1년), 버전·MOTD 변경 기록
- 서버 추가: Cloudflare Turnstile, 한국 IP만 허용, 내부망 주소 차단
- 구글 로그인 (키를 넣었을 때만 켜짐)
- 서버 주인 인증 (MOTD에 코드 넣기) → 서버 소개글·링크, 유료 서버는 배너 이미지와 디스코드 장애 알림
- 홍보 배너 `/banner/{서버 이름}.png` (468×60, 1분마다 새로 그림). 유료 서버는 `?style=dark|light|accent`
- 유료 서버는 서버 상세 화면에 "유료" 표시와 유료 기간이 나옴 (목록에는 표시 없음)
- 관리자 화면 (`/admin`): 밴, 숨김·복구·완전 삭제, 공지, 유료 기간 설정, 서버 주인 해제

## 기술
| 항목 | 사용 |
|---|---|
| 언어 · 프레임워크 | Java 25 · Spring Boot 4.2 · Thymeleaf |
| DB | MariaDB 12.3 · Flyway |
| 화면 | Bootstrap 5 · Chart.js 4 · 나눔고딕코딩 |
| 실행 | Docker Compose (앱 + MariaDB) |

## 폴더 구조
```
.
├── app/            Spring Boot 앱 (웹 + 수집기)
│   └── src/main/resources/db/migration/   DB 스키마 (Flyway)
├── .github/        CI (테스트 자동 실행)
├── compose.yaml    앱 + MariaDB 구성
└── .env.example    설정 값 템플릿
```

## 실행
```bash
cp .env.example .env   # 값 채우기 (DB_PASSWORD, ADMIN_PASSWORD 등)
docker compose up -d --build
```
`http://localhost:8086` 에서 열립니다.

- 서버 추가는 `TURNSTILE_*`, `KISA_API_KEY` 가 모두 있어야 열립니다.
- 회원 로그인(Google)은 `GOOGLE_*` 키가 있어야 됩니다. 키가 없으면 로그인 화면에 "준비 중"이라고 나옵니다.
- 디스코드 장애 알림은 `MCSI_ALERT_KEY`(`openssl rand -base64 32` 로 만든 값)가 있어야 켜집니다. 웹후크 주소를 이 키로 암호화해 저장하므로, 키를 바꾸면 주인들이 주소를 다시 넣어야 합니다. 값이 32바이트 base64 가 아니면 앱이 시작하지 않습니다.
- 방문자 국가·IP를 Cloudflare 헤더로 판단하므로, 운영할 때는 Cloudflare를 거친 접속만 받도록 앞단을 막아 두세요.
- 화면은 Content-Security-Policy 로 외부 스크립트를 막습니다. Cloudflare 의 Web Analytics, Rocket Loader 처럼 스크립트를 끼워 넣는 기능은 끄거나, 켤 거라면 `SecurityConfig` 의 정책에 주소를 더하세요.
- 배너 올리기는 요청 하나가 최대 3MB 입니다. 앞단 프록시(NPM 등)의 요청 크기 제한이 이보다 작으면 늘려 주세요.
- 앱은 메모리 1GB(`mem_limit`) 안에서 돌고, 자바 힙은 그 75%입니다. 서버 사양에 맞게 `compose.yaml` 에서 조정하세요.

### 로컬에서 서버 넣어 보기
처음 띄우면 서버가 하나도 없습니다. 서버는 `/add` 에서만 추가할 수 있습니다 (관리자 화면에서는 새로 만들 수 없음).

`/add` 를 로컬에서 쓰려면 `.env` 에 다음을 넣고 다시 띄우세요.
```bash
# Cloudflare Turnstile 테스트 키 (항상 통과)
TURNSTILE_SITE_KEY=1x00000000000000000000AA
TURNSTILE_SECRET_KEY=1x0000000000000000000000000000000AA
# 서버 IP 국가 확인은 실제 KISA 키가 필요합니다
KISA_API_KEY=발급받은-키
# 로컬은 Cloudflare 를 거치지 않아 국가 헤더가 없으므로 국가 확인을 끔 (운영에서는 쓰지 마세요)
MCSI_ADD_REQUIREKOREANVISITOR=false
```
- 국내 공인 IP의 서버만 등록됩니다. 내부망·이 컴퓨터 주소(127.0.0.1 등)는 막혀 있습니다.
- 키 없이 화면만 보고 싶다면 DB에 직접 넣어도 됩니다. 주소는 실제 서버로 바꾸세요. 1분 안에 수집이 시작됩니다.
  ```bash
  echo "INSERT INTO servers (name, host, port, created_at) VALUES ('예시', 'play.example.kr', 25565, UTC_TIMESTAMP(3))" \
    | docker compose exec -T mariadb sh -c 'mariadb -umcsi -p"$MARIADB_PASSWORD" mcsi'
  ```

## 개발
```bash
cd app
./gradlew test   # MariaDB 컨테이너(Testcontainers)로 통합 테스트, Docker 필요
```
GitHub Actions 가 push·PR 마다 같은 테스트를 돌립니다 (`.github/workflows/ci.yml`).

자세한 내용은 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)(코드 구조)와 [docs/OPERATIONS.md](docs/OPERATIONS.md)(운영·백업)를 보세요.

## 라이선스
Copyright (C) 2026 코딩하는나무 (Codingtree)

[GNU AGPL-3.0](LICENSE)로 배포합니다. 고쳐서 웹사이트로 운영하면 그 소스도 같은 라이선스로 공개해야 합니다.

함께 들어 있는 외부 파일은 각자의 라이선스를 따릅니다.
- 나눔고딕코딩 글꼴: SIL Open Font License 1.1 (`app/src/main/resources/static/fonts/OFL.txt`)
- Bootstrap, Bootswatch(Cosmo), Chart.js: MIT (`app/src/main/resources/static/vendor/` 각 파일 머리말)
