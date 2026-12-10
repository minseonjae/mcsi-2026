-- 시각 컬럼(DATETIME)은 모두 UTC, 날짜 컬럼(DATE)은 Asia/Seoul 기준 날짜

-- 등록된 서버
CREATE TABLE servers (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    name        VARCHAR(32)  NOT NULL,           -- 대소문자 구분 없이 유일 (utf8mb4_unicode_ci)
    host        VARCHAR(253) NOT NULL,           -- 사용자가 입력한 주소 (소문자로 정규화)
    port        INT          NOT NULL DEFAULT 25565,
    banned      BOOLEAN      NOT NULL DEFAULT FALSE, -- 순위에서 제외
    created_at  DATETIME(3)  NOT NULL,
    deleted_at  DATETIME(3)  NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_servers_name (name),
    UNIQUE KEY uk_servers_host_port (host, port)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 서버별 최신 상태 (화면에서 빠르게 읽기 위한 테이블, 수집할 때마다 덮어씀)
CREATE TABLE server_status (
    server_id       BIGINT        NOT NULL,
    online          BOOLEAN       NOT NULL,
    players         INT           NULL,
    max_players     INT           NULL,
    ping_ms         INT           NULL,
    version         VARCHAR(255)  NULL,
    protocol        INT           NULL,
    motd            TEXT          NULL,        -- 색 코드(§) 포함 원문
    favicon         MEDIUMTEXT    NULL,        -- data:image/png;base64,...
    srv_used        BOOLEAN       NOT NULL DEFAULT FALSE,
    last_checked_at DATETIME(3)   NOT NULL,
    last_online_at  DATETIME(3)   NULL,
    PRIMARY KEY (server_id),
    CONSTRAINT fk_server_status_server FOREIGN KEY (server_id) REFERENCES servers (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 수집 기록 (그래프용, 오래된 것은 정리 대상)
CREATE TABLE snapshots (
    server_id   BIGINT       NOT NULL,
    checked_at  DATETIME(3)  NOT NULL,
    online      BOOLEAN      NOT NULL,
    players     INT          NULL,
    max_players INT          NULL,
    ping_ms     INT          NULL,
    PRIMARY KEY (server_id, checked_at),
    KEY ix_snapshots_checked_at (checked_at),
    CONSTRAINT fk_snapshots_server FOREIGN KEY (server_id) REFERENCES servers (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 서버별 하루 요약 (최고 동시 접속자, 업타임) - 영구 보관
CREATE TABLE daily_stats (
    server_id     BIGINT      NOT NULL,
    stat_date     DATE        NOT NULL,
    peak_players  INT         NOT NULL DEFAULT 0,
    peak_at       DATETIME(3) NULL,
    checks        INT         NOT NULL DEFAULT 0,
    online_checks INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (server_id, stat_date),
    KEY ix_daily_stats_date_peak (stat_date, peak_players),
    CONSTRAINT fk_daily_stats_server FOREIGN KEY (server_id) REFERENCES servers (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 수집 1회마다 전체 합계 (메인 그래프용)
CREATE TABLE global_snapshots (
    checked_at     DATETIME(3) NOT NULL,
    total_players  INT         NOT NULL,
    online_servers INT         NOT NULL,
    PRIMARY KEY (checked_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 공지사항
CREATE TABLE notices (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    message    VARCHAR(500) NOT NULL,
    active     BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at DATETIME(3)  NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
