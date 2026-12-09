package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ImageUrls;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.service.TitleCast;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import io.swagger.v3.oas.annotations.Operation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The cast row on the title screen. */
@RestController
@RequestMapping("/api/v1/titles")
public class CastController {

    private static final Logger log = LoggerFactory.getLogger(CastController.class);

    private final TitleRepository titles;
    private final TitleCast cast;
    private final ContentLanguage contentLanguage;
    private final ImageUrls images;

    public CastController(TitleRepository titles, TitleCast cast, ContentLanguage contentLanguage,
                          ImageUrls images) {
        this.titles = titles;
        this.cast = cast;
        this.contentLanguage = contentLanguage;
        this.images = images;
    }

    /**
     * The main cast in billing order. Empty rather than an error when the
     * provider is down: the cast is a nice-to-have at the bottom of a screen
     * that works without it.
     */
    @GetMapping("/{titleId}/cast")
    @Operation(operationId = "getCast")
    public List<Responses.CastMemberResponse> cast(@PathVariable Long titleId) {
        Title title = titles.findById(titleId)
                .orElseThrow(() -> NotFoundException.of("Title", titleId));
        try {
            return cast.cast(title.getTitleType(), title.getTmdbId(),
                            contentLanguage.ofCurrentRequest().orElse(null)).stream()
                    .map(c -> new Responses.CastMemberResponse(
                            c.personId(), c.name(), c.character(), images.profile(c.profilePath())))
                    .toList();
        } catch (MetadataProviderException e) {
            log.warn("Cast for title {} unavailable: {}", titleId, e.getMessage());
            return List.of();
        }
    }
}
