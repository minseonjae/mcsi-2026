-- 디스코드 장애 알림 (유료 서버, 인증된 주인이 설정).
-- 주인 줄에 묶여 있어 주인이 바뀌거나 그만두거나 탈퇴하면 함께 지워진다
CREATE TABLE server_alerts (
    server_id       BIGINT         NOT NULL,
    -- 웹후크 주소를 AES-GCM 으로 암호화한 값 (nonce 12바이트 + 암호문 + tag). 키는 MCSI_ALERT_KEY
    webhook_enc     VARBINARY(512) NOT NULL,
    -- 화면 표시용 주소 끝 4글자 (전체 주소는 다시 보여 주지 않는다)
    webhook_hint    VARCHAR(4)     NOT NULL,
    -- 알림을 보낸 장애의 시작 시각. 복구 알림을 보내면 NULL. 재시작해도 같은 장애를 두 번 알리지 않게 DB 에 둔다
    alerted_down_at DATETIME(3)    NULL,
    -- 보내기를 멈춘 시각과 이유 (GONE: 디스코드에서 웹후크가 지워짐, KEY: 암호 키가 바뀌어 주소를 읽을 수 없음)
    disabled_at     DATETIME(3)    NULL,
    disabled_reason VARCHAR(16)    NULL,
    -- 마지막으로 보낸 시각과 응답 코드 (0: 연결 실패·시간 초과)
    last_sent_at    DATETIME(3)    NULL,
    last_status     INT            NULL,
    updated_at      DATETIME(3)    NOT NULL,
    PRIMARY KEY (server_id),
    CONSTRAINT fk_server_alerts_owner FOREIGN KEY (server_id) REFERENCES server_owners (server_id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
