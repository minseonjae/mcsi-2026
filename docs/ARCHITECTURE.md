# MCSI 개발자 안내서

코드를 이어받는 사람을 위한 문서입니다. 실행 방법과 설정 값은 `README.md` 를 먼저 보세요.
이 문서는 코드가 어떻게 짜여 있는지, 고칠 때 무엇을 지켜야 하는지를 설명합니다.

경로는 따로 적지 않으면 `app/src/main/` 아래 기준입니다. 자바 패키지는 `info.mcserver` 아래입니다 (Flyway 자바 마이그레이션의 `db.migration` 패키지만 예외).

---

## 1. 전체 구조

앱 하나가 웹 화면과 수집기를 함께 맡습니다. 수집기는 1분마다 모든 서버에 접속해 상태를 DB에 쓰고, 웹은 그 결과를 메모리 캐시(`SiteCache`)에 올려 보여 줍니다.

### 패키지와 역할

| 패키지 | 하는 일 | 주요 클래스 |
|---|---|---|
| (최상위) | 앱 시작, 설정, 공용 빈 | `McsiApplication`, `McsiProperties`, `AppConfig` |
| `collector` | 1분마다 수집, DB 저장, 오래된 기록 정리 | `CollectorScheduler`, `CollectorService`, `StatsWriter` |
| `ping` | 마인크래프트 서버 핑 (SRV, 신형·구형 프로토콜) | `MinecraftPinger`, `JndiSrvResolver`, `ChatText`, `PingResult` |
| `net` | 사설·내부망 주소 차단 (SSRF 방어), 우리 쪽 인터넷 확인 | `AddressPolicy`, `InternetCheck` |
| `server` | 수집 대상 조회 | `ServerRepository` |
| `web` | 공개 화면, 캐시, 통계 계산, 배너 그림 | `PageController`, `SiteCache`, `SiteQueries`, `ServerStats`, `ReportCard`, `ServerTrends`, `MotdHtml`, `PromoBanner` |
| `web.visitor` | 방문자 수 세기 | `VisitorInterceptor`, `VisitorCounter` |
| `add` | 서버 추가 (`/add`) | `AddController`, `AddServerService`, `AttemptLimiter`, `CloudflareTurnstile`, `KisaCountryLookup` |
| `member` | 구글 로그인, 회원 | `LoginProviders`, `MemberService`, `MemberController` |
| `owner` | 서버 주인 인증, 서버 관리(성적표, 소개글·링크·배너) | `OwnerService`, `OwnerController`, `BannerImage`, `BannerController` |
| `alert` | 디스코드 장애 알림 | `AlertService`, `AlertController`, `AlertCrypto`, `DiscordClient`, `DiscordWebhook` |
| `admin` | 관리자 화면, 보안 설정 전체 | `AdminController`, `SecurityConfig`, `AdminLoginLimitFilter` |
| `support` | 시간 변환 도우미 | `DbTime` |
| `db.migration` (최상위 패키지, `info.mcserver` 밖) | 자바로 쓴 Flyway 마이그레이션 (V6) | `V6__nfc_names_and_indexes` |

화면 템플릿은 `resources/templates/`, CSS·JS 는 `resources/static/`, DB 스키마는 `resources/db/migration/` 에 있습니다.

### 요청 흐름 (공개 화면)

```
브라우저 → Cloudflare → 앞단 프록시(NPM) → 앱(8080)
   → TrailingSlashFilter      끝의 / 를 지우고 301
   → Spring Security          CSP 등 보안 헤더, 로그인 검사, CSRF
   → VisitorInterceptor       공개 화면 GET 이면 방문자 기록 (메모리만)
   → PageController 등        SiteCache.get() 의 스냅숏으로 모델 구성
   → Thymeleaf 템플릿         fragments/layout.html 로 감싸서 출력
```

- 목록·순위·대시보드는 DB를 직접 읽지 않고 `SiteCache` 의 스냅숏만 씁니다.
- 서버 상세 화면의 추가 통계는 그 서버에 처음 요청이 왔을 때 계산해 그 회차 동안 캐시합니다 (4장 SiteCache).
- `LayoutModel` 이 모든 화면에 회원 정보, 메뉴 위치, 수집 지연 표시, canonical 주소를 넣습니다.

### 수집 흐름

```
CollectorScheduler.collect()           1분마다 (시작 10초 뒤 첫 회)
  └ CollectorService.collectOnce()
      1. 대상 조회: 지워지지 않은 서버 전부 (밴 서버도 포함)
      2. pingAll: 서버마다 가상 스레드, 동시에 최대 64개
         InternetCheck.works(): 같은 때에 우리 쪽 인터넷도 확인. 끊긴 것으로 보이면 저장하지 않고 끝
      3. StatsWriter.save(): 한 트랜잭션으로 저장
      4. 커밋 뒤 RoundSummary 이벤트 발행
           ├ SiteCache.onRound()      캐시 새로 만들기
           └ AlertService.roundSaved() 디스코드 알림 (별도 스레드)
```

