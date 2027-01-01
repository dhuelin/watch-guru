# Play Store listing

Everything the Play Console asks for that can be written down in advance, so
the console session is copy-and-paste rather than composition.

Screenshots are in [`store/screenshots/`](store/screenshots/README.md), taken
off the running app on an emulator. The App Store's equivalent of this page is
[`APP-STORE-LISTING.md`](APP-STORE-LISTING.md). The concept render in
`docs/brand/promo.jpg` is not a screenshot and must not be submitted as one.

## Graphics

| Asset | File | Spec |
|---|---|---|
| App icon | `docs/brand/play-icon-512.png` | 512×512 PNG. Full-bleed, square corners — Play rounds it itself. |
| Feature graphic | `docs/brand/play-feature-graphic.png` | 1024×500 PNG, no alpha. |
| Phone screenshots | `docs/store/screenshots/framed/android-phone/*.png` | 2–8, 16:9 or 9:16, min 320px. Six at 1080×1920, captioned; uncaptioned in `raw/`. |

The icon and feature graphic are regenerated from the artwork by:

```bash
python3 tools/make-store-graphics.py          # rewrite
python3 tools/make-store-graphics.py --check  # fail if drifted
```

The same texts for both stores, per locale, are in
[`store/listing.json`](store/listing.json) for translating or uploading by
tool; keep the two in step when either changes.

## Store listing — English

**App name** (30 max)

```
Watch Guru
```

**Short description** (80 max)

```
Track every film and episode you watch, and always know what to start next.
```

**Full description** (4000 max)

```
Watch Guru remembers what you have watched, so you do not have to.

What have I already seen, which episode am I on, and what should I watch
next? Watch Guru answers all three in one place, across every service you use,
because your progress lives with you rather than with whichever app played the
episode.

WHAT IT DOES

• Mark a film or an episode watched in one tap, from the title screen or the
  home-screen widget.
• Up Next — the exact episode you are on for every series you have started,
  without you having to remember a season number.
• Your library, by status: Watching, Watchlist, Watched, On hold,
  Dropped.
• Rate what you have seen and keep a history you can filter, search and edit.
• Statistics and streaks: what you watched this month, your longest run of
  days, how your viewing has changed.

WHERE TO WATCH

See which streaming services carry a title in your country, for subscription,
rental, purchase, free or ad-supported viewing. Tell Watch Guru which services
you already pay for and those are listed first — nothing is ever hidden, so
you still see a title the week before it arrives on your service.

BRING YOUR HISTORY WITH YOU

• Connect Plex, Jellyfin or Emby, and what you finish there is recorded here.
• Connect Trakt and your existing history comes across, along with anything
  scrobbled by the many other apps that already write to it.
• Import a viewing history from a CSV file.

WATCH WITH FRIENDS

• Follow friends and see what they watched lately, only if they choose to
  share it.
• Recommend a film or series to your followers with a short note.
• Take a quiz on a famous series or film, or write your own for others to
  take.
• Friends is optional. Sharing what you watch stays off until you turn it on,
  and you can block or report anyone.

BUILT PROPERLY

• A real home-screen widget that marks an episode watched without opening the
  app.
• Works offline — changes you make are queued and replayed when you are back.
• Material 3 throughout, with dynamic color on Android 12 and later.
• English, German, Spanish, French and Portuguese.
• Free, with one small banner ad. Basic usage statistics help improve the
  app, with no titles or searches attached. What you watch is never used for
  ads. Delete your account, and everything in it, from inside the app.

Catalog data from TMDB. Watch Guru is not endorsed or certified by TMDB.
```

## Store listing — German

**App name**

```
Watch Guru
```

**Short description** (80 max)

```
Behalte jeden Film und jede Folge im Blick – und weiß, was als Nächstes kommt.
```

**Full description**

