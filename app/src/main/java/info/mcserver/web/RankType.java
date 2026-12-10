package info.mcserver.web;

import java.util.Arrays;
import java.util.Optional;

/** 순위 종류. path 는 /rank/ 뒤에 붙는 주소 */
public enum RankType {
    PLAYERS("players", "동시 접속자 순위", "현재 접속자"),
    PEAK_ALL("peak/all", "최고 동시 접속자 순위", "역대 최고"),
    PEAK_TODAY("peak/today", "오늘 최고 동시 접속자 순위", "오늘 최고"),
    PEAK_YESTERDAY("peak/yesterday", "어제 최고 동시 접속자 순위", "어제 최고");

    private final String path;
    private final String title;
    private final String shortTitle;

    RankType(String path, String title, String shortTitle) {
        this.path = path;
        this.title = title;
        this.shortTitle = shortTitle;
    }

    public String path() {
        return path;
    }

    public String title() {
        return title;
    }

    public String shortTitle() {
        return shortTitle;
    }

    public static Optional<RankType> ofPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