- 앞 회차가 아직 끝나지 않았으면 이번 회차는 건너뜁니다 (경고 로그).
- 회차 안에서 예외가 나도 로그만 남기고 다음 회차는 그대로 돕니다.

#### 우리 쪽 인터넷이 끊겼을 때 (`net/InternetCheck`)

우리 쪽이 끊기면 모든 서버가 응답하지 않는 것으로 보입니다. 그대로 저장하면 멀쩡한 서버에 장애 기록이 남고 주인에게 알림이 갑니다. 그래서 수집할 때마다 잘 알려진 사이트 세 곳(`mcsi.collector.internet-check`)에도 접속만 해 봅니다.

- 이름 찾기와 접속이 합쳐서 3초(`mcsi.collector.timeout`) 안에 끝난 곳이 절반을 넘으면 정상입니다. 이름으로 접속하므로 DNS 가 안 되는 것도 끊긴 것으로 봅니다.
- **인터넷 확인이 실패했고, 온라인 서버도 평소의 절반 이하일 때만** 그 회차를 저장하지 않습니다. 평소는 최근 저장한 10회차 중 가장 많았던 온라인 서버 수입니다. 그 10회차에 온라인 서버가 하나도 없었으면 견줄 것이 없으므로 저장합니다.
- 인터넷 확인은 실패했는데 온라인 서버가 평소의 절반보다 많으면 저장하고 경고 로그를 남깁니다. 확인용 사이트 쪽만 안 되는 것으로 봅니다.
- 인터넷 확인이 성공하면 서버가 모두 실패해도 그대로 저장합니다. 같은 업체를 쓰는 서버들이 함께 멈추는 일이 있기 때문입니다.
- 저장하지 않은 회차는 기록이 빈 구간이 됩니다. 장애와 가동률에 들어가지 않고 알림도 가지 않습니다. 다만 빈 구간의 바로 앞과 뒤에 모두 오프라인이던 서버는 그 사이도 꺼져 있던 것으로 봅니다.
- 그래프는 한 칸(24시간 그래프는 5분)이 통째로 비어야 끊겨 보입니다. 화면은 마지막 상태를 그대로 보여 주다가 3분이 지나면 "수집 지연"을 함께 보여 줍니다.

#### 핑 한 번 (`MinecraftPinger.ping`)

1. 포트가 25565 이고 주소가 도메인이면 `_minecraft._tcp.<host>` SRV 를 찾습니다. 첫 번째 레코드를 그대로 씁니다 (게임 클라이언트와 같은 방식).
2. 주소를 IP로 바꾼 뒤 `AddressPolicy` 로 다시 검사하고, 검사한 그 IP로 바로 접속합니다. DNS 를 두 번 풀지 않으므로 DNS rebinding 틈이 없습니다.
3. 1.7 이후 방식(Server List Ping)으로 상태 JSON 을 받고, Ping/Pong 으로 응답 시간을 잽니다.
4. 접속은 됐는데 신형 방식이 실패하면 새로 접속해 구형 방식(`0xFE 0x01`)을 한 번 더 시도합니다. 접속 자체가 실패했거나 시간이 넘으면 바로 오프라인입니다.
5. 접속자 수가 말이 안 되면 오프라인으로 처리합니다: 0 미만, 1,000,000 초과, 또는 최대 인원의 10배 초과. 인원을 숨긴 서버(null)는 통과입니다.

시간 제한은 다음과 같습니다.

| 제한 | 값 | 위치 |
|---|---|---|
| 접속·읽기 한 번 | 3초 (`mcsi.collector.timeout`) | 소켓 |
| 시도 한 번 전체 (신형 또는 구형) | 6초 (timeout × 2) | `DeadlineInputStream` |
| 서버 하나 최대 | 15초 (timeout × 5) | `CollectorService` |

---

## 2. 데이터 모델

### 시간 규칙

- DB의 `DATETIME` 열은 모두 **UTC** 입니다. `support/DbTime.toDb()` / `fromDb()` 가 UTC로 명시해서 바꿉니다. 드라이버나 DB 서버의 시간대 설정에 기대지 않습니다.
- `DATE` 열(`daily_stats.stat_date`, `visitor_daily.visit_date`)은 **한국 날짜(Asia/Seoul)** 입니다.
- `hourly_stats.hour_at` 은 UTC 기준 정시입니다. 한국은 UTC와 정확히 몇 시간 차이이므로 UTC 시간 단위를 한국 날짜로 묶어도 어긋나지 않습니다.
- 앱의 `Clock` 빈은 `Clock.systemUTC()` 입니다. 화면에 보일 때만 `mcsi.zone`(Asia/Seoul)으로 바꿉니다.
- `compose.yaml` 의 MariaDB 는 `TZ: UTC`, utf8mb4 / utf8mb4_unicode_ci 로 돌아갑니다.

### 테이블

