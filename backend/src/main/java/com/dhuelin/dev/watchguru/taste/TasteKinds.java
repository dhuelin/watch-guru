package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;

import java.util.List;

/** Whether somebody watches series, films or both, from the quick picks. */
public enum TasteKinds {
    SERIES, MOVIES, BOTH;

    public List<TitleType> types() {
        return switch (this) {
            case SERIES -> List.of(TitleType.TV_SERIES);
            case MOVIES -> List.of(TitleType.MOVIE);
            case BOTH -> List.of(TitleType.TV_SERIES, TitleType.MOVIE);
        };
    }
}
