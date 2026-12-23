# 운영 안내

MCSI 를 서버에 띄우고, 업데이트하고, 백업하고, 문제를 찾는 방법을 정리한 문서입니다.
명령은 모두 저장소 맨 위 폴더(`compose.yaml` 이 있는 곳)에서 실행한다고 가정합니다.

## 준비물

| 항목 | 내용 |
|---|---|
| Docker · Docker Compose | 앱과 MariaDB 를 컨테이너로 띄웁니다. 빌드도 컨테이너 안에서 하므로 서버에 자바를 따로 깔 필요는 없습니다. |
| Git | 저장소를 받고 업데이트할 때 씁니다. |
| 메모리 | 앱 1GB, MariaDB 1GB 한도(`compose.yaml` 의 `mem_limit`). 서버 사양에 맞게 조정합니다. |
| 앞단 프록시 | NPM(Nginx Proxy Manager) 등. 앱의 `8086` 포트로 연결합니다. |
| Cloudflare | 방문자 IP·국가를 Cloudflare 헤더로 판단하므로 앞단에 둡니다. |
| 외부 키 | Turnstile, KISA, Google 로그인 키 등. 아래 환경 변수 표를 보세요. |

## 환경 변수

`.env.example` 을 `.env` 로 복사해서 채웁니다. `.env` 는 git 에 올리지 않습니다.

```bash
cp .env.example .env
chmod 600 .env
```

| 변수 | 꼭 필요? | 없거나 틀리면 |
|---|---|---|
| `DB_PASSWORD` | 필수 | `docker compose` 가 시작부터 멈춥니다. |
| `DB_ROOT_PASSWORD` | 필수 | `docker compose` 가 시작부터 멈춥니다. |
| `TURNSTILE_SITE_KEY` | 서버 추가용 | 셋(Turnstile 두 개 + KISA) 중 하나라도 비면 `/add` 가 닫힙니다. |
| `TURNSTILE_SECRET_KEY` | 서버 추가용 | 위와 같습니다. |
| `KISA_API_KEY` | 서버 추가용 | 위와 같습니다. 서버 IP 가 한국인지 확인할 때 씁니다. |
| `MCSI_ADD_REQUIREKOREANVISITOR` | 선택 (기본 `true`) | 운영에서는 두지 않습니다. Cloudflare 없이 로컬에서 볼 때만 `false`. |
| `GOOGLE_CLIENT_ID` | 회원 기능용 | 둘 중 하나라도 비면 로그인 화면에 "준비 중"이 나옵니다. 서버 주인 인증, 소개글, 알림도 함께 못 씁니다. |
| `GOOGLE_CLIENT_SECRET` | 회원 기능용 | 위와 같습니다. |
| `MCSI_ALERT_KEY` | 알림용 | 비우면 디스코드 알림이 "준비 중"이 됩니다. 32바이트 base64 가 아니면 **앱이 시작하지 않습니다.** |
| `ADMIN_USERNAME` | 선택 (기본 `admin`) | |
| `ADMIN_PASSWORD` | 관리자용 | 비어 있거나 12자보다 짧으면 관리자 로그인이 막힙니다 (로그에 경고). |

`DB_HOST`, `DB_NAME`, `DB_USER` 는 `compose.yaml` 이 직접 정하므로 `.env` 에 넣지 않습니다.

키를 새로 만들 때는 다음처럼 합니다.

```bash
openssl rand -base64 32   # MCSI_ALERT_KEY
openssl rand -base64 18   # ADMIN_PASSWORD
```

### MCSI_ALERT_KEY 는 절대 바꾸지 않습니다

디스코드 웹후크 주소는 이 키로 암호화해서 DB 에 저장합니다.

- 키가 바뀌면 저장된 주소를 모두 읽지 못합니다. 알림은 이유 `KEY` 로 멈추고, 주인들이 주소를 다시 넣어야 합니다.
- 서버를 옮길 때는 **기존 `.env` 의 값을 그대로** 가져갑니다. 새로 만들지 않습니다.
- `.env` 는 DB 백업과 따로, 안전한 곳에 함께 보관해 두세요.

### Google 로그인 콜백 주소

Google 콘솔의 OAuth 클라이언트에 다음 주소를 등록해야 합니다. 도메인이 바뀌면 여기도 바꿉니다.

```
https://<사이트 도메인>/login/oauth2/code/google
```

로그인은 `openid` 범위만 씁니다. 이름·이메일·사진은 저장하지 않습니다.