| 테이블 | 내용 | 보관 기간 |
|---|---|---|
| `servers` | 등록된 서버. 이름, 주소, 밴 여부, 숨김(`deleted_at`). `premium_until` 은 유료 구분을 없애며 남겨 둔 열로, 코드에서 쓰지 않음 | 영구. 관리자 "완전 삭제"로만 지움 |
| `server_status` | 서버별 최신 상태 (매 회차 덮어씀). 역대 최고(`peak_players`, `peak_at`) 포함 | 서버당 한 줄 |
| `snapshots` | 서버별 1분 기록. 그래프와 장애 판정에 씀 | 30일 |
| `daily_stats` | 서버별 하루 요약 (최고 인원, 확인 횟수, 온라인 횟수) | 영구 |
| `hourly_stats` | 서버별 1시간 요약 (인원 합·최대, 핑 합). 장기 그래프에 씀 | 400일 |
| `server_history` | 서버가 보여 준 버전·MOTD 값 목록 | 마지막으로 본 지 400일, 그리고 서버·종류마다 최대 100개 |
| `global_snapshots` | 회차별 전체 접속자 수와 온라인 서버 수 | 영구 (정리 작업 없음) |
| `notices` | 공지 | 관리자가 지울 때까지 |
| `visitor_daily` | 하루 방문자 수 (숫자만, IP 없음) | 영구 |
| `users`, `user_logins` | 회원과 로그인 수단 (구글 `sub` 만) | 회원 탈퇴 때까지 |
| `server_owners` | 서버 주인 (서버당 한 명) | 주인 해제·교체 때까지 |
| `owner_codes` | 주인 인증 코드 (회원·서버마다 하나) | 24시간, 1시간마다 정리 |
| `server_profiles` | 소개글 | 주인 행과 함께 사라짐 |
| `server_links` | 링크 (서버당 최대 3개) | 주인 행과 함께 사라짐 |
| `server_banners` | 배너 이미지 (PNG를 DB에 저장) | 주인 행과 함께 사라짐 |
| `server_alerts` | 디스코드 웹후크 (암호화) 와 알림 상태 | 주인 행과 함께 사라짐 |

알아 둘 점:

- `servers.name` 과 `(host, port)` 는 유니크 키입니다. **숨긴 서버도 키에 남아 있으므로**, 이름과 주소는 완전 삭제해야 다시 쓸 수 있습니다.
- `server_status` 는 오프라인일 때 `online`, `players`, `ping_ms`, `srv_used`, `last_checked_at` 만 바꿉니다. 버전·MOTD·아이콘은 마지막 값을 남겨 둡니다.
- `hourly_stats.players_sum` 은 온라인일 때만 더합니다. 평균은 `players_sum / online_checks` 입니다.
- `server_history` 는 값의 SHA-256 을 키로 씁니다.
- 서버를 완전 삭제하면 외래 키 CASCADE 로 그 서버의 기록, 주인, 소개글, 링크, 배너, 알림, 인증 코드가 모두 지워집니다.

### 마이그레이션 (Flyway)

| 버전 | 내용 |
|---|---|
| V1 | 기본 테이블 (`servers`, `server_status`, `snapshots`, `daily_stats`, `global_snapshots`, `notices`) |
| V2 | 역대 최고 열 추가, `global_snapshots` 인덱스 |
| V3 | `visitor_daily` |
| V4 | `hourly_stats`, `server_history`, `servers.premium_until` |
| V5 | `users`, `user_logins` |
| V6 | (자바) 서버 이름·닉네임을 NFC 로 정리, 인덱스 추가 |
| V7 | 구글 회원 닉네임을 "Google 회원"으로 통일 |
| V8 | 옛 네이버 로그인 삭제 |
| V9 | 말이 안 되는 접속자 수(음수, 100만 초과) 기록을 한 번 정리하고, 밴 서버 몫을 전체 합계(`global_snapshots`)에서 뺌 |
| V10 | `server_owners`, `owner_codes`, `server_profiles`, `server_links`, `server_banners` |
| V11 | `server_alerts` |

SQL 은 `resources/db/migration/`, V6 만 `java/db/migration/` 에 있습니다.

---

## 3. 수집과 집계

### 한 회차에 쓰는 것 (`StatsWriter.save`, 한 트랜잭션)

수집 중에 숨김 처리된 서버는 저장할 때 다시 확인해서 건너뜁니다. 오프라인이거나 인원을 숨긴 서버의 인원은 0으로 셉니다.

| 단계 | 테이블 | 내용 |
|---|---|---|
| upsertStatus | `server_status` | 최신 상태, 역대 최고 갱신 |
| insertSnapshot | `snapshots` | 1분 기록 한 줄 |
| upsertDaily | `daily_stats` | (서버, 한국 날짜) 확인 수 +1, 최고 인원 갱신 |
| upsertHourly | `hourly_stats` | (서버, UTC 정시) 합계·최대 갱신 |
| upsertHistory | `server_history` | 온라인일 때만. 새 값이면 100개 넘는 오래된 값을 지움 |
| 마지막 | `global_snapshots` | 전체 접속자 수와 온라인 서버 수 한 줄 |

- 전체 합계에는 **온라인이면서 밴되지 않은** 서버만 들어갑니다.
- 최고 인원 갱신 SQL 은 `peak_at = IF(...)` 를 `peak_players = GREATEST(...)` 보다 **먼저** 씁니다. MariaDB 는 왼쪽부터 대입하므로 순서를 바꾸면 시각이 틀어집니다.

