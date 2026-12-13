package com.dhuelin.dev.watchguru.streaming.repository;

import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WatchlistSyncRepository extends JpaRepository<WatchlistSync, Long> {
}
