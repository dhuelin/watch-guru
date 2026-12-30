import SwiftUI

/// The email and password sheet over the welcome screen (#213).
///
/// One sheet, five steps, so Back is never needed and Cancel always leaves.
/// The fields carry their content types so Passwords and iCloud Keychain can
/// fill them, suggest a strong password when signing up, offer to save it,
/// and fill the mailed code from Mail.
struct EmailSignInView: View {

    @State var model: EmailSignInModel
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focus: Field?
    @State private var asksToDiscard = false

    private enum Field { case email, password, code }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Email", text: $model.email)
                        .textContentType(.username)
                        .keyboardType(.emailAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.next)
                        .focused($focus, equals: .email)
                        // Once a code is on its way, the address it went to
                        // stays put; Cancel starts again.
                        .disabled(model.awaitsCode)

                    if model.awaitsCode {
                        TextField("6-digit code", text: $model.code)
                            .textContentType(.oneTimeCode)
                            .keyboardType(.numberPad)
                            .focused($focus, equals: .code)
                            .onChange(of: model.code) { old, _ in
                                if model.isComplete(after: old) { Task { await model.submit() } }
                            }
                    }

                    if model.step == .signIn {
                        SecureField("Password", text: $model.password)
                            .textContentType(.password)
                            .submitLabel(.go)
                            .focused($focus, equals: .password)
                    } else if model.step == .signUp || model.step == .reset {
                        SecureField(model.step == .reset ? "New password" : "Password", text: $model.password)
                            .textContentType(.newPassword)
                            .submitLabel(.go)
                            .focused($focus, equals: .password)
                    }
                } header: {
                    if let header {
                        Text(header)
                    }
                } footer: {
                    if model.step == .signUp || model.step == .reset {
                        Text("At least 8 characters.")
                    }
                }

                Section {
                    Button {
                        Task { await model.submit() }
                    } label: {
                        HStack {
                            Text(primaryLabel)
                            Spacer()
                            if model.busy {
                                ProgressView()
                                    .accessibilityLabel(Text("Loading"))
                            }
                        }
                    }
                    .disabled(!model.canSubmit)
                } footer: {
                    if let error = model.error {
                        Text(error).foregroundStyle(Color.negative)
                    } else if let notice = model.notice {
                        Text(notice)
                    }
                }

                Section {
                    links
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        // A code is good only here: closing by accident would
                        // waste it.
                        if model.awaitsCode { asksToDiscard = true } else { dismiss() }
                    }
                    // The answer may be a session already.
                    .disabled(model.busy && model.awaitsCode)
                }
            }
            .onSubmit {
                if focus == .email, model.step != .forgot {
                    focus = model.step == .signIn || model.step == .signUp ? .password : .code
                } else {
                    Task { await model.submit() }
                }
            }
            .onAppear {
                // After the sheet has risen: focus set while it is still
                // presenting is dropped.
                Task {
                    try? await Task.sleep(for: .milliseconds(450))
                    focus = model.trimmedEmail.isEmpty ? .email : .password
                }
            }
            .onChange(of: model.step) { _, step in
                focus = switch step {
                case .verify, .reset: .code
                default: model.trimmedEmail.isEmpty ? .email : .password
                }
            }
            .onChange(of: model.error) { _, error in
                if let error {
                    AccessibilityNotification.Announcement(error).post()
                }
            }
            .onChange(of: model.notice) { _, notice in
                if let notice {
                    AccessibilityNotification.Announcement(notice).post()
                }
            }
            .interactiveDismissDisabled(model.busy || model.awaitsCode)
            .alert("Discard this code?", isPresented: $asksToDiscard) {
                Button("Discard code", role: .destructive) { dismiss() }
                Button("Keep code", role: .cancel) {}
            } message: {
                Text("The code we sent works only as long as this stays open. After closing it, you need to ask for a new one.")
            }
        }
    }

    @ViewBuilder
    private var links: some View {
        switch model.step {
        case .signIn:
            Button("Forgot password?") { model.show(.forgot) }
            Button("New here? Create an account") { model.show(.signUp) }
        case .signUp:
            Button("Already have an account? Sign in") { model.show(.signIn) }
            Link("Privacy policy", destination: HelpSection.privacyPolicy)
        case .verify, .reset:
            Button {
                Task { await model.resendCode() }
            } label: {
                if model.resendIn > 0 {
                    Text("Send a new code in \(model.resendIn) s")
                        .monospacedDigit()
                } else {
                    Text("Send a new code")
                }
            }
            .disabled(!model.canResend)
        case .forgot:
            Button("Back to sign in") { model.show(.signIn) }
        }
    }

    private var title: LocalizedStringKey {
        switch model.step {
        case .signIn: "Sign in with email"
        case .signUp: "Create account"
        case .verify: "Check your email"
        case .forgot, .reset: "Reset password"
        }
    }

    private var primaryLabel: LocalizedStringKey {
        switch model.step {
        case .signIn: "Sign in"
        case .signUp: "Create account"
        case .verify: "Confirm"
        case .forgot: "Send code"
        case .reset: "Set password and sign in"
        }
    }

    private var header: String? {
        switch model.step {
        case .verify:
            String(localized: "We sent an email to \(model.trimmedEmail). Enter the 6-digit code from it within 15 minutes.")
        case .forgot:
            String(localized: "Enter your email and we'll send you a code to set a new password.")
        case .reset:
            String(localized: "If \(model.trimmedEmail) has an account, we sent it a 6-digit code.")
        default:
            nil
        }
    }
}
