---
title: Jellyfin and Emby: track what you watch
description: Your Jellyfin or Emby server tells Watch Guru what you finished, and your phone knows the next episode. Free, for iPhone and Android.
lang: en
source: landing_jellyfin
---

# What you watch on Jellyfin and Emby, ticked by itself

Your own server tells Watch Guru when you finish a film or an episode, and the app on your phone knows what comes next. Watch Guru never asks for your server’s address or password, and the server need not be reachable from the internet.

## Jellyfin

1. In Jellyfin, open **Dashboard → Plugins** and install the **Webhook** plugin. Then restart Jellyfin.
2. In Watch Guru, open **Profile → Settings**, choose Jellyfin, enter your Jellyfin username and copy the webhook URL it shows. It is shown once.
3. In the plugin, choose **Add Generic Destination**, paste the URL, tick **Playback Stop** and **Send All Properties**, and save.

## Emby

1. In Watch Guru, open **Profile → Settings**, choose Emby, enter your Emby username and copy the webhook URL it shows. It is shown once.
2. In Emby, open **Settings → Notifications → Add Notification → Webhooks**, paste the URL and choose the playback events. Emby offers webhooks with Emby Premiere.

Then watch something. The connection screen in the app shows when your server last called and what came of it.

## Good to know

- **It starts now.** The server reports what you finish from this moment on. What you watched before is not brought along.
- **Only what you finish.** Stopping half-way does not count as watched.
- **Only your own viewing.** The connection belongs to the whole server, so the username tells yours from everybody else’s in the house.
- **One evening, one viewing.** If the same viewing reaches Watch Guru a second time, or you had ticked it already, it is still recorded once.
- **You can leave.** **Export my data** gives you everything as CSV files.

## And everything that is not on your server

Streaming, cinema, television: search for the title and tick it. Up Next shows the episode you are on for every series you are watching, also in a widget on the Home Screen, and Watch Guru shows which services carry a title in your country.

Watch Guru is not affiliated with Jellyfin or Emby. Last checked on 30 December 2026 against [the Webhook plugin for Jellyfin](https://github.com/jellyfin/jellyfin-plugin-webhook) and [Emby’s page on webhooks](https://emby.media/support/articles/Webhooks.html).