```
Watch Guru merkt sich, was du gesehen hast – damit du es nicht musst.

Was habe ich schon gesehen, bei welcher Folge bin ich, und was schaue ich als
Nächstes? Watch Guru beantwortet alle drei Fragen an einem Ort und über alle
Dienste hinweg, weil dein Fortschritt dir gehört und nicht der App, die die
Folge gerade abgespielt hat.

WAS DIE APP KANN

• Film oder Folge mit einem Tippen als gesehen markieren – im Titel oder
  direkt im Widget auf dem Startbildschirm.
• Als Nächstes: genau die Folge, bei der du stehen geblieben bist, für jede
  begonnene Serie – ohne dass du dir eine Staffelnummer merken musst.
• Deine Bibliothek nach Status: Am Schauen, Merkliste, Gesehen, Pausiert,
  Abgebrochen.
• Bewerte, was du gesehen hast, und führe einen Verlauf, den du filtern,
  durchsuchen und bearbeiten kannst.
• Statistiken und Tage in Folge: was du diesen Monat gesehen hast, dein
  Rekord, wie sich dein Sehverhalten verändert.

WO LÄUFT ES

Sieh, welche Streamingdienste einen Titel in deinem Land anbieten – im Abo,
zur Leihe, zum Kauf, kostenlos oder werbefinanziert. Sag Watch Guru, welche
Dienste du bereits bezahlst, und sie stehen oben. Nichts wird ausgeblendet:
Du siehst einen Titel auch in der Woche, bevor er bei deinem Dienst erscheint.

BRING DEINEN VERLAUF MIT

• Verbinde Plex, Jellyfin oder Emby – was du dort zu Ende siehst, landet hier.
• Verbinde Trakt, und dein bestehender Verlauf kommt mit, samt allem, was die
  vielen anderen Apps dorthin schreiben.
• Importiere einen Verlauf aus einer CSV-Datei.

MIT FREUNDEN

• Folge Freunden und sieh, was sie zuletzt geschaut haben – nur wenn sie es
  teilen.
• Empfiehl deinen Followern einen Film oder eine Serie mit einer kurzen Notiz.
• Mach ein Quiz zu bekannten Serien und Filmen oder schreib selbst eins für
  andere.
• Freunde ist freiwillig. Teilen, was du schaust, bleibt aus, bis du es
  einschaltest, und du kannst jede Person blockieren oder melden.

ORDENTLICH GEBAUT

• Ein echtes Widget, das eine Folge als gesehen markiert, ohne die App zu
  öffnen.
• Funktioniert offline – Änderungen werden gespeichert und später übertragen.
• Durchgehend Material 3, mit dynamischen Farben ab Android 12.
• Deutsch, Englisch, Spanisch, Französisch und Portugiesisch.
• Kostenlos, mit einem kleinen Werbebanner. Einfache Nutzungsstatistiken
  helfen, die App zu verbessern, ohne Titel oder Suchbegriffe. Was du schaust,
  wird nie für Werbung genutzt. Dein Konto und alles darin löschst du in der
  App.

Katalogdaten von TMDB. Watch Guru wird von TMDB weder unterstützt noch
zertifiziert.
```

## Store listing — Spanish

Play locale `es-ES`. Paragraphs are on one line each so they paste as paragraphs.

**App name**

```
Watch Guru
```

**Short description** (80 max)

```
Registra cada película y episodio que ves y sabe siempre qué ver después.
```

**Full description**

