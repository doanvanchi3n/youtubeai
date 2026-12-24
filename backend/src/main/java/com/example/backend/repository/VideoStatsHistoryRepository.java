package com.example.backend.repository;

import com.example.backend.model.VideoStatsHistory;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface VideoStatsHistoryRepository extends JpaRepository<VideoStatsHistory, Long> {
    void deleteBySnapshotTimeBefore(LocalDateTime cutoff);
}
