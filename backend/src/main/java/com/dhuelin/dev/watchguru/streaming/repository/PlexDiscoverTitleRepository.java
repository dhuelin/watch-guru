package com.dhuelin.dev.watchguru.streaming.repository;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.streaming.domain.PlexDiscoverTitle;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PlexDiscoverTitleRepository extends JpaRepository<PlexDiscoverTitle, String> {

    List<PlexDiscoverTitle> findByTitleTypeAndTmdbId(TitleType titleType, Long tmdbId);
}
