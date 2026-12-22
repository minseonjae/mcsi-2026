package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

import info.mcserver.McsiProperties;

class FmtTest {

    private final Fmt fmt = newFmt();

    private static Fmt newFmt() {
        McsiProperties props = mock(McsiProperties.class);
        when(props.zone()).thenReturn(ZoneId.of("Asia/Seoul"));
        return new Fmt(props);
    }

    @Test
    void dateIsSeoulCalendarDate() {
        // 서울 2027-12-11 23:59:59 (관리자 화면이 저장하는 유료 끝 시각)
        assertThat(fmt.date(java.time.Instant.parse("2027-12-11T14:59:59Z"))).isEqualTo("2027년 12월 11일");
        assertThat(fmt.date(null)).isEqualTo("-");
    }

    @Test
    void durationShowsTwoLargestUnits() {
        assertThat(fmt.duration(Duration.ofDays(3).plusHours(4).plusMinutes(59))).isEqualTo("3일 4시간");
        assertThat(fmt.duration(Duration.ofHours(5).plusMinutes(12).plusSeconds(40))).isEqualTo("5시간 12분");
        assertThat(fmt.duration(Duration.ofMinutes(12))).isEqualTo("12분");
    }

    @Test
    void durationDropsZeroSmallerUnit() {
        assertThat(fmt.duration(Duration.ofDays(2).plusMinutes(30))).isEqualTo("2일");
        assertThat(fmt.duration(Duration.ofHours(5))).isEqualTo("5시간");
        assertThat(fmt.duration(Duration.ofHours(24))).isEqualTo("1일");
    }

    @Test
    void durationUnderOneMinuteAndNull() {
        assertThat(fmt.duration(Duration.ofSeconds(59))).isEqualTo("1분 미만");
        assertThat(fmt.duration(Duration.ofMinutes(-5))).isEqualTo("1분 미만");
        assertThat(fmt.duration(null)).isEqualTo("-");
    }

    @Test
    void averageUsesOneDecimalBelowTen() {
        assertThat(fmt.avg(3.46)).isEqualTo("3.5");
        assertThat(fmt.avg(0.0)).isEqualTo("0.0");
        assertThat(fmt.avg(37.4)).isEqualTo("37");
        assertThat(fmt.avg(1234.6)).isEqualTo("1,235");
        assertThat(fmt.avg(null)).isEqualTo("-");
    }

    @Test
    void minuteIsSeoulTime() {
        assertThat(fmt.minute(Instant.parse("2026-12-09T12:14:30Z"))).isEqualTo("12월 9일 21:14");
        assertThat(fmt.minute(null)).isEqualTo("-");
    }
}
