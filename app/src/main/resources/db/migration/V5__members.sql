-- 회원. 네이버·구글 로그인으로만 가입하며, 이름·이메일은 받지 않는다
CREATE TABLE users (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    nickname      VARCHAR(64) NOT NULL,     -- 로그인한 서비스가 알려주는 별명 (로그인할 때마다 갱신)
    created_at    DATETIME(3) NOT NULL,
    last_login_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 회원과 로그인 계정 연결. subject 는 그 서비스가 이 사이트에만 주는 계정 고유번호
CREATE TABLE user_logins (
    provider   VARCHAR(16)  NOT NULL,       -- naver, google
    subject    VARCHAR(255) NOT NULL,
    user_id    BIGINT       NOT NULL,
    created_at DATETIME(3)  NOT NULL,
    PRIMARY KEY (provider, subject),
    KEY ix_user_logins_user (user_id),
    CONSTRAINT fk_user_logins_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
