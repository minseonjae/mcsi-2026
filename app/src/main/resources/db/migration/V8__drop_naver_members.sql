-- 네이버 로그인을 없앴으므로 네이버로만 가입한 회원은 지운다.
-- (구글로도 연결된 회원은 네이버 연결만 지우고 남긴다)
-- 다시 실행해도 결과가 같다.
DELETE FROM user_logins WHERE provider = 'naver';
DELETE u FROM users u WHERE NOT EXISTS (SELECT 1 FROM user_logins l WHERE l.user_id = u.id);
