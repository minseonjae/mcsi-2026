package info.mcserver.web;

import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.springframework.stereotype.Component;

import info.mcserver.McsiProperties;

/** 템플릿용 표시 형식. 템플릿에서 ${@fmt.time(...)} 처럼 쓴다. */
@Component("fmt")
public class Fmt {

    private final DateTimeFormatter dateTime;
    private final DateTimeFormatter dayMinute;
    private final DateTimeFormatter fullDate;

    public Fmt(McsiProperties props) {
        this.dateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(props.zone());
        this.dayMinute = DateTimeFormatter.ofPattern("M월 d일 HH:mm").withZone(props.zone());
        this.fullDate = DateTimeFormatter.ofPattern("yyyy년 M월 d일").withZone(props.zone());
    }

    /** "2027년 12월 11일" (유료 기간처럼 날짜만 필요한 곳) */
    public String date(Instant instant) {
        return instant == null ? "-" : fullDate.format(instant);
    }

    /** "12월 9일 21:14" (장애 기록처럼 초까지 필요 없는 곳) */
    public String minute(Instant instant) {
        return instant == null ? "-" : dayMinute.format(instant);
    }

    /**
     * 짧은 기간 표시. 큰 단위 두 개까지만: "3일 4시간", "5시간 12분", "12분".
     * 0 인 작은 단위는 뺀다 ("3일", "5시간"). 1분이 안 되면 "1분 미만".
     */
    public String duration(Duration d) {
        return durationText(d);
    }

    public static String durationText(Duration d) {
        if (d == null) {
            return "-";
        }
        long minutes = Math.max(0, d.toMinutes());
        if (minutes < 1) {
            return "1분 미만";
        }
        long days = minutes / (24 * 60);
        long hours = minutes / 60 % 24;
        long mins = minutes % 60;
        if (days > 0) {
            return hours > 0 ? days + "일 " + hours + "시간" : days + "일";
        }
        if (hours > 0) {
            return mins > 0 ? hours + "시간 " + mins + "분" : hours + "시간";
        }
        return mins + "분";
    }

    /** 평균 접속자. 10명 미만은 소수 한 자리 ("3.5"), 그 이상은 반올림한 정수 ("1,234") */
    public String avg(Double value) {
        return avgText(value);
    }

    static String avgText(Double value) {
        if (value == null) {
            return "-";
        }
        if (value < 10) {
            return String.format(Locale.ROOT, "%.1f", value);
        }
        return NumberFormat.getIntegerInstance(Locale.KOREA).format(Math.round(value));
    }

    public String time(Instant instant) {
        return instant == null ? "-" : dateTime.format(instant);
    }

    public String num(Number n) {
        return n == null ? "-" : NumberFormat.getIntegerInstance(Locale.KOREA).format(n);
    }

    /** 0~1 비율 → "12.34%" */
    public String pct(Double ratio) {
        return ratio == null ? "-" : String.format(Locale.ROOT, "%.2f%%", ratio * 100);
    }

    /** 변화율(%) → "+12.34%" / "-5.00%" / "0.00%" */
    public String change(Double percent) {
        if (percent == null) {
            return "-";
        }
        return String.format(Locale.ROOT, percent > 0 ? "+%.2f%%" : "%.2f%%", percent);
    }
}
