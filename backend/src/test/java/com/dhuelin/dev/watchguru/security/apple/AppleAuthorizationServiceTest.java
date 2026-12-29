package com.dhuelin.dev.watchguru.security.apple;

import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** A deployment that could ask Apple for a token and has nowhere to seal it. */
class AppleAuthorizationServiceTest {

    @Test
    @DisplayName("without a key to seal it with, no token is asked for")
    void asksForNothingItCannotSeal() {
        AppleTokenClient apple = mock(AppleTokenClient.class);
        AppleAuthorizationStore store = mock(AppleAuthorizationStore.class);
        TrustedIssuers issuers = mock(TrustedIssuers.class);
        when(apple.isConfigured()).thenReturn(true);
        when(store.isConfigured()).thenReturn(false);

        new AppleAuthorizationService(apple, store, issuers, mock(AppUserRepository.class))
                .remember("a-token", "a-code");

        verifyNoInteractions(issuers);
        verify(apple, never()).exchange(any(), any());
    }
}