```
Watch Guru recuerda lo que has visto para que tú no tengas que hacerlo.

¿Qué he visto ya, en qué episodio voy y qué veo ahora? Watch Guru responde a las tres preguntas en un solo lugar y con todos los servicios que usas, porque tu progreso es tuyo y no de la app que reprodujo el episodio.

QUÉ HACE

• Marca una película o un episodio como visto con un toque, desde la ficha del título o desde el widget de la pantalla de inicio.
• A continuación: el episodio exacto por el que vas en cada serie que has empezado, sin tener que recordar el número de temporada.
• Tu biblioteca por estado: Viendo, Pendientes, Visto, En pausa, Abandonado.
• Puntúa lo que has visto y lleva un historial que puedes filtrar, buscar y editar.
• Estadísticas y rachas: lo que has visto este mes, tu racha de días más larga y cómo ha cambiado lo que ves.

DÓNDE VERLO

Mira qué plataformas de streaming tienen un título en tu país: por suscripción, alquiler, compra, gratis o con anuncios. Dile a Watch Guru qué servicios ya pagas y aparecerán primero. Nunca se oculta nada, así que ves un título incluso la semana antes de que llegue a tu servicio.

TRAE TU HISTORIAL

• Conecta Plex, Jellyfin o Emby, y lo que termines allí quedará registrado aquí.
• Conecta Trakt y tu historial viene contigo, junto con todo lo que registran en él muchas otras apps.
• Importa un historial desde un archivo CSV.

CON AMIGOS

• Sigue a tus amigos y mira lo que han visto últimamente, solo si deciden compartirlo.
• Recomienda una película o una serie a tus seguidores con una nota breve.
• Haz un quiz sobre una serie o película famosa, o crea el tuyo para que lo hagan otros.
• La sección Amigos es opcional. Compartir lo que ves está desactivado hasta que lo actives, y puedes bloquear o denunciar a cualquiera.

BIEN HECHA

• Un widget de verdad que marca un episodio como visto sin abrir la app.
• Funciona sin conexión: tus cambios se guardan y se envían cuando vuelves a estar en línea.
• Material 3 en toda la app, con colores dinámicos desde Android 12.
• En español, inglés, alemán, francés y portugués.
• Gratis, con un pequeño banner de publicidad. Unas estadísticas básicas de uso ayudan a mejorar la app, sin títulos ni búsquedas. Lo que ves nunca se usa para publicidad. Puedes borrar tu cuenta, y todo lo que contiene, desde la propia app.

Datos del catálogo de TMDB. Watch Guru no está respaldada ni certificada por TMDB.
```

## Store listing — French

Play locale `fr-FR`. Paragraphs are on one line each so they paste as paragraphs.

**App name**

```
Watch Guru
```

**Short description** (80 max)

```
Suivez chaque film et épisode regardé, et sachez toujours quoi voir ensuite.
```

**Full description**

```
Watch Guru se souvient de ce que vous avez regardé, pour que vous n'ayez pas à le faire.

Qu'ai-je déjà vu, à quel épisode en suis-je, et que regarder ensuite ? Watch Guru répond aux trois questions au même endroit, quels que soient vos services, parce que votre progression vous appartient, et non à l'app qui a lu l'épisode.

CE QU'ELLE FAIT

• Marquez un film ou un épisode comme vu d'un seul geste, depuis la fiche du titre ou le widget de l'écran d'accueil.
• À suivre : l'épisode exact où vous en êtes, pour chaque série commencée, sans avoir à retenir le numéro de saison.
• Votre bibliothèque par statut : En cours, À voir, Vu, En pause, Abandonné.
• Notez ce que vous avez vu et gardez un historique que vous pouvez filtrer, rechercher et modifier.
• Statistiques et jours d'affilée : ce que vous avez regardé ce mois-ci, votre plus longue suite de jours, l'évolution de vos habitudes.

OÙ REGARDER

Voyez quelles plateformes de streaming proposent un titre dans votre pays : abonnement, location, achat, gratuit ou avec publicité. Indiquez à Watch Guru les services auxquels vous êtes déjà abonné, et ils s'affichent en premier. Rien n'est jamais masqué : vous voyez un titre même la semaine avant son arrivée sur votre service.

APPORTEZ VOTRE HISTORIQUE

• Connectez Plex, Jellyfin ou Emby : ce que vous y terminez est enregistré ici.
• Connectez Trakt et votre historique vous suit, avec tout ce que les nombreuses autres apps y enregistrent déjà.
• Importez un historique depuis un fichier CSV.

AVEC VOS AMIS

• Suivez vos amis et voyez ce qu'ils ont regardé récemment, seulement s'ils choisissent de le partager.
• Recommandez un film ou une série à vos abonnés avec un petit mot.
• Faites un quiz sur une série ou un film célèbre, ou créez le vôtre pour les autres.
• La section Amis est facultative. Le partage de ce que vous regardez reste désactivé jusqu'à ce que vous l'activiez, et vous pouvez bloquer ou signaler n'importe qui.

BIEN CONÇUE

• Un vrai widget qui marque un épisode comme vu sans ouvrir l'app.
• Fonctionne hors connexion : vos modifications sont mises en attente et envoyées dès votre retour en ligne.
• Material 3 partout, avec les couleurs dynamiques à partir d'Android 12.
• En français, anglais, allemand, espagnol et portugais.
• Gratuite, avec une petite bannière publicitaire. Des statistiques d'utilisation de base aident à améliorer l'app, sans titres ni recherches. Ce que vous regardez n'est jamais utilisé pour la publicité. Supprimez votre compte, et tout son contenu, depuis l'app.

Données du catalogue fournies par TMDB. Watch Guru n'est ni approuvée ni certifiée par TMDB.
```