### 정기 작업 (`@Scheduled`)

| 작업 | 주기 | 하는 일 |
|---|---|---|
| `CollectorScheduler.collect` | 1분 (fixedRate, 시작 10초 뒤) | 수집 회차 |
| `CollectorScheduler.purgeOldSnapshots` | 매일 04:30 (한국 시간) | `snapshots` 30일, `hourly_stats`·`server_history` 400일 넘은 것 삭제. 10,000줄씩 나눠 지움 |
| `OwnerService.cleanupCodes` | 1시간 (시작 5분 뒤) | 만료된 인증 코드 삭제 |
| `VisitorCounter.flush` | 1분 (시작 1분 뒤) | 메모리의 방문자 수를 `visitor_daily` 에 저장 |
| `AttemptLimiter.cleanup` | 5분 | 만료된 시도 기록 정리 (제한기 4개 각각) |

- `CollectorScheduler` 의 두 작업(수집, 기록 정리)만 `mcsi.collector.enabled` 가 true 일 때 돕니다. 테스트에서는 false 입니다. 나머지 정기 작업(인증 코드 정리, 방문자 저장, 시도 기록 정리)은 이 설정과 상관없이 늘 돕니다.
- 이벤트로 도는 일: `SiteCache.onStart` (앱 준비 완료), `SiteCache.onRound` 와 `AlertService.roundSaved` (매 회차).

### 밴, 숨김, 완전 삭제

| 동작 | 결과 |
|---|---|
| 밴 | 수집과 기록은 계속합니다. 순위와 전체 합계에서 빠지고 점유율은 0 입니다. 밴·해제 때 최근 30일 `global_snapshots` 를 남은 `snapshots` 로 보정합니다. 그보다 오래된 합계는 고치지 않습니다. |
| 숨김 (`deleted_at`) | 수집과 모든 화면에서 빠집니다. 복구할 수 있습니다. 별도의 "숨김" 열은 없습니다. |
| 완전 삭제 | 숨긴 서버만, 확인 체크를 해야 됩니다. CASCADE 로 관련 기록이 모두 지워지고 이름·주소를 다시 쓸 수 있습니다. |

---

## 4. 화면과 캐시

### 주소 목록

| 주소 | 처리 | 화면 |
|---|---|---|
| `GET /` | `PageController.home` | 대시보드 (타일 4개, 24시간 그래프, 버전 분포, 상위 5개, 공지) |
| `GET /server/{name}` | `PageController.server` | 서버 상세. 없는 이름은 404, NFC 가 아닌 이름은 NFC 주소로 301 |
| `GET /rank` | `PageController.rankIndex` | `/rank/players` 로 302 |
| `GET /rank/players?page=N` | `rankPlayers` | 현재 접속자 순위 |
| `GET /rank/peak/{all\|today\|yesterday}?page=N` | `rankPeak` | 최고 접속자 순위. 그 밖의 값은 404 |
| `GET /search?q=` | `PageController.search` | 이름·주소 검색 (최대 64자, 페이지 없음) |
| `GET /terms`, `/privacy` | `InfoController` | 안내 화면 |
| `GET /sitemap.xml` | `SitemapController` | 사이트맵 |
| `GET /icon/{id}.png` | `IconController` | 서버 아이콘 |
| `GET /banner/{name}.png?style=` | `PromoBannerController` | 468×60 홍보 배너 |
| `GET /banner-image/{id}.png` | `owner/BannerController` | 주인이 올린 배너 |
| `GET·POST /add` | `add/AddController` | 서버 추가 |
| `/login`, `/me`, `/me/delete` | `member/MemberController` | 로그인, 내 정보, 탈퇴 |
| `/me/servers/{id}/**` | `owner/OwnerController`, `alert/AlertController` | 주인 인증, 서버 관리(성적표, 소개, 배너, 알림) |
| `/admin/**` | `admin/AdminController` | 관리자 |
| `/actuator/health` (`/liveness`, `/readiness`) | Spring Actuator | 상태 확인 (공개) |

- 옛 사이트 주소(`/Server?name=`, `/Server/Top/...`, `/Search`, `/Chart`, `/Add`, `/TermsAndConditions`, `/PrivacyAgreement`)는 `LegacyRedirectController` 가 새 주소로 301 보냅니다.
- 순위는 한 페이지에 10개입니다 (`PageController.Paging`).

### 캐시 헤더

| 대상 | Cache-Control |
|---|---|
| 공개 HTML | 앱이 넣지 않음. 단 세션이 있는 요청은 `no-cache, no-store, max-age=0, must-revalidate` (Spring Security 기본값) |
| `/css`, `/js`, `/vendor`, `/fonts` 등 정적 파일 | 365일, 내용 해시가 붙은 주소 |
| `/sitemap.xml`, `/icon/*.png`, `/banner-image/*.png` | 1시간 |
| `/banner/*.png` | 60초. 그리기가 밀리면 503 + `Retry-After: 5` |
| `/me/servers/**`, `/admin/**` | no-store |

