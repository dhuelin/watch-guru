package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.config.CatalogProperties;
import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.streaming.domain.AvailabilityCheck;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.model.ProviderOffer;
import com.dhuelin.dev.watchguru.provider.model.ProviderWatchService;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.domain.TitleAvailability;
import com.dhuelin.dev.watchguru.streaming.repository.AvailabilityCheckRepository;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.streaming.repository.TitleAvailabilityRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps "where can I watch this" data current, and reconciles the local
 * streaming-service list against the provider's.
 */
@Service
public class AvailabilityService {

    private static final Logger log = LoggerFactory.getLogger(AvailabilityService.class);

    private final TitleAvailabilityRepository availability;
    private final StreamingServiceRepository services;
    private final AvailabilityCheckRepository checks;
    private final AvailabilityRefresher refresher;
    private final MetadataProvider provider;
    private final CatalogProperties catalogProperties;
    private final TmdbProperties tmdbProperties;
    private final TransactionTemplate transactions;

    public AvailabilityService(TitleAvailabilityRepository availability,
                               StreamingServiceRepository services,
                               AvailabilityCheckRepository checks,
                               AvailabilityRefresher refresher,
                               MetadataProvider provider,
                               CatalogProperties catalogProperties,
                               TmdbProperties tmdbProperties,
                               PlatformTransactionManager transactions) {
        this.availability = availability;
        this.services = services;
        this.checks = checks;
        this.refresher = refresher;
        this.provider = provider;
        this.catalogProperties = catalogProperties;
        this.tmdbProperties = tmdbProperties;
        this.transactions = new TransactionTemplate(transactions);
    }

    /**
     * Cached offers for a title in a region, refetched once the TTL expires.
     *
     * <p>Freshness is judged per region, and from a record of when the
     * provider was last asked rather than from the offers themselves. Two
     * reasons, both of which produced a wrong answer before: the title-level
     * timestamp says when *some* region was fetched, so a user changing
     * country sees a title that looks fresh and a list that is empty; and a
     * title carried by no service in a country has no rows to date, so
     * freshness read from rows would send every visit to that screen back to
     * the provider forever.
     *
     * <p>Not one transaction: it would keep a database connection while the
     * provider is asked (#708).
     *
     * @return the offers, and when they were confirmed -- null when nobody has
     *         been able to ask. An empty list with a timestamp means "on no
     *         service here", which is worth saying; an empty list without one
     *         means nothing at all, which the apps must not present as the
     *         first
     */
    public Offers offersFor(Title title, String region) {
        AvailabilityCheck lastCheck = checks.findByTitleIdAndRegion(title.getId(), region).orElse(null);
        Instant cutoff = Instant.now().minus(catalogProperties.availabilityTtl());

        if (lastCheck == null || lastCheck.getCheckedAt().isBefore(cutoff)) {
            try {
                List<ProviderOffer> offers =
                        provider.fetchOffers(title.getTitleType(), title.getTmdbId(), region);
                storeApart(title, region, offers);
                return new Offers(
                        availability.findByTitleIdAndRegion(title.getId(), region), Instant.now());
            } catch (RuntimeException e) {
                // Stale availability is better than failing the whole request.
                log.warn("Could not refresh availability for {}: {}", title.getPrimaryTitle(), e.getMessage());
                return new Offers(
                        availability.findByTitleIdAndRegion(title.getId(), region),
                        lastCheck == null ? null : lastCheck.getCheckedAt());
            }
        }
        return new Offers(
                availability.findByTitleIdAndRegion(title.getId(), region), lastCheck.getCheckedAt());
    }

    /**
     * Stores the offers on a thread of their own, and waits for it.
     *
     * <p>A request keeps one persistence context from beginning to end
     * (open-in-view), and a transaction that fails in it detaches everything
     * the request has read: the title page would be an error because two
     * people opened it at once. A nested transaction would have a context of
     * its own, but holds one database connection while it waits for a second.
     */
    private void storeApart(Title title, String region, List<ProviderOffer> offers) {
        try (ExecutorService apart = Executors.newVirtualThreadPerTaskExecutor()) {
            CompletableFuture.runAsync(() -> refresher.store(title, region, offers), apart).join();
        }
    }

    /**
     * The offers for one region, and when the provider last confirmed them.
     *
     * @param checkedAt null when the provider has never answered for this
     *                  region. The difference matters: only a list that was
     *                  checked means a title is genuinely unavailable
     */
    public record Offers(List<TitleAvailability> offers, Instant checkedAt) {

        /** Whether this answer is one the apps may present as fact. */
        public boolean checked() {
            return checkedAt != null;
        }
    }

    /**
     * Refreshes the streaming-service table from the provider's catalogue for
     * one country, and records which services that country has (#537).
     *
     * <p>This is what populates {@code tmdb_provider_id} on the seeded rows: a
     * seeded service is matched by slug the first time its provider id is seen,
     * and anything else the provider returns is inserted. The local
     * {@code supportsSync} flag is never overwritten.
     *
     * <p>An empty answer changes nothing: it is far more likely to be a
     * provider having a bad moment than a country that lost every service, and
     * taking it at its word would empty that country's pickers for a week.
     *
     * <p>The provider is asked before the transaction opens, so a slow answer
     * holds no database connection, and the writes take one lock for every
     * refresh: two refreshes at once (the weekly run and a first request for
     * a country, or two first requests) would otherwise both insert the same
     * new service and one would fail on its unique slug.
     *
     * @param region the country, or null for the configured default
     * @return how many services the provider listed
     */
    public int reconcileServices(String region) {
        String country = (region == null || region.isBlank()
                ? tmdbProperties.defaultRegion()
                : region).toUpperCase(Locale.ROOT);
        List<ProviderWatchService> remote = provider.listWatchServices(country).stream()
                .filter(source -> source.name() != null && !source.name().isBlank())
                .toList();
        if (remote.isEmpty()) {
            log.info("No streaming services listed for region {}; kept what was there", country);
            return 0;
        }
        transactions.executeWithoutResult(status -> record(country, remote));
        log.info("Reconciled {} streaming services for region {}", remote.size(), country);
        return remote.size();
    }

    private void record(String country, List<ProviderWatchService> remote) {
        services.lockForReconcile();
        Instant refreshedAt = Instant.now();
        for (ProviderWatchService source : remote) {
            String slug = StreamingService.toSlug(source.name());

            StreamingService service = services.findByTmdbProviderId(source.serviceProviderId())
                    .or(() -> services.findBySlug(slug))
                    .orElseGet(() -> new StreamingService(slug, source.name()));

            service.setTmdbProviderId(source.serviceProviderId());
            service.setName(source.name());
            service.setLogoPath(source.logoPath());
            StreamingService saved = services.saveAndFlush(service);
            services.recordRegion(saved.getId(), country, source.displayPriority(), refreshedAt);
        }
        services.forgetRegionRowsBefore(country, refreshedAt);
    }
}