## Store listing — Portuguese (Brazil)

Play locale `pt-BR`. Paragraphs are on one line each so they paste as paragraphs.

**App name**

```
Watch Guru
```

**Short description** (80 max)

```
Acompanhe cada filme e episódio que você assiste e saiba o que ver a seguir.
```

**Full description**

```
O Watch Guru lembra o que você já assistiu, para você não precisar lembrar.

O que eu já vi, em qual episódio estou e o que assisto agora? O Watch Guru responde às três perguntas em um só lugar, em todos os serviços que você usa, porque o seu progresso é seu, e não do app que reproduziu o episódio.

O QUE ELE FAZ

• Marque um filme ou episódio como assistido com um toque, na tela do título ou no widget da tela de início.
• A seguir: o episódio exato em que você está em cada série que começou, sem precisar lembrar o número da temporada.
• Sua biblioteca por status: Assistindo, Quero ver, Assistido, Pausado, Abandonado.
• Avalie o que você assistiu e mantenha um histórico que você pode filtrar, pesquisar e editar.
• Estatísticas e sequências: o que você assistiu neste mês, sua maior sequência de dias e como seus hábitos mudaram.

ONDE ASSISTIR

Veja quais serviços de streaming têm um título no seu país: por assinatura, aluguel, compra, grátis ou com anúncios. Diga ao Watch Guru quais serviços você já assina e eles aparecem primeiro. Nada fica escondido: você vê um título até na semana antes de ele chegar ao seu serviço.

TRAGA SEU HISTÓRICO

• Conecte Plex, Jellyfin ou Emby, e o que você terminar lá fica registrado aqui.
• Conecte o Trakt e seu histórico vem junto, com tudo o que muitos outros apps já registram nele.
• Importe um histórico de um arquivo CSV.

COM AMIGOS

• Siga seus amigos e veja o que eles assistiram recentemente, só se eles quiserem compartilhar.
• Recomende um filme ou uma série para seus seguidores com uma nota curta.
• Faça um quiz sobre uma série ou filme famoso, ou crie o seu para outras pessoas.
• A seção Amigos é opcional. Compartilhar o que você assiste fica desligado até você ativar, e você pode bloquear ou denunciar qualquer pessoa.

BEM FEITO

• Um widget de verdade que marca um episódio como assistido sem abrir o app.
• Funciona offline: suas alterações ficam guardadas e são enviadas quando você volta a ficar online.
• Material 3 em todo o app, com cores dinâmicas a partir do Android 12.
• Em português, inglês, alemão, espanhol e francês.
• Grátis, com um pequeno banner de anúncio. Estatísticas básicas de uso ajudam a melhorar o app, sem títulos nem pesquisas. O que você assiste nunca é usado para anúncios. Exclua sua conta, e tudo o que há nela, dentro do próprio app.

Dados do catálogo fornecidos pelo TMDB. O Watch Guru não é endossado nem certificado pelo TMDB.
```

## The account these are for

Settled in the Play Console, and repeated here because three of them have to
match something else and it is easier to check against one list.