### SiteCache

`web/SiteCache` 는 화면에 쓰는 데이터를 메모리에 들고 있습니다.

- **스냅숏**: 서버 목록, 이름별 찾기(NFC + 소문자), 대시보드 데이터, 순위 4종을 한 덩어리로 들고 있습니다 (`volatile Snapshot`).
- **새로 만드는 때**: 앱 시작 직후와 매 수집 회차 뒤(`RoundSummary`). 관리자 동작과 서버 추가 뒤에도 `refresh()` 를 부릅니다. 시작 때 실패하면 첫 요청에서 다시 만듭니다.
- **순위 규칙**: 밴 서버 제외, 현재 접속자 순위는 온라인 서버만. 값이 같으면 먼저 기록한 서버, 그다음 이름 순입니다. 공동 순위는 없습니다.
- **서버별 추가 데이터**: 24시간 그래프, 장기 기록, 상세 통계, 성적표는 그 서버에 첫 요청이 올 때 계산해 회차 동안 재사용합니다. 새 스냅숏이 만들어지면 모두 비웁니다.
- **회차 맞추기**: 요청이 읽은 스냅숏과 캐시 값의 스냅숏이 다르면 그 요청에서만 새로 계산합니다. 옛 회차 값이 새 회차 자리에 들어가지 않습니다.
- **장애 목록**: 회차를 넘어 유지하며, 1시간마다 30일 전체를 다시 읽고 그 사이에는 마지막 온라인 이후만 다시 읽습니다.

### 그래프 (`static/js/charts.js`)

- 템플릿은 `<canvas data-chart='JSON' data-chart-type="...">` 로 데이터를 넘기고, JS 가 그립니다. 종류는 `line`, `series`, `ping`, `bars`, `rank` 입니다.
- 값이 `null` 이면 선을 끊습니다 (오프라인, 기록 없음). 서버 쪽에서 빈 구간을 늘 `null` 로 채웁니다.
- 색은 `site.css` 의 `:root` CSS 변수에서 읽습니다. 색은 `:root` 에서만 정의합니다.

### 기타

- `web/ProtocolVersions`: 프로토콜 번호를 버전 이름으로 바꿉니다. **새 마인크래프트 버전이 나오면 여기에 줄을 더해야 합니다.**
- `web/MotdHtml`: MOTD 의 `§` 코드를 HTML 로 바꿉니다. 게임처럼 두 줄까지 자르고, 글자는 모두 이스케이프합니다.
- `web/PromoBanner`: 자바 2D로 PNG 를 그립니다. 한글 글꼴이 필요해서 `app/Dockerfile` 에서 `fonts-nanum-coding` 을 설치합니다.
- 방문자 수는 관리자 화면에서만 보입니다. IP는 저장하지 않고, 하루마다 바뀌는 무작위 키로 HMAC 한 값만 메모리에 둡니다. 봇 User-Agent 와 HEAD 요청은 세지 않습니다. 앱을 다시 시작하면 그날 이미 센 방문자가 다시 셀 수 있습니다.

---

## 5. 누가 무엇을 보나

유료 구분은 없습니다. 모든 서버가 같은 기록을 보여 주고, 서버를 관리하는 기능만 인증한 주인에게 엽니다.

| 항목 | 기간·범위 | 누가 |
|---|---|---|
| 장기 그래프, 구간 가동률 | 7일, 30일, 1년 | 모두 |
| 하루 최고·가동률 | 7일, 30일, 1년 | 모두 |
| 버전·MOTD 기록 (종류마다 최근 10개까지 표시) | 365일 | 모두 |
| 요일별 최고, 시간대 히트맵 | 28일 | 모두 |
| 장애 목록 (최근 10건까지 표시, 더 있으면 전체 건수를 적음) | 30일 | 모두 |
| 홍보 배너 스타일 | 기본, dark, light, accent | 모두 |
| 소개글, 링크, 소개 배너 이미지 | - | 주인이 올리고 모두가 봄 |
| 디스코드 장애 알림 | - | 주인만 |
| 성적표 (주간·월간 비교) | 지난달 1일부터 | 주인만 |
| 순위 추이, 업데이트 효과 | 1년 | 숨김 |

- 관련 상수는 `SiteCache` 의 `RECORD_DAYS = 365`, `HEAT_DAYS = 28`, `OUTAGE_SCAN_DAYS = 30` 등입니다.
- **성적표**(`ReportCard`)는 접속자가 줄어든 것까지 그대로 나오므로 공개 화면에 두지 않습니다. `/me/servers/{id}` 에서만 보이고, 주인인지는 `OwnerController` 가 확인합니다.
- **순위 추이·업데이트 효과**(`ServerTrends`)는 온라인 서버가 적어 보여 줄 내용이 없어서 숨겨 두었습니다. `application.yml` 의 `mcsi.show-trends` 를 `true` 로 바꾸면 모든 서버 화면에 나옵니다. 숨긴 동안에는 계산하지 않습니다.
- `servers.premium_until` 열은 남아 있지만 읽지도 쓰지도 않습니다.

