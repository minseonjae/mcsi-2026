package info.mcserver.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import info.mcserver.web.PageController.Paging;

class PagingTest {

    @Test
    void firstPage() {
        var p = Paging.of(95, 1, 10);
        assertThat(p.lastPage()).isEqualTo(10);
        assertThat(p.numbers()).containsExactly(1, 2, 3, 4, 5);
        assertThat(p.from()).isZero();
        assertThat(p.to()).isEqualTo(10);
    }

    @Test
    void middleAndLastPage() {
        assertThat(Paging.of(95, 6, 10).numbers()).containsExactly(4, 5, 6, 7, 8);
        var last = Paging.of(95, 10, 10);
        assertThat(last.numbers()).containsExactly(6, 7, 8, 9, 10);
        assertThat(last.from()).isEqualTo(90);
        assertThat(last.to()).isEqualTo(95);
    }

    @Test
    void outOfRangeIsClamped() {
        assertThat(Paging.of(95, 999, 10).page()).isEqualTo(10);
        assertThat(Paging.of(95, -3, 10).page()).isEqualTo(1);
    }

    @Test
    void emptyListHasOnePage() {
        var p = Paging.of(0, 1, 10);
        assertThat(p.lastPage()).isEqualTo(1);
        assertThat(p.from()).isZero();
        assertThat(p.to()).isZero();
    }
}
