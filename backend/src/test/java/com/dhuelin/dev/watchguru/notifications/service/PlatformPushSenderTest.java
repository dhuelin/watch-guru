package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A push service that has stopped answering is left alone for a while (#422). */
class PlatformPushSenderTest {

    private static final PushMessage MESSAGE = new PushMessage("Series", "S1 E1", "watchguru://titles/1", null, "a", "b");

    private static final class Channel implements PushChannel {
        PushSender.Result next = PushSender.Result.UNAVAILABLE;
        int calls;

        @Override
        public DevicePlatform platform() {
            return DevicePlatform.IOS;
        }

        @Override
        public boolean isConfigured() {
            return true;
        }

        @Override
        public PushSender.Result send(DeviceToken device, PushMessage message) {
            calls++;
            return next;
        }
    }

    private final Channel channel = new Channel();
    private final PushTestSupport.MovableClock clock =
            new PushTestSupport.MovableClock(Instant.parse("2026-03-10T12:00:00Z"));
    private final PlatformPushSender sender = new PlatformPushSender(List.of(channel), clock);
    private final DeviceToken device =
            new DeviceToken(new AppUser("a@example.com", "A"), "token", DevicePlatform.IOS);

    @Test
    @DisplayName("three messages without an answer, and it is left alone until the pause is over")
    void pauses() {
        for (int i = 0; i < 10; i++) {
            assertThat(sender.send(device, MESSAGE)).isEqualTo(PushSender.Result.UNAVAILABLE);
        }
        assertThat(channel.calls).isEqualTo(PlatformPushSender.FAILURES_BEFORE_PAUSE);
        assertThat(sender.available(DevicePlatform.IOS)).isFalse();
        // The apps still offer the bell: this passes.
        assertThat(sender.reaches(DevicePlatform.IOS)).isTrue();

        clock.move(PlatformPushSender.PAUSE);
        channel.next = PushSender.Result.DELIVERED;
        assertThat(sender.available(DevicePlatform.IOS)).isTrue();
        assertThat(sender.send(device, MESSAGE)).isEqualTo(PushSender.Result.DELIVERED);
    }

    @Test
    @DisplayName("an answer in between starts the count again")
    void hiccups() {
        for (int i = 0; i < 4; i++) {
            channel.next = PushSender.Result.UNAVAILABLE;
            sender.send(device, MESSAGE);
            sender.send(device, MESSAGE);
            channel.next = PushSender.Result.TEMPORARY_FAILURE;
            sender.send(device, MESSAGE);
        }
        assertThat(channel.calls).isEqualTo(12);
        assertThat(sender.available(DevicePlatform.IOS)).isTrue();
    }
}
