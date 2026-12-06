# Sakina + Behemoth

Two apps in one install for Fire TV (Fire OS 6 or newer; not Vega OS) and Android TV (7.1 or newer).

- **Sakina · سكينة** – a home screen in English and Arabic: clock, Hijri date, local weather, prayer times, adhan, a
  reminder 10 minutes before each prayer, and only the apps you add. When idle it can show weather, stocks, crypto and
  news headlines.
- **Behemoth** – an IPTV player. It comes with no channels, movies or subscriptions; add your own playlist or login.

**Download:** https://github.com/KalloudaR/sakina-behemoth/releases/latest/download/Sakina-Behemoth.apk · Downloader code **9130368**

Installing over Behemoth keeps its settings. If you already have the separate Sakina app, uninstall that one so the adhan
does not play twice. On Fire TV, the Amazon home screen keeps the Home button.

## What Sakina connects to

To find your approximate location it asks ipwho.is, geojs.io and ipapi.co, which see your IP address. Weather and city
search come from open-meteo.com. Stocks (Yahoo Finance, or CNBC), crypto (CoinGecko, or Coinbase) and news (BBC, Al Jazeera
or NPR) are off until you turn them on in Settings; nothing is asked of those services before that. There are no ads
and no tracking. Behemoth connects to the provider you enter, and to
themoviedb.org only if you add your own key. If you choose a Free channels list in Playlist settings, it loads that list
from GitHub (raw.githubusercontent.com, the Free-TV/IPTV project) and its TV guide from epgshare01.online. Every 6 hours or so the app also asks GitHub (api.github.com) whether a
newer version is out, and asks you before installing it.

## Building

JDK 17 and Android SDK 34 are needed. Put `sdk.dir=...` in `local.properties`, then run `./gradlew :app:assembleRelease`.
`app` is Behemoth and `sakina` is Sakina. Releases are signed with a private copy of a debug key, so your own build will
not install over a release.

## License

Copyright (C) 2026 KalloudaR. This program is free software: you can redistribute it and/or modify it under the terms of
the GNU General Public License, version 3. It comes with no warranty. See [LICENSE](LICENSE) and
[THIRD-PARTY.md](THIRD-PARTY.md).