| Field | Value | Must match |
|---|---|---|
| Account type | Personal | The 12-tester rule applies; see the last section |
| Developer account ID | `6294338939560110494` | Public once an app ships; it is the `id` in the store's developer URL |
| Developer name | `Huelin.dev` | The operator named in [`PRIVACY.md`](PRIVACY.md) |
| Account owner | `support@huelin.dev` | The Google account the Play account and the OAuth consent screen belong to; stays on this address |
| Website | `https://huelin.dev` | — |
| Package name | `dev.huelin.watchguru` | `applicationId`, the Android OAuth client, and the Play upload step |

## Required URLs

| Field | Value |
|---|---|
| Privacy policy | `https://watchguru.moonwiselabs.com/privacy`, served by `website/` (#99) from `docs/PRIVACY.md`. The old `https://dhuelin.github.io/watch-guru/PRIVACY.html` forwards there while GitHub Pages stays on. |
| Account deletion | The same page's **Deleting your account and your data** section. Play accepts an anchor on the privacy policy when deletion is also available in-app, which it is. |
| Support email | `support@moonwiselabs.com` — shown publicly on the listing, and the same address the privacy policy gives. The Moonwise Labs address since December 2026; the Play account itself stays on `support@huelin.dev`. |

## Data safety — answers for the form

Derived from what the backend actually stores, not from a template. Sources:
`AppUser` (including `authSubject`, the provider's account id),
`WatchlistItem`, `WatchEvent`, `EpisodeWatch`, `DeviceToken`,
`LinkedStreamingAccount`, the Friends tables from V13 (`social_profile`,
`follow`, `user_block`, `user_report`, `recommendation` from V15, and `quiz`, `quiz_question`, `quiz_attempt` from V16), `TitleController.search` / `CatalogService.search`
for search, and the Android dependency list in
`android/app/build.gradle.kts`,
Google's own disclosure for the Mobile Ads SDK and its consent tool
(<https://developers.google.com/admob/android/privacy/play-data-disclosure>),
which the app has carried since ads were added ([ADS.md](ADS.md)), and
Google's disclosure for Google Analytics for Firebase
(<https://support.google.com/analytics/answer/11582702>), added in
[ANALYTICS.md](ANALYTICS.md). Compare those pages again whenever either SDK is
updated.

Crash reports (#326) add one row, **Crash logs** (collected, not shared,
optional); everything else Crashlytics sends (device model, OS, the Firebase
installation id) was already declared. Analytics changed no answer below, only the reasons: every type it collects
(app interactions, the app-instance id, approximate location from the IP
address) was already declared, for Analytics among other purposes, because of
the ads SDK. Firebase processes it on Watch Guru's behalf, so it is collected,
not shared.

**Does your app collect or share any of the required user data types?** Yes,
collects. **Shares:** yes, the ad rows below, which Google's ads SDK collects
on the device and sends to Google. Nothing from the account is shared.

| Category → type | Collected | Shared | Required | Ephemeral | Purpose |
|---|---|---|---|---|---|
| Personal info → Name | Yes | No | Required | No | App functionality, Account management (the sign-in name; and, only for people who join Friends, the name they choose to show other users) |
| Personal info → Email address | Yes | No | Required | No | Account management |
| Personal info → User IDs | Yes | No | Required | No | Account management (the Google account id behind the sign-in, and the backend's own account id) |
| App activity → Other user-generated content | Yes | No | Required | No | App functionality (the watchlist, history and ratings *are* the app; for people who join Friends, their @handle, follows, blocks, the titles and notes they recommend to followers, the quizzes they write, the reports they file, and what they watch if they turn on sharing; for everybody, the score of their first go at a quiz) |
| App activity → In-app search history | Yes | No | Required | **Yes** | App functionality. Search terms pass through the backend to TMDB. They are kept only in a 60-second in-memory cache keyed by the query, never linked to the account or written to disk |
| App activity → App interactions | Yes | **Yes** | Required | No | Advertising or marketing; Analytics; Fraud prevention, security, and compliance (Google's ads SDK: ads shown and tapped, app launches. Analytics: Google Analytics for Firebase, screens opened and a few counted actions, with no title, search or account attached) |
| Device or other IDs | Yes | **Yes** | Required | No | Advertising or marketing; Analytics; App functionality; Fraud prevention, security, and compliance (Google's ads SDK: the advertising ID and the app set ID. Analytics: Firebase's app-instance id; it does not collect the advertising ID. App functionality: Crashlytics' installation id and the notification address, the same id). See below for the push token |
| Location → Approximate location | Yes | **Yes** | Required | No | Advertising or marketing; Analytics; Fraud prevention, security, and compliance (Google's ads SDK and Google Analytics for Firebase estimate it from the IP address. The app's own country is a setting, not a location reading: seeded once from the device's locale, changeable in Profile) |
| App info and performance → Diagnostics | Yes | **Yes** | Required | No | Analytics; App functionality; Fraud prevention, security, and compliance (Google's ads SDK; Crashlytics: device state with a crash report) |
| App info and performance → Crash logs | Yes | No | **Optional** | No | Analytics; App functionality (Firebase Crashlytics, #326: crash and unexpected-server-answer reports, not linked to the account; the user can turn them off in Settings) |
| App info and performance → Other app performance data | Yes | **Yes** | Required | No | Analytics; Fraud prevention, security, and compliance (Google's ads SDK: how ads load and perform) |
| Location → Precise location | No | — | — | — | Never requested |
| Financial, Health, Messages, Photos, Contacts, Files, Calendar, Audio | No | — | — | — | None are requested or received |

**Friends does not make anything "shared".** Play counts as sharing a transfer
to a third party, and excludes a transfer the user starts and expects: a name
and @handle that a user chose to show other users of the same app, under a
visibility setting they picked, is that. So is what a user watches, shown to
their followers only after they switch sharing on. Nothing goes to
another company.

**The ad rows are Required, not Optional.** Declining consent in the EEA, UK
or Switzerland turns off personalisation, not data collection: Google still
serves limited ads and processes the IP address, interactions and diagnostics
to deliver them and to prevent fraud. Only uninstalling stops it.

**Device or other IDs and the push token.** From the first build with
notifications (#422), the app registers its Firebase installation id with the
backend, linked to the account: only while notifications are on, deleted when
they are switched off or the user signs out. That is **App functionality**,
which the row above already declares for Crashlytics, so the form does not
change.

**Ads and Advertising ID declarations** (Policy → App content): **Contains
ads: Yes**. **Advertising ID: Yes**, used by the Google Mobile Ads SDK, for
**Advertising or marketing**, **Analytics** and **Fraud prevention, security
and compliance**. The SDK adds the `AD_ID` permission to the manifest itself.

The same answers, in the format Play's Data safety import takes, were kept
outside the repository with the rest of the Play Console work. One trap in
that file: `PSL_HAS_OUTSIDE_APP_ACCOUNTS` must stay blank or the import fails.

**Security practices**

- Data is encrypted in transit: **yes** (HTTPS; cleartext is permitted only for
  `10.0.2.2`, the emulator's host loopback, in debug builds — see
  `network_security_config.xml`).
- Users can request that data be deleted: **yes** — in-app, Settings → Delete
  account, which is immediate and irreversible.
- Committed to the Play Families Policy: not applicable; the app is not
  directed at children.
- Independent security review: **no**. Do not claim one.

## Content rating questionnaire

Category: **All Other App Types** (a tracker, not a media player: it plays
nothing). No violence, no sexual content, no profanity, no
gambling, no sharing of location, no digital purchases.

**Users interact: Yes**, since Friends (#90). People can find, follow and be
followed by other users, who see each other's chosen name and @handle, and can
recommend a title to their own followers with a short note (200 characters,
filtered, reportable), and write multiple-choice quizzes about a title that
everybody in Friends can take (filtered, no links, reportable, removable by a
moderator), and like what people they follow watched. There is no chat and no messaging; besides the name and handle,
those notes and quizzes are the only things a user writes that another user
sees. Answer the "can users interact or exchange content"
questions **yes**, and the "shares location" one **no**.

The questionnaire as submitted on 2026-12-09 (category **All Other App
Types**): downloaded content with ratings-relevant material **no**; users
interact **yes**; user-generated content is the primary content **no**;
public sharing of nudity or graphic violence permitted **no**; users can be
blocked **yes** and reported **yes**; **chat moderation no** (there is no
chat; the Dec 6 answer said yes and was corrected); interactions limited to
invited friends **no**; online content **no**; age-restricted products,
precise location, digital purchases, cash rewards, web browser, news or
education **no**. Result: 3+ / PEGI 3 / USK 0 / ESRB Everyone, with "Users
Interact". Moderation, reporting
and blocking are described in [`MODERATION.md`](MODERATION.md). Submit the
questionnaire again whenever a feature changes one of these answers: the
rating certificate is tied to them.

Open point: the app shows film and TV artwork and descriptions from TMDB,
which can include mature titles. IARC's "online content" question ("content
that isn't part of the initial app download") arguably covers that, but it
has been answered **no** since Dec 1; answering yes adds follow-up questions
and may raise the rating. Decide before the production release.

## From nothing to an internal test

In order. Later steps genuinely depend on earlier ones, and two of the
dependencies are not obvious until they bite — both are flagged below.

### 1. The address, before anything else

`support@huelin.dev` (the Play account's Google account) has to actually
receive mail. Any host, or a forwarder; Google sends a verification code there
and the account cannot be created without it. It was also the public support
address on the listing and in the privacy policy until December 2026; that is
now `support@moonwiselabs.com`, and the Google account stays here.

### 2. The Google account

Create a Google Account **using that existing address** rather than a new
Gmail. Account *type* on Play (personal vs organization) is a separate
question and is unaffected by this: a personal developer account can be owned
by a Google account at a custom domain, with no company anywhere.

Turn on two-factor authentication and save the recovery codes before going
further. This account owns the app, the owner's email address cannot be
changed afterwards, and moving the app to another account later is a reviewed
transfer request, not a setting.

### 3. The developer account

`play.google.com/console/signup`, personal, $25 once. Then three separate
verifications, in Google's order, each gating the next:

1. **Device verification.** A personal account created since early 2024 has
   to prove it can reach a real Android phone. Start the task from the Play
   Console web home page, scan the QR code to install the Play Console mobile
   app, sign in there **as the account owner** and tap Verify. If the
   developer account does not appear in the app, it is almost always the wrong
   Google account.
2. **Phone number.**
3. **Identity**, with a government document. This one can take days, which is
   why the whole of step 3 is worth starting before anything else is ready.

> **It has to be a physical phone**: non-rooted, Android 10 or later. An
> emulator will not do, which is the one place in this runbook where an
> emulator is not a substitute. A borrowed one is fine — the device is needed
> for this step only and never again, and a single phone can verify several
> accounts. If no phone is to hand, everything in steps 4 to 7 can be done
> first; only step 8 onwards is actually blocked.

> Google will never ask for your password, ask you to add an unknown user to
> the developer account, or start an email or chat thread about an "emergency
> verification" or "compliance check". Anything that does is a scam aimed
> precisely at people at this stage of setup.

### 4. Publish the privacy policy

[`PRIVACY.md`](PRIVACY.md) names the operator as Moonwise Labs, also known as
`Huelin.dev`, which must match the developer name Google verified, and is published by `website/` at
<https://watchguru.moonwiselabs.com/privacy> (#99). Both the Play listing and the
OAuth consent screen want it, so it has to exist before either.

### 5. The upload key

Before Google Cloud, not after: the Android OAuth client in the next step
needs this key's fingerprint, so making the key first saves a return trip.

```bash
keytool -genkeypair -v -keystore release.jks \
  -keyalg RSA -keysize 4096 -validity 10000 -alias watchguru

# The fingerprint step 6 asks for
keytool -list -v -keystore release.jks -alias watchguru | grep SHA1

# Linux. On macOS: base64 -i release.jks | tr -d '\n'
base64 -w0 release.jks
```

Put the base64 and the three passwords on the `android-release` environment as
`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`
and `ANDROID_KEY_PASSWORD`. The environment is at **Settings → Environments**
in this repository, and has to be created if it is not there yet.

Keep `release.jks` somewhere you will still have it in a year. Under Play App
Signing, losing it is recoverable — Google holds the key that actually signs
what users install — but it is a support request, not an afternoon.

### 6. Google Cloud, for sign-in

In a project under the **same** Google account that owns the Play account:

- **OAuth consent screen** — external, app name `Watch Guru`, support email
  `support@huelin.dev` (the consent screen only accepts the account's own
  address), the privacy policy URL from step 4, developer contact
  `support@moonwiselabs.com`. The scopes are the basic profile ones, so this needs
  no Google review.
- **A Web client.** Its id is `GOOGLE_WEB_CLIENT_ID`, and the same value goes
  in the backend's `WATCH_GURU_AUTH_AUDIENCES`. Credential Manager mints an ID
  token whose audience is the *web* client, which is why the Android client is
  not the one to use here. It needs no redirect URI.
- **An Android client**, package `dev.huelin.watchguru`, with the SHA-1 from
  step 5. Nothing reads its id; it exists so that Google will accept a request
  from this package signed with that key.

> **Trap 1.** The Android client needs the SHA-1 of the certificate the
> installed app is actually signed with — which, under Play App Signing, is
> *not* the upload key. Google re-signs with a key you only see after the
> first bundle is uploaded (Play Console → Test and release → App integrity).
> So sign-in fails for every tester until you come back and add that second
> SHA-1 alongside the upload key's. It is not a code problem and it produces
> no useful error.

### 7. The backend

The six steps in [`DEPLOYMENT.md`](DEPLOYMENT.md#first-time-setup), ending
with `ANDROID_API_BASE_URL` set on the `android-release` environment. Nothing
below works without this: the app signs in against the backend, and a build
pointed at the placeholder domain installs and then does nothing.

### 8. Create the app and upload the first bundle by hand

Play Console → Create app. Name `Watch Guru`, package
`dev.huelin.watchguru`, free, app not game.

The first bundle has to go through the console by hand — the API can upload to
a track but cannot bring an app into existence. Get one by pushing a release
tag ([`DEPLOYMENT.md`](DEPLOYMENT.md#releasing)) and downloading
`watch-guru-<version>-<versionCode>.aab` from that release's page. Afterwards `PLAY_SERVICE_ACCOUNT_JSON` on
the `android-release` environment makes the workflow do it.

### 9. The console's own checklist

Store listing from this document, the two graphics from `docs/brand/`, the
six phone screenshots from `docs/store/screenshots/framed/android-phone/`, Data
safety from the table above, content rating, target audience, ads declaration
(**contains ads: yes**) and advertising ID declaration (see Data safety), and
the privacy policy URL.

> **Trap 2.** **App access.** The app is useless without signing in, so Google
> asks how its reviewers get past that. Answer it: either give them
> instructions saying any Google account works, or provide a test account. An
> unanswered App access section holds up review, and a wrong answer gets the
> build rejected for something that is not a defect.

### 10. Internal testing, then the 14 days

Internal testing reaches testers in minutes and needs no review — the right
place for a build nobody has run. Then closed testing: **12 testers opted in
for 14 continuous days** before you can apply for production. Recruiting
twelve people with Google accounts who will stay opted in is usually the real
bottleneck, so start asking now rather than on day one.

## Still blocking, whatever else is done

Both apps have now run on an emulator and a simulator against a local backend
([#35](https://github.com/dhuelin/watch-guru/issues/35)), and the screenshots
came off those runs. What has still never happened is a sign-in against real
Apple or Google accounts and a real deployed backend: that waits on steps 6
and 7, and the first internal-test build is where it will be proven.

And one that is nobody's fault: a personal developer account registered now
cannot reach production until it has run a closed test with 12 testers opted
in for 14 continuous days. Internal testing is available immediately, and is
where this should go first regardless.
