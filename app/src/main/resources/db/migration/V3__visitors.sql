-- 날짜별(서울 기준) 방문자 수. IP 등 방문자 정보는 저장하지 않고 숫자만 남긴다
CREATE TABLE visitor_daily
(
    visit_date DATE NOT NULL PRIMARY KEY,
    visitors   INT  NOT NULL DEFAULT 0
) ENGINE = InnoDB;
