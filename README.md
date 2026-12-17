# Pocket Masjid

## Android app (recommended)

**Download: [PocketMasjid.apk](https://github.com/suhailhajaree/Azaan/raw/main/PocketMasjid.apk)** (Android 8 or newer)

Pocket Masjid (formerly Azaan) plays your masjid live on your phone.

- Waits in the background all the time and plays Musjid-un-Noor or Stanger Jamia Masjid live from Livemasjid
  the moment they broadcast: around each adhaan only (default), or everything.
- Shows each masjid's real adhaan and jamaat times from MasjidBoard Live, with the next salaah and a countdown.
- Plays on the phone, or your car / Bluetooth speaker; play/stop controls appear on the lock screen, in the car
  and on a paired watch.
- Restarts by itself after the phone reboots.
- Main screen: pick the masjid, see what's happening now, and today's times. Tap the bell next to a salaah to
  turn its adhaan on or off.
- If the masjid isn't live at salaah time, it can play the other masjid as a backup, and it tells you when a
  masjid didn't broadcast a salaah (that is the masjid's equipment or internet, not your phone).
- Listens until 10 minutes after jamaat, because some masjids (Noor) only broadcast the salaah, not the adhaan.
- Settings tab: when to play, an on/off switch and volume for each salaah, where it plays, mute, and
  background running.
- **Any masjid (1.3):** search every Livemasjid stream (masjids, Ulema and others) and keep up to 4. Masjids
  with a MasjidBoard Live screen show its exact times (paste the board link in Settings); others get calculated
  start times.
- **Set up out of the box (1.3):** a welcome page asks for each permission Android needs to keep the adhaan
  playing (notifications, background running, alarms, and on Samsung "Never sleeping"). The dashboard reminds
  you until it's done.
- Connection indicator, and a notice when a newer version is available here.

- **First start (1.4):** choose your masjids from the full list (search by name or town), then allow what
  Android needs to keep it playing.

Install: open the link on the phone, tap Download, open the file and allow "Install unknown apps" for Chrome
when asked. Open Pocket Masjid and follow the two setup steps. It installs over Azaan 1.x as an update.

Source: `android/` (Kotlin, no framework). Build: `cd android && ./gradlew assembleRelease`.

## Web version

The original installable web app is still in this folder (index.html etc.). It only works while it is open on
screen; use the Android app for always-on listening.

A small installable web app (PWA) that watches a masjid's Livemasjid broadcast and plays it
automatically: just the adhaan (default) or everything the masjid streams.

## What it plays

| Masjid | Live stream (Icecast) | Format |
|---|---|---|
| Noor | `https://relay.livemasjid.com:8443/noorstanger.mp3` (also `/noorstanger`, Ogg) | MP3 / Ogg Vorbis |
| Jaamia | `https://relay.livemasjid.com:8443/stangermasjid.mp3` (also `/stangermasjid`, Ogg) | MP3 / Ogg Vorbis |

Live detection reads Livemasjid's public Icecast status feed, `https://www.livemasjid.com/api/status-json.xsl`
(the same feed livemasjid.com's own page uses). It sends `Access-Control-Allow-Origin: *`, so **no proxy is
needed**. The app checks it every 8 seconds (about 4 KB compressed per check). For the first minute of a
broadcast it plays from `livemasjid.com:8443`, then from the relay, the same way livemasjid.com does.

## Modes

- **Adhaan only** (default): plays when the masjid goes live between 10 minutes before and 20 minutes after a
  Durban prayer time (Aladhan API, Muslim World League angles with Hanafi Asr, fetched once a day and cached).
  It stops after the time you choose (5/10/20 min, or when the broadcast ends) so a talk afterwards doesn't
  keep playing. If it has never been able to load prayer times, it plays anyway rather than miss the adhaan.
- **Everything**: plays whenever the masjid is live, like a radio app.
- **Play now**: plays the current broadcast regardless of mode (or the next one, if nothing is live).
- **Stop**: stops the current broadcast; the app plays again at the next one.

## Host it

It is static files only. Serve the `azaan-player` folder over **HTTPS** (needed for install, the service
worker and Wake Lock; `http://localhost` works for testing).

**GitHub Pages:** put the folder's contents in a repository, Settings → Pages → deploy from the branch.
The app is at `https://<you>.github.io/<repo>/`.

**Windows Server (IIS):** copy the folder into a site, add the MIME type `.webmanifest` → `application/manifest+json`,
and bind an HTTPS certificate (for example with win-acme / Let's Encrypt). Plain HTTP on a LAN address will
run the app, but it won't install or keep the screen on.

Quick local test: `cd azaan-player && python -m http.server 8000`, then open `http://localhost:8000`.

## Install on the tablet

1. Open the URL in Chrome, choose the masjid, tap **Start listening**.
2. Chrome menu → **Add to Home screen** / **Install app**.
3. Set the tablet's media volume to maximum: a web page can only set its own volume (the slider),
   not the system volume.

## Fully Kiosk Browser (always on, survives reboots)

1. Start URL: `https://<your host>/azaan-player/?autostart=1` (`autostart=1` starts without a tap, when the
   browser allows audio without one).
2. Web Content Settings → **Autoplay Videos** on (this also allows audio).
3. Device Management → **Keep Screen On** on; **Launch on Boot** on.
4. Optional: Power settings → turn the screen brightness down / screensaver off, since the screen must stay awake.
5. Android settings → Battery → exclude Fully Kiosk from battery optimisation.

## Phones and "not plugged in"

A web app can only check for a live broadcast while it is running. On Android Chrome, once the screen turns off
or the app is in the background, timers are slowed or the page is frozen, so **it can't reliably wake a phone in
your pocket to play the adhaan**. Audio that is already playing does keep going with the screen off
(lock-screen controls work). For alerts on a phone that is asleep, you need a native app with push
notifications (Livemasjid's own Android/iOS app). This app is best on a device with the screen kept on:
a tablet on charge, or Fully Kiosk.

## Running for weeks

There is one `<audio>` element and a fixed set of timers; when a broadcast ends the stream is fully released.
A stalled stream (playback position not moving) or a network drop is retried with back-off (2 s up to 30 s),
alternating between the relay and the main server. Check results never accumulate.
