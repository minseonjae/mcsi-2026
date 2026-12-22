package info.mcserver.owner;

import java.util.Arrays;
import java.util.Optional;

/** 서버 소개 링크 종류. 이름표는 이 중에서만 고른다 (주소는 아무 https 주소나 됨) */
public enum LinkKind {
    DISCORD("discord", "디스코드"),
    CAFE("cafe", "카페"),
    HOME("home", "홈페이지"),
    OTHER("other", "기타");

    private final String key;
    private final String label;

    LinkKind(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public String key() {
        return key;
    }

    public String label() {
        return label;
    }

    public static Optional<LinkKind> of(String key) {
        return Arrays.stream(values()).filter(k -> k.key.equals(key)).findFirst();
    }
}
