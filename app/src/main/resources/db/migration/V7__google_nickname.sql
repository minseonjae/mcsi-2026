-- 구글 회원의 별명에는 구글 프로필 이름(대개 실명)이 들어 있었다.
-- 이제 구글에서는 계정 고유번호만 받으므로, 이미 저장된 이름도 "Google 회원"으로 바꾼다.
-- (V5 설명 정정: subject 는 로그인 서비스가 주는 계정 고유번호다. 구글은 모든 사이트에 같은 값을 준다.
--  users.nickname 은 이제 로그인 서비스에서 받지 않고 사이트가 정한 이름이다)
UPDATE users u
    JOIN user_logins l ON l.user_id = u.id AND l.provider = 'google'
SET u.nickname = 'Google 회원';