---

## 6. 회원, 서버 주인, 알림, 배너

### 구글 로그인 (`member`)

- `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` 가 둘 다 있을 때만 켜집니다. scope 는 `openid` 하나입니다.
- 저장하는 것은 ID 토큰의 `sub` 뿐입니다. 이름·이메일·사진은 저장하지 않고, 닉네임은 늘 "Google 회원"입니다. OAuth 토큰도 버립니다.
- 회원 세션은 7일, 관리자·비회원 세션은 30분입니다. 세션은 메모리에만 있어 앱을 다시 시작하면 모두 로그아웃됩니다.
- 로그인 콜백 주소는 Spring 기본값 `/login/oauth2/code/google` 입니다. 구글 콘솔의 리디렉션 URI 와 맞아야 합니다.
- 탈퇴(`POST /me/delete`)하면 `users` 행이 지워지고 CASCADE 로 로그인 수단, 주인 정보, 인증 코드가 함께 지워집니다.

### 서버 추가 (`add`)

`AddServerService.add` 는 다음 순서로 검사합니다.

1. 키 세 개(Turnstile 두 개, KISA)가 모두 있는지
2. IP당 시도 횟수 (10분에 5번, IPv6 는 /64 단위)
3. 한국 방문자인지 (`CF-IPCountry=KR`, `mcsi.add.require-korean-visitor` 가 true 일 때만. 기본 true)
4. 약관 동의
5. Turnstile 확인
6. 이름: NFC 정리 뒤 `^[0-9A-Za-z가-힣_-]{1,16}$`
7. 주소: 소문자, IPv6 불가, 포트 1~65535, 도메인은 IDN 변환
8. 이름·주소 중복 (숨긴 서버도 막음)
9. SRV 따라가기 (수집기와 같은 규칙)
10. DNS 로 모든 IP 찾기 (5초)
11. 모든 IP가 공인 주소인지, 8개 이하인지, KISA 조회로 모두 한국인지
12. 다른 이름으로 이미 등록된 같은 서버인지 (숨기지 않은 서버의 실제 접속 IP·포트 비교)
13. 실제로 핑해서 온라인인지
14. 저장. 주소는 사용자가 넣은 그대로(SRV 전) 저장합니다.

### 서버 주인 인증 (`owner`)

1. 회원이 `/me/servers/{id}/verify` 를 열면 `mcsi-` + 6글자 코드가 만들어집니다 (24시간 유효).
2. 서버 MOTD 에 코드를 넣고 인증을 누르면, 앱이 서버에 직접 핑해서 MOTD 에 코드가 있는지 봅니다. `§` 코드와 대소문자는 무시합니다.
3. 성공하면 주인이 됩니다. 회원당 1시간에 10번까지 시도할 수 있습니다.

- 서버마다 주인은 한 명입니다. **다른 회원이 인증에 성공하면 이전 주인의 소개글, 링크, 배너, 알림이 모두 지워집니다** (CASCADE).
- 같은 일이 일어나는 경우: 주인 스스로 해제, 관리자가 주인 해제, 주인 회원 탈퇴, 서버 완전 삭제.
- 소개글은 1000자, 링크는 3개까지이고 `https://` 만 받습니다.

### 배너 이미지

- 인증한 주인만 올릴 수 있습니다. 파일은 1MB 까지, png·jpeg·gif(첫 프레임)만 됩니다.
- 960×240 안으로 줄이고 늘 PNG 로 다시 저장합니다. 메타데이터는 빠집니다.
- 이미지는 **DB의 `server_banners.png` 에 저장**됩니다. DB 백업에 함께 들어갑니다.

### 디스코드 장애 알림 (`alert`)

- 인증한 주인만 쓸 수 있습니다. 숨긴 서버로는 보내지 않습니다.
- 웹후크 주소는 `discord.com` / `discordapp.com` 의 웹후크 형식만 받고, 늘 `https://discord.com/api/webhooks/...` 로 다시 만듭니다. 다른 곳으로는 요청하지 않습니다.
- 주소는 `MCSI_ALERT_KEY` 로 AES-256-GCM 암호화해 저장합니다. 화면에는 끝 4글자만 보입니다.

| 키 상태 | 결과 |
|---|---|
| 비어 있음 | 알림 기능이 꺼지고 "준비 중"으로 보임 |
| 형식이 틀림 (32바이트 base64 아님) | 앱이 시작하지 않음 |
| 바뀜 | 저장된 주소를 못 읽음. 알림이 `KEY` 이유로 멈추고 주인이 주소를 다시 넣어야 함 |

- 판정: 최근 2번 연속 오프라인이면 "꺼짐" 알림, 다시 온라인이면 "켜짐" 알림을 한 번씩 보냅니다.
- DB 를 먼저 바꾸고 보냅니다. 그래서 보내기에 실패해도 다시 보내지 않고, 재시작해도 겹쳐 보내지 않습니다.
- 디스코드가 404·401 을 주면 `GONE` 으로 멈춥니다. 429 는 `Retry-After` 가 5초 이하일 때만 한 번 다시 보냅니다.
- 알림은 별도 스레드(`alerts`)에서 돌아서 수집을 막지 않습니다.

