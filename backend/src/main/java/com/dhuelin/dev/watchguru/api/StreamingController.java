package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.api.validation.CountryCode;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.streaming.service.AvailabilityService;
import com.dhuelin.dev.watchguru.streaming.service.StreamingServicePicker;
import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Streaming services and, for the planned direct integrations, the user's
 * linked accounts.
 *
 * <p>Linking is read-only for now: the schema and endpoints are in place, but
 * no service adapter has been implemented, so the list is whatever has been
 * created directly. See {@code LinkedStreamingAccount} for the credential
 * handling this will use.
 */
@RestController
@RequestMapping("/api/v1")
public class StreamingController {

    private final StreamingServiceRepository services;
    private final LinkedStreamingAccountRepository linkedAccounts;
    private final AvailabilityService availability;
    private final StreamingServicePicker picker;
    private final TmdbProperties tmdbProperties;
    private final CurrentUserService currentUser;
    private final ApiMapper mapper;

    public StreamingController(StreamingServiceRepository services,
                               LinkedStreamingAccountRepository linkedAccounts,
                               AvailabilityService availability,
                               StreamingServicePicker picker,
                               TmdbProperties tmdbProperties,
                               CurrentUserService currentUser,
                               ApiMapper mapper) {
        this.services = services;
        this.linkedAccounts = linkedAccounts;
        this.availability = availability;
        this.picker = picker;
        this.tmdbProperties = tmdbProperties;
        this.currentUser = currentUser;
        this.mapper = mapper;
    }

    /**
     * Every service the server knows, in no useful order. Kept for app
     * versions before #537 and for looking a name up by id; a picker wants
     * {@link #mine()}.
     */
    @GetMapping("/streaming-services")
    @Operation(operationId = "listStreamingServices")
    public List<Responses.StreamingServiceResponse> list() {
        return services.findAll().stream().map(mapper::toService).toList();
    }

    /**
     * The services to offer the signed-in user in a picker (#537): the ones
     * carried in their country, most popular there first, without add-on
     * channels and ad tiers, then the connections (Plex, Jellyfin, Emby,
     * Trakt) a viewing can come from.
     *
     * @param withHistory also every service the user's own viewings have, for
     *                    the filter of the history and its editor (#550)
     */
    @GetMapping("/me/streaming-services")
    @Operation(operationId = "listMyStreamingServices")
    public List<Responses.StreamingServiceResponse> mine(
            @RequestParam(defaultValue = "false") boolean withHistory) {
        AppUser user = currentUser.require();
        String region = user.getRegion();
        String country = region == null || region.isBlank() ? tmdbProperties.defaultRegion() : region;
        country = country.toUpperCase(Locale.ROOT);
        return (withHistory ? picker.forHistory(country, user.getId()) : picker.forRegion(country))
                .stream().map(mapper::toService).toList();
    }

    /** Pulls the provider's streaming-service catalogue into the local table. */
    @PostMapping("/streaming-services/reconcile")
    @Operation(operationId = "reconcileStreamingServices")
    public Map<String, Object> reconcile(@RequestParam(required = false) @CountryCode String region) {
        int count = availability.reconcileServices(region);
        return Map.of("reconciled", count);
    }

    @GetMapping("/me/streaming-accounts")
    @Operation(operationId = "listLinkedAccounts")
    public List<Responses.LinkedAccountResponse> linked() {
        return linkedAccounts.findByUserId(currentUser.require().getId()).stream()
                .map(mapper::toLinkedAccount)
                .toList();
    }
}
