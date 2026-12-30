package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.domain.SyncRun;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** What is left of the sync records after a night (#479). */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class SyncRunCleanupJobTest {

    @Autowired private SyncRunCleanupJob job;
    @Autowired private SyncRunRepository runs;
    @Autowired private LinkedStreamingAccountRepository accounts;
    @Autowired private StreamingServiceRepository services;
    @Autowired private AppUserRepository users;
    @Autowired private JdbcTemplate jdbc;

    private LinkedStreamingAccount link(StreamingService service) {
        AppUser user = users.save(new AppUser("runs-" + System.nanoTime() + "@example.com", "Viewer"));
        return accounts.save(new LinkedStreamingAccount(user, service));
    }

    private Long run(LinkedStreamingAccount link, int daysAgo, boolean finished) {
        SyncRun run = new SyncRun(link);
        run.setStartedAt(Instant.now().minus(Duration.ofDays(daysAgo)));
        if (finished) {
            run.finish();
        }
        return runs.save(run).getId();
    }

    private List<Long> left(LinkedStreamingAccount link) {
        return jdbc.queryForList(
                "select id from sync_run where linked_account_id = ? order by started_at desc", Long.class, link.getId());
    }

    @Test
    @DisplayName("runs older than a month go, but never the newest of a link nor one still running")
    void oldRunsGo() {
        StreamingService service = services.findAll().getFirst();
        LinkedStreamingAccount busy = link(service);
        LinkedStreamingAccount quiet = link(service);
        List<Long> recent = new ArrayList<>();
        for (int i = 0; i < SyncRunCleanupJob.KEPT_PER_LINK + 5; i++) {
            recent.add(run(busy, 1 + i, true));
        }
        run(busy, 31, true);
        Long running = run(busy, 40, false);
        run(busy, 50, true);
        List<Long> old = List.of(run(quiet, 200, true), run(quiet, 300, true));

        assertThat(job.run()).isGreaterThanOrEqualTo(2);

        List<Long> busyLeft = new ArrayList<>(recent);
        busyLeft.add(running);
        assertThat(left(busy)).containsExactlyElementsOf(busyLeft);
        assertThat(left(quiet)).containsExactlyElementsOf(old);
    }
}
