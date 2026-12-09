import Foundation
import Testing
@testable import WatchGuru

/// What the profile shows as the person's identity, and how it names their
/// settings.
struct AccountIdentityTests {

    @Test("a synthetic relay address is not shown as the user's email")
    func hidesRelayAddresses() {
        #expect(AccountIdentity.visibleEmail(
            "9732794a2c0607a589e5d464f9c460d7@users.noreply.watch-guru.invalid") == nil)
        #expect(AccountIdentity.visibleEmail("someone@example.invalid") == nil)
        #expect(AccountIdentity.visibleEmail("bounce@no-reply.example.com") == nil)
    }

    @Test("an Apple Hide My Email address is not shown either")
    func hidesApplePrivateRelay() {
        #expect(AccountIdentity.visibleEmail("pkjpjp5p8z@privaterelay.appleid.com") == nil)
    }

    @Test("the server's stand-in name invites a real one")
    func placeholderName() {
        #expect(AccountIdentity.isPlaceholderName("Watch Guru user"))
        #expect(AccountIdentity.isPlaceholderName("  "))
        #expect(!AccountIdentity.isPlaceholderName("Ada"))
    }

    @Test("a typed name is trimmed, and a blank or over-long one is refused")
    func cleanName() {
        #expect(AccountIdentity.cleanName("  Ada Lovelace ") == "Ada Lovelace")
        #expect(AccountIdentity.cleanName("   ") == nil)
        #expect(AccountIdentity.cleanName(String(repeating: "x", count: 129)) == nil)
    }

    @Test("a real address is shown as it is")
    func showsRealAddresses() {
        #expect(AccountIdentity.visibleEmail("ada@example.com") == "ada@example.com")
        #expect(AccountIdentity.visibleEmail("  ada@example.com ") == "ada@example.com")
    }

    @Test("an empty address shows nothing rather than a blank line")
    func hidesEmpty() {
        #expect(AccountIdentity.visibleEmail("") == nil)
    }

    @Test("a language tag is named in the reader's language")
    func namesLanguage() {
        let name = AccountIdentity.languageName("en-US", locale: Locale(identifier: "en_US"))
        #expect(name.hasPrefix("English"))
    }

    @Test("a time zone keeps its identifier beside its name")
    func namesTimeZone() {
        let name = AccountIdentity.timeZoneName("Europe/Berlin", locale: Locale(identifier: "en_US"))
        #expect(name.contains("Europe/Berlin"))
        #expect(name != "Europe/Berlin")
    }

    @Test("an unknown time zone falls back to what the server sent")
    func unknownTimeZone() {
        #expect(AccountIdentity.timeZoneName("Mars/Olympus") == "Mars/Olympus")
    }
}
