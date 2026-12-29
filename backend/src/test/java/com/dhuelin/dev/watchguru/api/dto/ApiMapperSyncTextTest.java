package com.dhuelin.dev.watchguru.api.dto;

import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.domain.SyncRun;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What a sync said reaches the app in the app's language (#540). */
class ApiMapperSyncTextTest {

    private final ContentLanguage language = mock(ContentLanguage.class);
    private final ApiMapper mapper = new ApiMapper(mock(ImageUrls.class), null, language);

    private final LinkedStreamingAccount account = new LinkedStreamingAccount(null, mock(StreamingService.class));
    private final SyncRun run = new SyncRun(account);

    @Test
    @DisplayName("the same stored sentence, once per language")
    void saidInTheLanguageOfTheRequest() {
        String kept = Words.kept(() -> Words.say("sync.trakt.expired"));
        account.setLastSyncError(kept);
        run.fail(kept);

        when(language.ofCurrentRequest()).thenReturn(Optional.of("fr"));
        assertThat(mapper.toLinkedAccount(account).lastSyncError()).isEqualTo(Words.sayIn("fr", "sync.trakt.expired"));
        assertThat(mapper.toSyncRun(run).errorMessage()).isEqualTo(Words.sayIn("fr", "sync.trakt.expired"));

        when(language.ofCurrentRequest()).thenReturn(Optional.empty());
        assertThat(mapper.toLinkedAccount(account).lastSyncError())
                .isEqualTo("Trakt access has expired. Disconnect Trakt, then connect it again to resume syncing.");
        // What a version without the notes would read.
        assertThat(ReflectionTestUtils.getField(account, "lastSyncError"))
                .isEqualTo("Trakt access has expired. Disconnect Trakt, then connect it again to resume syncing.");
    }

    @Test
    @DisplayName("a sentence from before the notes stays as it was written, and none stays none")
    void olderRows() {
        when(language.ofCurrentRequest()).thenReturn(Optional.of("de"));
        account.setLastSyncError(Words.kept(() -> Words.say("sync.more")));
        account.setLastSyncError("Something in English.");
        assertThat(mapper.toLinkedAccount(account).lastSyncError()).isEqualTo("Something in English.");

        account.setLastSyncError(null);
        assertThat(mapper.toLinkedAccount(account).lastSyncError()).isNull();
        assertThat(mapper.toSyncRun(run).errorMessage()).isNull();
    }
}