## 처음 띄우기

```bash
git clone <저장소 주소> mcsi-2026
cd mcsi-2026
cp .env.example .env     # 값 채우기
docker compose up -d --build
```

- MariaDB 가 healthy 가 된 뒤에 앱이 시작합니다.
- 앱이 시작하면서 Flyway 가 DB 스키마를 만듭니다. 따로 SQL 을 넣을 필요가 없습니다.
- 첫 수집은 시작 10초 뒤, 그다음부터 1분마다 돕니다.
- 처음에는 서버가 하나도 없습니다. 서버는 `/add` 에서만 추가할 수 있습니다.

확인합니다.

```bash
docker compose ps
curl -fsS http://localhost:8086/actuator/health
```

`{"status":"UP"}` 이 나오면 정상입니다.

## 업데이트 배포

CI 는 테스트만 돌리고 배포는 하지 않습니다. 배포는 서버에서 직접 합니다.

```bash
git pull
docker compose up -d --build
```

- 이미지를 다시 빌드하고, 바뀐 컨테이너만 다시 띄웁니다.
- 새 DB 마이그레이션이 있으면 앱이 시작할 때 Flyway 가 자동으로 적용합니다.
- 마이그레이션이 들어간 업데이트 전에는 **먼저 DB 를 백업**하세요 (아래).
- 앱은 종료 신호를 받으면 8초 안에 정리하고 내려갑니다.

재시작하면 다음이 초기화됩니다.

- 로그인 세션 (회원·관리자 모두 다시 로그인)
- 시도 횟수 제한 (서버 추가, 주인 인증, 알림 테스트, 관리자 로그인)
- 그날 방문자 중복 확인 목록 (재시작 뒤 같은 방문자가 다시 셀 수 있음)

빌드 캐시가 쌓여 디스크가 부족하면 `docker builder prune` 으로 비웁니다.

## DB 백업과 복원

DB 데이터는 `./data/mariadb` 폴더에 있습니다 (git 에 올리지 않음).
배너 이미지도 파일이 아니라 DB 안(`server_banners`)에 들어 있으므로, DB 만 백업하면 됩니다.
백업 파일은 `./backups/` 에 두면 git 에 올라가지 않습니다.

### 백업

```bash
mkdir -p backups
docker compose exec -T mariadb sh -c \
  'mariadb-dump -uroot -p"$MARIADB_ROOT_PASSWORD" --single-transaction --hex-blob mcsi' \
  | gzip > backups/mcsi-$(date +%Y%m%d-%H%M).sql.gz
```

- `--single-transaction` 이라 앱을 멈추지 않고 백업할 수 있습니다.
- 백업 파일을 다른 컴퓨터나 저장소에도 복사해 두세요.

### 복원

수집이 계속 쓰지 않도록 앱을 먼저 멈춥니다.

```bash
docker compose stop app
gunzip -c backups/<백업 파일>.sql.gz \
  | docker compose exec -T mariadb sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" mcsi'
docker compose start app
```

- 덤프에는 Flyway 기록 표도 들어 있습니다. 앱은 그다음 버전의 마이그레이션부터 이어서 적용합니다.
- 비어 있는 새 DB 에 복원하는 것이 가장 깔끔합니다.

### 다른 서버로 옮기기

1. 옛 서버에서 백업을 만듭니다.
2. 옛 서버의 `.env` 를 새 서버로 그대로 복사합니다 (`MCSI_ALERT_KEY` 포함).
3. 새 서버에서 저장소를 받고, MariaDB 만 먼저 띄웁니다.
   ```bash
   docker compose up -d mariadb
   ```
4. 위 "복원" 명령으로 백업을 넣습니다.
5. 앱을 띄웁니다.
   ```bash
   docker compose up -d --build
   ```
6. 앞단 프록시와 Cloudflare 의 연결 대상을 새 서버로 바꿉니다.

`./data/mariadb` 폴더를 통째로 복사해도 되지만, 두 컨테이너를 모두 멈춘 뒤 권한을 유지한 채 복사해야 합니다.
이 경우 MariaDB 의 첫 시작이 몇 분 걸릴 수 있습니다. 덤프로 옮기는 쪽이 더 안전합니다.

## 로그와 상태 확인

### 상태

```bash
docker compose ps
```

