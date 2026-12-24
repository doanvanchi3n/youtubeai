package com.example.backend.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Đổi các snapshot tích lũy theo ngày (tổng view/like/comment) thành mức tăng mỗi ngày.
 *
 * - Mức tăng luôn so với snapshot gần nhất đã biết, kể cả snapshot nằm trước khoảng ngày cần xem.
 * - Ngày không có snapshot có mức tăng 0. Phần tăng của các ngày thiếu được cộng vào ngày đồng bộ kế tiếp.
 * - Snapshot đầu tiên của kênh chỉ là mốc so sánh, không phải mức tăng.
 */
final class TrendCalculator {

    record Snapshot(LocalDate date, long views, long likes, long comments) {}

    record DailyGrowth(LocalDate date, long views, long likes, long comments) {}

    private TrendCalculator() {}

    /**
     * @param baseline snapshot gần nhất trước {@code start}, hoặc null nếu không có
     */
    static List<DailyGrowth> dailyGrowth(Snapshot baseline, List<Snapshot> snapshots,
                                         LocalDate start, LocalDate end) {
        Map<LocalDate, Snapshot> byDate = new TreeMap<>();
        snapshots.forEach(snapshot -> byDate.put(snapshot.date(), snapshot));

        List<DailyGrowth> result = new ArrayList<>();
        Snapshot previous = baseline;
        for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
            Snapshot current = byDate.get(day);
            if (current == null || previous == null) {
                result.add(new DailyGrowth(day, 0L, 0L, 0L));
            } else {
                result.add(new DailyGrowth(day,
                    increase(previous.views(), current.views()),
                    increase(previous.likes(), current.likes()),
                    increase(previous.comments(), current.comments())));
            }
            if (current != null) {
                previous = current;
            }
        }
        return result;
    }

    /** YouTube có thể giảm số đếm (xóa video, lọc view ảo); biểu đồ mức tăng không hiển thị số âm. */
    private static long increase(long before, long after) {
        return Math.max(0L, after - before);
    }
}
