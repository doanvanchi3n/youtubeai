package com.example.backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.backend.service.TrendCalculator.DailyGrowth;
import com.example.backend.service.TrendCalculator.Snapshot;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrendCalculatorTest {

    private static final LocalDate DAY_1 = LocalDate.of(2026, 5, 1);

    private static Snapshot views(int day, long total) {
        return new Snapshot(DAY_1.plusDays(day - 1), total, 0, 0);
    }

    private static List<Long> growth(Snapshot baseline, int days, Snapshot... snapshots) {
        return TrendCalculator.dailyGrowth(baseline, List.of(snapshots), DAY_1, DAY_1.plusDays(days - 1))
            .stream().map(DailyGrowth::views).toList();
    }

    @Test
    void missingDayDoesNotCreateFakeSpike() {
        assertThat(growth(null, 5, views(1, 1000), views(2, 1100), views(4, 1300), views(5, 1400)))
            .containsExactly(0L, 100L, 0L, 200L, 100L);
    }

    @Test
    void firstSnapshotIsBaselineNotGrowth() {
        assertThat(growth(null, 1, views(1, 5_000_000))).containsExactly(0L);
    }

    @Test
    void usesSnapshotBeforeRangeAsBaseline() {
        assertThat(growth(views(0, 900), 2, views(1, 1000), views(2, 1100))).containsExactly(100L, 100L);
    }

    @Test
    void decreasingTotalIsShownAsZero() {
        assertThat(growth(null, 3, views(1, 1000), views(2, 990), views(3, 1000))).containsExactly(0L, 0L, 10L);
    }
}
