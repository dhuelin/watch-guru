package com.dhuelin.dev.watchguru.security.password;

import java.util.Map;

/**
 * The mails email sign-in sends (#213), in the app's language where one
 * exists, English otherwise. Plain text: a code and why it came, or what
 * happened to the account.
 */
final class CodeMails {

    record Mail(String subject, String text) {
    }

    private record Copy(String signUpSubject, String signUpText, String resetSubject, String resetText,
                        String existsSubject, String existsText, String changedSubject, String changedText) {
    }

    private static final Map<String, Copy> COPY = Map.of(
            "en", new Copy(
                    "Your Watch Guru code: %s",
                    "Your code to finish signing up for Watch Guru is %s.\n\nIt works for 15 minutes. If you did not sign up, ignore this mail: without the code nothing happens.",
                    "Your Watch Guru code: %s",
                    "Your code to set a new Watch Guru password is %s.\n\nIt works for 15 minutes. If you did not ask for it, ignore this mail: your password stays as it is.",
                    "You already have a Watch Guru account",
                    "Someone tried to sign up for Watch Guru with this address, but it already has an account.\n\nTo get in, sign in with Apple, Google or your password. Forgot your password? Choose \"Forgot password\" on the sign-in screen.\n\nIf this was not you, ignore this mail.",
                    "A new password was set for your Watch Guru account",
                    "The password of your Watch Guru account was just set with a code sent to this address. Every other device was signed out.\n\nIf this was you, there is nothing to do.\n\nIf it was not you, somebody else can read your mail: change the password of your mail account first, then choose \"Forgot password\" on the sign-in screen to set a new one.\n\nQuestions: support@moonwiselabs.com"),
            "de", new Copy(
                    "Dein Watch-Guru-Code: %s",
                    "Dein Code, um die Registrierung bei Watch Guru abzuschließen: %s\n\nEr gilt 15 Minuten. Wenn du dich nicht registriert hast, ignoriere diese Mail: Ohne den Code passiert nichts.",
                    "Dein Watch-Guru-Code: %s",
                    "Dein Code für ein neues Watch-Guru-Passwort: %s\n\nEr gilt 15 Minuten. Wenn du ihn nicht angefordert hast, ignoriere diese Mail: Dein Passwort bleibt, wie es ist.",
                    "Du hast schon ein Watch-Guru-Konto",
                    "Jemand wollte sich mit dieser Adresse bei Watch Guru registrieren, aber es gibt schon ein Konto dafür.\n\nMelde dich mit Apple, Google oder deinem Passwort an. Passwort vergessen? Wähle auf dem Anmeldebildschirm „Passwort vergessen“.\n\nWarst du das nicht, ignoriere diese Mail.",
                    "Für dein Watch-Guru-Konto wurde ein neues Passwort gesetzt",
                    "Das Passwort deines Watch-Guru-Kontos wurde gerade mit einem Code gesetzt, der an diese Adresse ging. Alle anderen Geräte wurden abgemeldet.\n\nWarst du das, musst du nichts tun.\n\nWarst du das nicht, kann jemand anderes deine Mails lesen: Ändere zuerst das Passwort deines Mailkontos und wähle dann auf dem Anmeldebildschirm „Passwort vergessen“, um ein neues zu setzen.\n\nFragen: support@moonwiselabs.com"),
            "es", new Copy(
                    "Tu código de Watch Guru: %s",
                    "Tu código para terminar de registrarte en Watch Guru es %s.\n\nSirve durante 15 minutos. Si no te has registrado, ignora este correo: sin el código no pasa nada.",
                    "Tu código de Watch Guru: %s",
                    "Tu código para poner una contraseña nueva en Watch Guru es %s.\n\nSirve durante 15 minutos. Si no lo has pedido, ignora este correo: tu contraseña sigue igual.",
                    "Ya tienes una cuenta de Watch Guru",
                    "Alguien ha intentado registrarse en Watch Guru con esta dirección, pero ya tiene una cuenta.\n\nPara entrar, inicia sesión con Apple, Google o tu contraseña. Si no recuerdas la contraseña, elige «¿Olvidaste la contraseña?» en la pantalla de inicio de sesión.\n\nSi no has sido tú, ignora este correo.",
                    "Se ha establecido una contraseña nueva para tu cuenta de Watch Guru",
                    "La contraseña de tu cuenta de Watch Guru se acaba de establecer con un código enviado a esta dirección. Se ha cerrado la sesión en todos los demás dispositivos.\n\nSi has sido tú, no tienes que hacer nada.\n\nSi no has sido tú, otra persona puede leer tu correo: cambia primero la contraseña de tu correo y luego elige «¿Olvidaste la contraseña?» en la pantalla de inicio de sesión para poner una nueva.\n\nPreguntas: support@moonwiselabs.com"),
            "fr", new Copy(
                    "Votre code Watch Guru : %s",
                    "Votre code pour terminer votre inscription à Watch Guru : %s\n\nIl est valable 15 minutes. Si vous ne vous êtes pas inscrit, ignorez ce message : sans le code, rien ne se passe.",
                    "Votre code Watch Guru : %s",
                    "Votre code pour choisir un nouveau mot de passe Watch Guru : %s\n\nIl est valable 15 minutes. Si vous ne l'avez pas demandé, ignorez ce message : votre mot de passe ne change pas.",
                    "Vous avez déjà un compte Watch Guru",
                    "Quelqu'un a essayé de s'inscrire à Watch Guru avec cette adresse, mais elle a déjà un compte.\n\nPour entrer, connectez-vous avec Apple, Google ou votre mot de passe. Mot de passe oublié ? Choisissez « Mot de passe oublié » sur l'écran de connexion.\n\nSi ce n'était pas vous, ignorez ce message.",
                    "Un nouveau mot de passe a été défini pour votre compte Watch Guru",
                    "Le mot de passe de votre compte Watch Guru vient d'être défini avec un code envoyé à cette adresse. Tous les autres appareils ont été déconnectés.\n\nSi c'était vous, vous n'avez rien à faire.\n\nSi ce n'était pas vous, quelqu'un d'autre peut lire vos e-mails : changez d'abord le mot de passe de votre messagerie, puis choisissez « Mot de passe oublié » sur l'écran de connexion pour en définir un nouveau.\n\nQuestions : support@moonwiselabs.com"),
            "pt", new Copy(
                    "Seu código do Watch Guru: %s",
                    "Seu código para concluir o cadastro no Watch Guru é %s.\n\nEle vale por 15 minutos. Se você não se cadastrou, ignore este e-mail: sem o código, nada acontece.",
                    "Seu código do Watch Guru: %s",
                    "Seu código para criar uma nova senha do Watch Guru é %s.\n\nEle vale por 15 minutos. Se você não pediu, ignore este e-mail: sua senha continua a mesma.",
                    "Você já tem uma conta no Watch Guru",
                    "Alguém tentou se cadastrar no Watch Guru com este endereço, mas ele já tem uma conta.\n\nPara entrar, use Apple, Google ou sua senha. Se não lembra da senha, escolha \"Esqueceu a senha?\" na tela de login.\n\nSe não foi você, ignore este e-mail.",
                    "Uma nova senha foi definida para sua conta do Watch Guru",
                    "A senha da sua conta do Watch Guru acaba de ser definida com um código enviado para este endereço. Todos os outros dispositivos foram desconectados.\n\nSe foi você, não precisa fazer nada.\n\nSe não foi você, outra pessoa consegue ler seus e-mails: troque primeiro a senha do seu e-mail e depois escolha \"Esqueceu a senha?\" na tela de login para criar uma nova.\n\nDúvidas: support@moonwiselabs.com"));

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

    /** To the owner, after a password was reset with a mailed code. */
    static Mail passwordChanged(String language) {
        Copy c = copy(language);
        return new Mail(c.changedSubject(), c.changedText());
    }
}
