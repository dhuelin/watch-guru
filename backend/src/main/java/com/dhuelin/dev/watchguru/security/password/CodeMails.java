package com.dhuelin.dev.watchguru.security.password;

import java.util.Map;

/**
 * The two mails email sign-in sends (#213), in the app's language where one
 * exists, English otherwise. Plain text: a code and why it came.
 */
final class CodeMails {

    record Mail(String subject, String text) {
    }

    private record Copy(String signUpSubject, String signUpText, String resetSubject, String resetText,
                        String existsSubject, String existsText) {
    }

    private static final Map<String, Copy> COPY = Map.of(
            "en", new Copy(
                    "Your Watch Guru code: %s",
                    "Your code to finish signing up for Watch Guru is %s.\n\nIt works for 15 minutes. If you did not sign up, ignore this mail: without the code nothing happens.",
                    "Your Watch Guru code: %s",
                    "Your code to set a new Watch Guru password is %s.\n\nIt works for 15 minutes. If you did not ask for it, ignore this mail: your password stays as it is.",
                    "You already have a Watch Guru account",
                    "Someone tried to sign up for Watch Guru with this address, but it already has an account.\n\nTo get in, sign in with Apple, Google or your password. Forgot your password? Choose \"Forgot password\" on the sign-in screen.\n\nIf this was not you, ignore this mail."),
            "de", new Copy(
                    "Dein Watch-Guru-Code: %s",
                    "Dein Code, um die Registrierung bei Watch Guru abzuschließen: %s\n\nEr gilt 15 Minuten. Wenn du dich nicht registriert hast, ignoriere diese Mail: Ohne den Code passiert nichts.",
                    "Dein Watch-Guru-Code: %s",
                    "Dein Code für ein neues Watch-Guru-Passwort: %s\n\nEr gilt 15 Minuten. Wenn du ihn nicht angefordert hast, ignoriere diese Mail: Dein Passwort bleibt, wie es ist.",
                    "Du hast schon ein Watch-Guru-Konto",
                    "Jemand wollte sich mit dieser Adresse bei Watch Guru registrieren, aber es gibt schon ein Konto dafür.\n\nMelde dich mit Apple, Google oder deinem Passwort an. Passwort vergessen? Wähle auf dem Anmeldebildschirm „Passwort vergessen“.\n\nWarst du das nicht, ignoriere diese Mail."),
            "es", new Copy(
                    "Tu código de Watch Guru: %s",
                    "Tu código para terminar de registrarte en Watch Guru es %s.\n\nSirve durante 15 minutos. Si no te has registrado, ignora este correo: sin el código no pasa nada.",
                    "Tu código de Watch Guru: %s",
                    "Tu código para poner una contraseña nueva en Watch Guru es %s.\n\nSirve durante 15 minutos. Si no lo has pedido, ignora este correo: tu contraseña sigue igual.",
                    "Ya tienes una cuenta de Watch Guru",
                    "Alguien ha intentado registrarse en Watch Guru con esta dirección, pero ya tiene una cuenta.\n\nPara entrar, inicia sesión con Apple, Google o tu contraseña. ¿Has olvidado la contraseña? Elige «He olvidado la contraseña» en la pantalla de inicio de sesión.\n\nSi no has sido tú, ignora este correo."),
            "fr", new Copy(
                    "Votre code Watch Guru : %s",
                    "Votre code pour terminer votre inscription à Watch Guru : %s\n\nIl est valable 15 minutes. Si vous ne vous êtes pas inscrit, ignorez ce message : sans le code, rien ne se passe.",
                    "Votre code Watch Guru : %s",
                    "Votre code pour choisir un nouveau mot de passe Watch Guru : %s\n\nIl est valable 15 minutes. Si vous ne l'avez pas demandé, ignorez ce message : votre mot de passe ne change pas.",
                    "Vous avez déjà un compte Watch Guru",
                    "Quelqu'un a essayé de s'inscrire à Watch Guru avec cette adresse, mais elle a déjà un compte.\n\nPour entrer, connectez-vous avec Apple, Google ou votre mot de passe. Mot de passe oublié ? Choisissez « Mot de passe oublié » sur l'écran de connexion.\n\nSi ce n'était pas vous, ignorez ce message."),
            "pt", new Copy(
                    "Seu código do Watch Guru: %s",
                    "Seu código para concluir o cadastro no Watch Guru é %s.\n\nEle vale por 15 minutos. Se você não se cadastrou, ignore este e-mail: sem o código, nada acontece.",
                    "Seu código do Watch Guru: %s",
                    "Seu código para criar uma nova senha do Watch Guru é %s.\n\nEle vale por 15 minutos. Se você não pediu, ignore este e-mail: sua senha continua a mesma.",
                    "Você já tem uma conta no Watch Guru",
                    "Alguém tentou se cadastrar no Watch Guru com este endereço, mas ele já tem uma conta.\n\nPara entrar, use Apple, Google ou sua senha. Esqueceu a senha? Escolha \"Esqueci a senha\" na tela de login.\n\nSe não foi você, ignore este e-mail."));

    private CodeMails() {
    }

    private static Copy copy(String language) {
        return COPY.getOrDefault(language == null ? "en" : language, COPY.get("en"));
    }

    static Mail signUp(String language, String code) {
        Copy c = copy(language);
        return new Mail(c.signUpSubject().formatted(code), c.signUpText().formatted(code));
    }

    static Mail reset(String language, String code) {
        Copy c = copy(language);
        return new Mail(c.resetSubject().formatted(code), c.resetText().formatted(code));
    }

    static Mail alreadyRegistered(String language) {
        Copy c = copy(language);
        return new Mail(c.existsSubject(), c.existsText());
    }
}