---

## 7. 보안

### CSP (Content-Security-Policy)

`admin/SecurityConfig.CONTENT_SECURITY_POLICY` 에 있습니다.

```
default-src 'self'; script-src 'self' https://challenges.cloudflare.com;
frame-src https://challenges.cloudflare.com; style-src 'self' 'unsafe-inline';
img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none';
base-uri 'self'; form-action 'self'; frame-ancestors 'none'
```

화면을 고칠 때 지킬 것:

- **인라인 스크립트와 `onclick` 같은 속성은 막혀 있습니다.** JS 는 모두 `/js/*.js` 에 두고 `data-*` 속성으로 연결합니다 (`data-copy`, `data-href`, `data-range`, `data-range-panel`, `data-bs-dismiss`, `data-max-bytes`).
- 외부 CDN 은 쓸 수 없습니다 (Turnstile 만 예외). 글꼴, Bootstrap, Chart.js 는 `static/` 에 직접 두었습니다.
- Cloudflare Web Analytics 나 Rocket Loader 를 켜려면 이 정책에 주소를 더해야 합니다.

### 프록시 헤더 믿기

- `server.forward-headers-strategy: native` 이므로 Tomcat 이 앞단 프록시가 넣은 `X-Forwarded-*` 를 반영합니다. Spring Boot 기본값으로 사설·루프백 주소에서 온 프록시를 믿습니다.
- `web/ClientIp` 는 `CF-Connecting-IP`, `CF-IPCountry` 를 **요청이 Cloudflare 주소나 루프백에서 왔을 때만** 믿습니다. Cloudflare 주소 목록은 `ClientIp.CLOUDFLARE_RANGES` 에 직접 적혀 있으므로, Cloudflare 가 범위를 바꾸면 고쳐야 합니다.
- 그래서 운영에서는 앱 포트(`8086`)를 앞단 프록시만 닿게 막고, Cloudflare 를 거친 접속만 받아야 합니다.
- 이 값을 쓰는 곳: 서버 추가(국가 확인, IP당 제한), 관리자 로그인 제한과 로그, 방문자 수.

### 사설 주소 차단 (`net/AddressPolicy`)

서버 추가 때 한 번, 수집 때 접속할 때마다 한 번 검사합니다.

- IPv4: 0/8, 10/8, 100.64/10, 127/8, 169.254/16, 172.16/12, 192.0.0/24, 192.0.2/24, 192.168/16, 198.18/15, 198.51.100/24, 203.0.113/24, 224/4, 240/4
- IPv6: 링크·사이트 로컬, 멀티캐스트, fc00::/7, 2001:db8::/32, 64:ff9b:1::/48, ::/80 으로 시작하는 주소. 6to4·NAT64·SIIT 는 안에 든 IPv4 로 판단합니다.
- 루프백은 `mcsi.security.allow-loopback=true` 일 때만 허용합니다 (테스트용).

### 횟수 제한

모두 메모리에만 있어 앱을 다시 시작하면 초기화됩니다.

| 대상 | 제한 | 기준 |
|---|---|---|
| 서버 추가 (`POST /add`) | 10분에 5번 | IP (IPv6 는 /64) |
| 관리자 로그인 (`POST /admin/login`) | 10분에 5번, 넘으면 429 | IP |
| 주인 인증 | 1시간에 10번 | 회원 |
| 알림 테스트 | 10분에 5번 | 회원 |

### 그 밖

- 관리자 계정은 `ADMIN_USERNAME` / `ADMIN_PASSWORD` 하나입니다. 비밀번호가 12자 미만이면 관리자 로그인이 되지 않습니다.
- CSRF 는 Spring Security 기본값(켜짐)입니다. Thymeleaf 가 폼에 토큰을 넣습니다.
- Actuator 는 `health` 만 열려 있습니다.

---

## 8. 테스트

### 실행

```bash
cd app
./gradlew test
```

- 통합 테스트는 Testcontainers 로 MariaDB 12.3 을 띄우므로 **Docker 가 켜져 있어야** 합니다.
- Gradle 을 띄울 JDK(17 이상)가 하나 있으면, JDK 25 는 Gradle 이 알아서 내려받습니다 (인터넷 필요).
- GitHub Actions(`.github/workflows/ci.yml`)가 push 와 pull request 마다 같은 테스트를 돌립니다. 실패하면 테스트 보고서를 올려 둡니다.

### 구성

`app/src/test/` 아래, 패키지는 본 코드와 같습니다.

