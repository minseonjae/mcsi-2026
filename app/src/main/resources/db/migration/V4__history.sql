-- 장기 그래프용 시간별 요약 (1분 기록은 30일 뒤 지워지지만 이건 1년 넘게 보관)
-- hour_at: 그 시간의 시작 시각 (UTC). 서울은 UTC 와 정시 단위로 맞으므로 날짜 묶음도 정확하다
CREATE TABLE hourly_stats (
    server_id       BIGINT   NOT NULL,
    hour_at         DATETIME NOT NULL,
    checks          INT      NOT NULL DEFAULT 0,
    online_checks   INT      NOT NULL DEFAULT 0,
    players_sum     BIGINT   NOT NULL DEFAULT 0, -- 온라인이었던 확인들의 접속자 합 (평균 = sum / online_checks)
    players_max     INT      NOT NULL DEFAULT 0,
    ping_sum        BIGINT   NOT NULL DEFAULT 0,
    ping_checks     INT      NOT NULL DEFAULT 0,
    PRIMARY KEY (server_id, hour_at),
    KEY ix_hourly_stats_hour (hour_at),
    CONSTRAINT fk_hourly_stats_server FOREIGN KEY (server_id) REFERENCES servers (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 이미 쌓인 1분 기록으로 채운다
INSERT INTO hourly_stats (server_id, hour_at, checks, online_checks, players_sum, players_max, ping_sum, ping_checks)
SELECT server_id,
       DATE_FORMAT(checked_at, '%Y-%m-%d %H:00:00'),
       COUNT(*),
       SUM(online),
       COALESCE(SUM(IF(online, players, 0)), 0),
       COALESCE(MAX(IF(online, players, 0)), 0),
       COALESCE(SUM(IF(online, ping_ms, 0)), 0),
       SUM(online AND ping_ms IS NOT NULL)
FROM snapshots
GROUP BY server_id, DATE_FORMAT(checked_at, '%Y-%m-%d %H:00:00');

-- 버전·MOTD 기록. 같은 값은 한 줄로 두고 처음/마지막으로 본 시각만 갱신한다
-- (MOTD 를 매분 바꾸는 서버가 있어도 값 종류만큼만 쌓인다)
CREATE TABLE server_history (
    server_id   BIGINT                  NOT NULL,
    kind        ENUM ('VERSION','MOTD') NOT NULL,
    value_hash  BINARY(32)              NOT NULL, -- SHA-256(value): TEXT 는 그대로 유일 키로 못 쓴다
    value       TEXT                    NOT NULL,
    first_seen  DATETIME(3)             NOT NULL,
    last_seen   DATETIME(3)             NOT NULL,
    PRIMARY KEY (server_id, kind, value_hash),
    KEY ix_server_history_last (server_id, kind, last_seen),
    CONSTRAINT fk_server_history_server FOREIGN KEY (server_id) REFERENCES servers (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 지금 값부터 기록 시작 (그 전 값은 알 수 없음)
INSERT INTO server_history (server_id, kind, value_hash, value, first_seen, last_seen)
SELECT server_id, 'VERSION', UNHEX(SHA2(version, 256)), version, last_online_at, last_online_at
FROM server_status WHERE version IS NOT NULL AND last_online_at IS NOT NULL;
INSERT INTO server_history (server_id, kind, value_hash, value, first_seen, last_seen)
SELECT server_id, 'MOTD', UNHEX(SHA2(motd, 256)), motd, last_online_at, last_online_at
FROM server_status WHERE motd IS NOT NULL AND last_online_at IS NOT NULL;

-- 유료 기간. 이 시각 전까지 1년치 기록을 보여준다 (NULL 이면 무료: 7일)
ALTER TABLE servers ADD COLUMN premium_until DATETIME NULL;
