-- 이제 말이 안 되는 접속자 수(음수, 100만 초과)는 오프라인으로 처리하고,
-- 순위 제외(밴) 서버는 전체 합계에 넣지 않는다. 이미 저장된 값도 같은 규칙으로 고친다.
-- (최대 인원의 10배 규칙은 지난 기록으로는 확인하기 어려워 적용하지 않는다)

-- 1. 전체 합계: 1분 기록(최근 30일)이 남아 있는 시각은 밴 서버와 이상한 값의 몫을 뺀다
UPDATE global_snapshots g
    JOIN (SELECT s.checked_at, SUM(COALESCE(s.players, 0)) AS players, COUNT(*) AS servers
          FROM snapshots s
          JOIN servers v ON v.id = s.server_id
          WHERE s.online AND (v.banned OR s.players < 0 OR s.players > 1000000)
          GROUP BY s.checked_at) bad ON bad.checked_at = g.checked_at
SET g.total_players = GREATEST(0, g.total_players - bad.players),
    g.online_servers = GREATEST(0, g.online_servers - bad.servers);

-- 그래도 범위를 벗어난 전체 합계(1분 기록이 없는 오래된 시각)는 지운다
DELETE FROM global_snapshots WHERE total_players < 0 OR total_players > 1000000;

-- 2. 1분 기록: 그 확인은 오프라인으로
UPDATE snapshots SET online = FALSE, players = NULL, ping_ms = NULL
WHERE players < 0 OR players > 1000000;

-- 3. 시간별 요약: 그 시간의 값은 믿을 수 없으므로 줄을 지운다
DELETE FROM hourly_stats WHERE players_max < 0 OR players_max > 1000000 OR players_sum < 0;

-- 4. 하루 요약: 최고 접속자만 비운다 (업타임 횟수는 그대로)
UPDATE daily_stats SET peak_players = 0, peak_at = NULL
WHERE peak_players < 0 OR peak_players > 1000000;

-- 5. 최신 상태: 지금 값은 오프라인으로, 역대 최고는 고친 하루 요약에서 다시 구한다 (V2 와 같은 방식)
UPDATE server_status SET online = FALSE, players = NULL, ping_ms = NULL
WHERE players < 0 OR players > 1000000;

UPDATE server_status SET peak_players = 0, peak_at = NULL
WHERE peak_players < 0 OR peak_players > 1000000;

UPDATE server_status s
    JOIN (SELECT d.server_id, d.peak_players, MIN(d.peak_at) AS peak_at
          FROM daily_stats d
          JOIN (SELECT server_id, MAX(peak_players) AS m FROM daily_stats GROUP BY server_id) best
            ON best.server_id = d.server_id AND best.m = d.peak_players
          WHERE d.peak_players > 0
          GROUP BY d.server_id, d.peak_players) p
      ON p.server_id = s.server_id
SET s.peak_players = p.peak_players,
    s.peak_at = p.peak_at
WHERE s.peak_players = 0 AND s.peak_at IS NULL;