| 컨테이너 | 상태 검사 |
|---|---|
| `mcsi-app` | `/actuator/health/readiness` 를 30초마다 확인. 시작 후 60초는 실패를 세지 않습니다. |
| `mcsi-mariadb` | `healthcheck.sh --connect --innodb_initialized` 를 10초마다 확인. 시작 후 5분은 실패를 세지 않습니다. |

밖으로 열린 상태 주소는 다음 셋뿐입니다. 자세한 내용은 보여 주지 않습니다.

- `/actuator/health`
- `/actuator/health/liveness`
- `/actuator/health/readiness`

화면 위쪽에 "수집 지연"이 보이면, 마지막 수집이 3분보다 오래됐다는 뜻입니다.

### 로그

```bash
docker compose logs -f app        # 앱 로그 따라 보기
docker compose logs --tail 200 mariadb
```

- 로그는 컨테이너마다 10MB 씩 5개까지만 남고, 넘으면 오래된 것부터 지워집니다.
- 수집 한 번마다 서버 수, 온라인 수, 접속자 수, 걸린 시간이 한 줄씩 찍힙니다.
- 관리자 화면의 모든 변경은 `admin: ...` 로 남습니다.

알아 두면 좋은 로그 문구입니다.

| 문구 | 뜻 |
|---|---|
| `previous collect round still running` | 앞 수집이 1분 안에 끝나지 않아 이번 수집을 건너뜀 |
| `our own internet looks down` | 우리 쪽 인터넷이 끊긴 것으로 보여 이번 수집을 저장하지 않음. 서버 장애로 기록하지 않습니다. |
| `internet check failed` | 인터넷 확인용 사이트에 접속하지 못했지만, 온라인 서버가 평소의 절반보다 많아 그대로 저장함 (최근에 온라인 서버가 하나도 없었을 때도 저장함). **계속 나오면** `application.yml` 의 `mcsi.collector.internet-check` 에 적힌 주소나 방화벽을 고칩니다. 고칠 수 없으면 값을 비워 확인을 끕니다. 그대로 두면 온라인 서버가 정말로 절반 이상 꺼졌을 때 우리 쪽 문제로 잘못 보고 모든 서버의 기록을 멈춥니다. |
| `ping hard timeout` | 한 서버의 응답 확인이 15초를 넘어 오프라인으로 처리함 |
| `blocked non-public address` | 서버 주소가 내부망 IP 로 바뀌어 접속하지 않음 (오프라인 처리) |
| `member login disabled` | `GOOGLE_*` 키가 없어 회원 로그인이 꺼짐 |
| `alert webhook unreadable (key changed?)` | `MCSI_ALERT_KEY` 가 바뀌어 저장된 웹후크를 읽지 못함 |
| `alert round failed` | 디스코드 알림 처리 중 오류 (수집은 계속됨) |

### 자동 정리

| 대상 | 보관 기간 |
|---|---|
| 1분 단위 기록 (`snapshots`) | 30일 |
| 시간 단위 통계, 버전·MOTD 기록 | 400일 |
| 일별 통계, 전체 접속자 기록, 방문자 수 | 계속 보관 |

정리는 매일 한국 시간 04:30 에 돕니다.

## 앞단 프록시와 Cloudflare

구성은 `Cloudflare → 앞단 프록시(NPM 등) → 앱(8086)` 입니다.

### Cloudflare 를 거친 접속만 받기

앱은 방문자 IP 와 국가를 Cloudflare 헤더(`CF-Connecting-IP`, `CF-IPCountry`)로 판단합니다.
이 값은 서버 추가의 한국 확인, 시도 횟수 제한, 관리자 로그인 제한, 방문자 수에 쓰입니다.

- 앞단 프록시는 Cloudflare IP 에서 온 접속만 받도록 막습니다.
- 앱의 `8086` 포트는 앞단 프록시만 닿도록 방화벽으로 막습니다. 밖에서 직접 들어오면 헤더를 꾸며 보낼 수 있습니다.
- 앱은 Cloudflare IP 목록을 코드(`ClientIp.CLOUDFLARE_RANGES`)에 들고 있습니다. Cloudflare 가 IP 대역을 바꾸면 이 목록도 손으로 고쳐야 합니다.
- 앞단 프록시가 `X-Forwarded-For`, `X-Forwarded-Proto` 를 넘겨줘야 합니다. 앱은 사설망·루프백에서 온 프록시 헤더를 믿습니다.

### 요청 크기 3MB 이상

배너 올리기는 요청 하나가 최대 3MB 입니다 (이미지 자체는 1MB 까지).
앞단 프록시의 요청 크기 제한이 이보다 작으면 늘려 주세요. 작으면 업로드가 프록시에서 막힙니다.