- **통합 테스트** (Spring + Testcontainers): `McsiApplicationTests`, `CollectorIntegrationTest`, `WebIntegrationTest`, `TrendsIntegrationTest`, `PromoIntegrationTest`, `AddAndAdminIntegrationTest`, `MemberIntegrationTest`, `OwnerIntegrationTest`, `AlertIntegrationTest`
- **단위 테스트** (Docker 불필요): 핑, 주소 차단, 입력 검사, MOTD 변환, 통계 계산, 배너, 암호화 등
- `TestcontainersConfig` 가 컨테이너 하나를 띄우고, Spring 컨텍스트마다 새 DB(`mcsi_test_N`)를 만듭니다.
- `src/test/resources/application.properties` 가 수집기와 우리 쪽 인터넷 확인을 끄고(`mcsi.collector.enabled=false`, `mcsi.collector.internet-check=`) 루프백을 허용합니다.
- 외부 서비스에는 접속하지 않습니다. 가짜 마인크래프트 서버(`FakeMinecraftServer`), 가짜 디스코드(`FakeDiscord`), 우리 쪽 인터넷을 끊고 잇는 `FakeInternet`, KISA·Turnstile 흉내 HTTP 서버, 시간을 조절하는 `MutableClock` 을 씁니다.

---

## 9. 코드 작업 규칙

### 스타일은 CSS 클래스로

- 스크립트는 CSP 로 막혀 있으므로 인라인 `<script>` 와 `on*` 속성을 쓰지 않습니다.
- 스타일도 `style="..."` 대신 `site.css` 의 클래스를 씁니다. 지금 CSP 는 인라인 스타일을 허용하지만, 이는 기존 두 곳(대시보드 버전 분포 막대 너비, MOTD 글자색) 때문입니다. 새 코드는 클래스로 만드세요.
  - 예: 요일 막대는 `wd-bar-0` ~ `wd-bar-20`, 히트맵은 `heat-1` ~ `heat-5`, `heat-none`, 가동률은 `up-good`, `up-warn`, `up-bad`, `up-none`.
  - `WebIntegrationTest` 가 `wd-bar`, `heat-cell` 에 `style=` 이 없는지 검사합니다.
- 색은 `site.css` 의 `:root` 변수로만 정의합니다.

### 기간 버튼 패턴 (`.range-buttons`)

7일/30일/1년 같은 전환 버튼은 모두 같은 방식입니다. 홍보 배너 스타일 탭도 이 방식을 씁니다.

```html
<div class="panel">
  <div class="panel-head">
    <h2>장기 기록</h2>
    <div class="seg range-buttons" role="group" aria-label="기간">
      <button type="button" th:each="r, it : ${term.ranges}" th:classappend="${it.first} ? 'active'"
              th:attr="data-range=${r.key},aria-pressed=${it.first}" th:text="${r.label}">7일</button>
    </div>
  </div>
  <div th:each="r, it : ${term.ranges}" th:attr="data-range-panel=${r.key}" th:hidden="${!it.first}">
    <canvas data-chart-type="series" role="img" th:attr="data-chart=${r.chartJson},aria-label=..."></canvas>
  </div>
</div>
```

- 누르면 같은 `.panel` 안에서 맞는 `[data-range-panel]` 만 보이고, `.active` 와 `aria-pressed` 가 바뀝니다.
- 숨겨진 그래프는 크기가 0 이라 처음에는 그리지 않고, 보일 때 그립니다 (`dataset.drawn` 으로 한 번만).
- 처리 코드는 `static/js/charts.js` 의 `.range-buttons` 부분입니다. 버튼과 패널은 같은 `.panel` 안에 있어야 합니다.
- 그래프에는 늘 `role="img"` 와 `aria-label` 을 붙입니다.

정확한 마크업은 `templates/server.html` 의 기존 블록을 복사해서 쓰세요.

### Flyway 마이그레이션

- **이미 적용된 마이그레이션 파일(V1~V11)은 절대 고치지 않습니다.** 고치면 체크섬이 맞지 않아 앱이 시작하지 않습니다.
- 스키마를 바꿀 때는 `V12__설명.sql` 부터 새 파일을 더합니다.
- SQL 로 어려운 작업(예: 유니코드 정리)은 V6 처럼 `java/db/migration/` 에 자바 마이그레이션으로 씁니다.
- 큰 마이그레이션 전에는 DB 백업을 먼저 떠 두세요.

### 시간

- DB 에는 **UTC** 로 저장합니다. `Instant` 를 쓰고, DB 와 주고받을 때 `DbTime.toDb()` / `fromDb()` 를 거칩니다.
- 현재 시각은 주입받은 `Clock` 에서 얻습니다 (테스트에서 바꿀 수 있게).
- "오늘", "어제", 하루 통계 날짜는 `mcsi.zone`(Asia/Seoul) 기준입니다. `LocalDate.ofInstant(instant, props.zone())` 처럼 씁니다.

### 그 밖

- 서버 이름은 늘 NFC 로 정리해서 비교합니다 (V6 에서 기존 이름도 NFC 로 바꿨습니다).
- 숨긴 서버를 빼야 하는 쿼리에는 `deleted_at IS NULL` 을 넣습니다. 중복 검사처럼 숨긴 서버도 막아야 하는 곳은 일부러 넣지 않았습니다.
- 그래프 데이터의 빈 구간은 `null` 로 채웁니다. 0 으로 채우면 "접속자 0명"으로 보입니다.
