-- 서버별 역대 최고 동시 접속자: daily_stats 를 매번 전부 훑지 않도록 최신 상태에 함께 보관
ALTER TABLE server_status
    ADD COLUMN peak_players INT NOT NULL DEFAULT 0,
    ADD COLUMN peak_at DATETIME NULL;

UPDATE server_status s
    JOIN (SELECT d.server_id, d.peak_players, d.peak_at
          FROM daily_stats d
          JOIN (SELECT server_id, MAX(peak_players) AS m FROM daily_stats GROUP BY server_id) best
            ON best.server_id = d.server_id AND best.m = d.peak_players) p
      ON p.server_id = s.server_id
SET s.peak_players = p.peak_players,
    s.peak_at = p.peak_at;

-- 전체 합계의 역대 최고값을 인덱스로 바로 찾기 위함
CREATE INDEX ix_global_snapshots_total ON global_snapshots (total_players);
