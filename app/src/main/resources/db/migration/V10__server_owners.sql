-- 서버 주인 인증과 주인이 쓰는 서버 소개 (소개글·링크·배너)

-- 서버 주인. 서버 하나에 한 명. 다른 회원이 새로 인증하면 줄을 지우고 새로 넣는다
-- (그래서 아래 소개·링크·배너도 함께 지워진다). 회원이 탈퇴해도 함께 지워진다
CREATE TABLE server_owners (
    server_id   BIGINT      NOT NULL,
    user_id     BIGINT      NOT NULL,
    verified_at DATETIME(3) NOT NULL,
    PRIMARY KEY (server_id),
    KEY ix_server_owners_user (user_id),
    CONSTRAINT fk_server_owners_server FOREIGN KEY (server_id) REFERENCES servers (id) ON DELETE CASCADE,
    CONSTRAINT fk_server_owners_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 인증 코드 (MOTD 에 넣을 값). 회원·서버마다 하나, 24시간
CREATE TABLE owner_codes (
    user_id    BIGINT      NOT NULL,
    server_id  BIGINT      NOT NULL,
    code       VARCHAR(16) NOT NULL,
    expires_at DATETIME(3) NOT NULL,
    PRIMARY KEY (user_id, server_id),
    KEY ix_owner_codes_server (server_id),
    KEY ix_owner_codes_expires (expires_at),
    CONSTRAINT fk_owner_codes_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_owner_codes_server FOREIGN KEY (server_id) REFERENCES servers (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 소개글 (글자 그대로 저장, 화면에서는 이스케이프해서 보여 줌)
CREATE TABLE server_profiles (
    server_id  BIGINT        NOT NULL,
    intro      VARCHAR(1000) NOT NULL,
    updated_at DATETIME(3)   NOT NULL,
    PRIMARY KEY (server_id),
    CONSTRAINT fk_server_profiles_owner FOREIGN KEY (server_id) REFERENCES server_owners (server_id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 링크 (최대 3개). kind: discord, cafe, home, other
CREATE TABLE server_links (
    server_id BIGINT       NOT NULL,
    position  TINYINT      NOT NULL,
    kind      VARCHAR(16)  NOT NULL,
    url       VARCHAR(500) NOT NULL,
    PRIMARY KEY (server_id, position),
    CONSTRAINT fk_server_links_owner FOREIGN KEY (server_id) REFERENCES server_owners (server_id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 배너 (유료 서버만). 받은 이미지를 960x240 안으로 줄여 PNG 로 다시 저장한 것.
-- 새로 올리면 새 id 가 되므로 /banner-image/{id}.png 는 내용이 바뀌지 않는다 (오래 캐시해도 됨)
CREATE TABLE server_banners (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    server_id  BIGINT      NOT NULL,
    png        MEDIUMBLOB  NOT NULL,
    width      INT         NOT NULL,
    height     INT         NOT NULL,
    etag       CHAR(32)    NOT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_server_banners_server (server_id),
    CONSTRAINT fk_server_banners_owner FOREIGN KEY (server_id) REFERENCES server_owners (server_id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