### CSP 와 Cloudflare 스크립트

앱은 Content-Security-Policy 로 외부 스크립트를 막습니다. 허용된 외부 주소는 Turnstile(`challenges.cloudflare.com`) 하나뿐입니다.

- Cloudflare 의 Rocket Loader, Web Analytics 처럼 페이지에 스크립트를 끼워 넣는 기능은 끕니다.
- 꼭 켜야 한다면 `SecurityConfig` 의 정책에 해당 주소를 더한 뒤 배포합니다.

## 자주 생기는 문제

| 증상 | 원인과 해결 |
|---|---|
| `docker compose` 가 바로 멈춤 | `.env` 에 `DB_PASSWORD` 나 `DB_ROOT_PASSWORD` 가 없습니다. |
| 앱 컨테이너가 계속 다시 시작됨 | `docker compose logs app` 확인. `MCSI_ALERT_KEY` 형식 오류, DB 연결 실패, 마이그레이션 실패가 흔한 원인입니다. |
| 앱이 메모리 부족으로 꺼짐 | 메모리가 모자라면 앱이 바로 종료되고 다시 시작합니다. `compose.yaml` 의 `mem_limit` 을 늘립니다. 자바 힙은 그 75%입니다. |
| `/add` 에 "준비되지 않았습니다" | `TURNSTILE_SITE_KEY`, `TURNSTILE_SECRET_KEY`, `KISA_API_KEY` 셋이 모두 있어야 합니다. 넣은 뒤 `docker compose up -d` 로 다시 띄웁니다. |
| 한국인데도 서버 추가가 거절됨 | `CF-IPCountry` 헤더가 앱까지 오지 않은 것입니다. Cloudflare 를 거치는지, 프록시가 헤더를 넘기는지, Cloudflare IP 목록이 최신인지 확인합니다. |
| 서버 추가에서 "국가를 확인하지 못했습니다" | KISA 조회가 실패했습니다. KISA 키와 KISA 서비스 상태를 확인합니다. |
| 이름이나 주소가 "이미 있다"고 나옴 | 숨김 처리된 서버도 이름·주소를 차지합니다. 관리자 화면에서 완전 삭제해야 다시 쓸 수 있습니다. |
| 관리자 로그인이 안 됨 | `ADMIN_PASSWORD` 가 12자 이상인지 확인합니다. 같은 IP 에서 10분에 5번 넘게 로그인을 시도하면 (맞든 틀리든 모두 셉니다) 429 가 나옵니다 (10분 기다리거나 재시작하면 풀림). |
| 로그인 화면이 "준비 중" | `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` 를 넣습니다. Google 콘솔의 콜백 주소도 확인합니다. |
| 재시작 뒤 모두 로그아웃됨 | 세션을 메모리에만 두기 때문입니다. 정상입니다. |
| 디스코드 알림이 "멈춤" | 이유가 `GONE` 이면 웹후크가 지워진 것이고, `KEY` 면 `MCSI_ALERT_KEY` 가 바뀐 것입니다. 주인이 주소를 다시 저장하면 다시 켜집니다. |
| 배너 업로드가 실패함 | 앞단 프록시의 요청 크기 제한을 3MB 이상으로 늘립니다. PNG·JPEG·GIF 만 됩니다. |
| 화면 스크립트·그래프가 안 나옴 | Cloudflare 의 Rocket Loader 같은 기능이 CSP 에 막혔을 수 있습니다. 끄거나 CSP 를 고칩니다. |
| 새 마인크래프트 버전이 "프로토콜 N" 으로 보임 | `web/ProtocolVersions` 에 새 프로토콜 번호와 버전 이름을 한 줄 더합니다. |
| 화면에 "수집 지연" | 마지막 수집이 3분 넘게 지났습니다. 앱 로그와 DB 상태를 확인합니다. 로그에 `our own internet looks down` 이 있으면 앱이 도는 곳의 인터넷이나 DNS 문제이고, 다시 되면 수집도 저절로 이어집니다. 그 전부터 `internet check failed` 가 계속 나왔다면 확인용 주소나 방화벽 문제일 수 있습니다. |
| 홍보 배너의 한글이 깨짐 | 이미지 안에 나눔고딕코딩 글꼴이 깔려야 합니다. `app/Dockerfile` 을 바꾸지 않았는지 확인하고 다시 빌드합니다. |
