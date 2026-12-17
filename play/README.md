# Pocket Masjid on Google Play: everything to copy in

Work through Play Console (play.google.com/console) top to bottom. Every answer is below.

## Files

| What | File | Play Console |
|---|---|---|
| App bundle | `PocketMasjid-play.aab` (sent separately; built with `./gradlew bundlePlayRelease`) | Testing › Closed testing › Create release |
| App icon 512 × 512 | `play/graphics/icon-512.png` | Store listing › Graphics |
| Feature graphic 1024 × 500 | `play/graphics/feature-graphic.png` | Store listing › Graphics |
| Phone screenshots 1080 × 1920 | `play/graphics/1-live.png` … `5-settings.png` | Store listing › Phone screenshots |
| Privacy policy | https://github.com/suhailhajaree/Azaan/blob/main/PRIVACY.md | App content › Privacy policy |

If GitHub Pages is on for the repository, `https://suhailhajaree.github.io/Azaan/privacy.html` is the same policy as a plain web page.

## 1. Create the app

- App name: **Pocket Masjid**
- Default language: English (United Kingdom) or English (United States)
- App or game: **App**
- Free or paid: **Free** (a free app can never become paid later; paid can become free)
- Package name (set by the bundle): `app.azaan.player`. Users never see it; it can't be changed after the first upload.

## 2. App signing

Choose **Let Google manage and protect your app signing key** (the default). The bundle is signed with our upload key
(`android/azaan.keystore`, kept privately; never commit it, never lose it).

Because Google signs the Play version with its own key, the Play version can't update the APK installed from GitHub.
Anyone who has the GitHub version uninstalls it once, then installs from Play. Settings are not carried over.

## 3. Store listing

**App name** (30 max): `Pocket Masjid`

**Short description** (80 max):

> Your masjid's adhaan, live. Salaah times, reminders and sorted recordings.

**Full description** (4000 max):

> Pocket Masjid brings your masjid into your pocket. Choose your masjid once, and the adhaan plays live on your phone the
> moment it goes on air, even when your phone is locked, in your car, or across town.
>
> HEAR YOUR MASJID LIVE
> • Live adhaan and salaah from hundreds of masjids that broadcast on Livemasjid
> • Plays by itself at adhaan time, then goes quiet; or listen to everything the masjid broadcasts
> • Choose which salaah play, and the volume for each
> • A backup masjid plays if yours isn't on air
> • If your masjid is late, a recorded adhaan plays so you never miss it
> • Works on Bluetooth, car audio and speakers
>
> SALAAH TIMES AND REMINDERS
> • Today's adhaan and jamaat times from your masjid's own MasjidBoard, or calculated for its town
> • Reminders on time, 5 or 15 minutes before adhaan, and 5 minutes before jamaat
> • Simple beep, chime or bell sounds, or vibrate only; they show on your smartwatch too
>
> RECORDINGS, SORTED
> • Every recording your masjid has made: play, download or share
> • Search and filter by day, length or type
> • Optional: Pocket Masjid listens to the start of each recording on your phone and labels it: adhaan, salaah,
>   Qur'an, du'a or talk, with a short line from the talk in English. It understands English, Arabic, Urdu and
>   many more languages, and nothing leaves your phone.
>
> ANY MASJID, ANYWHERE
> • Search every Livemasjid stream by name or town
> • Star your favourites
> • Near me finds masjids within 15 km, with directions in Google Maps
>
> PRIVATE BY DESIGN
> No account, no ads, no tracking. Your choices stay on your phone.
>
> Live audio and recordings from Livemasjid. Salaah times from MasjidBoard Live and Aladhan. Backup adhaan by Stanger
> Jaamia Masjid.

**Category:** Lifestyle  (alternative: Music & Audio)
**Tags:** Religion, Audio
**Contact email:** your email (Google shows it publicly on the listing)
**Website:** https://github.com/suhailhajaree/Azaan (optional)

## 4. App content (Policy › App content)

**Privacy policy:** the link above.

**App access:** *All functionality is available without special access.*

**Ads:** *No, my app does not contain ads.*

**Content rating** (IARC questionnaire): category **Reference, News, or Educational**, or **All other app types**.
Answer **No** to everything: violence, sexual content, language, controlled substances, gambling, user interaction
or chat, sharing location with other users, purchases of digital goods. Expected rating: **Everyone / 3+**.

**Target audience:** **13–15, 16–17, 18 and over**. Don't tick under 13: that brings in the Families policy and
extra review. Answer **No** to "Could your store listing unintentionally appeal to children?".

**News app:** No.

**Government app:** No.

**Financial features:** None.

**Health:** None.

**Data safety:**
- Does your app collect or share any of the required user data types? **No.**
  (Location is used only on the phone for Near me and is never sent; Google's definition of "collected" means
  sent off the device. The speech labelling also runs only on the phone.)
- Is all of the user data collected by your app encrypted in transit? Not asked once you answer No above.
- Do you provide a way for users to request that their data be deleted? Not asked (no data collected).

**Foreground service permissions** (Google asks for this because the app uses `FOREGROUND_SERVICE_MEDIA_PLAYBACK`):
- Type: **Media playback**
- Description: *"Pocket Masjid plays the live adhaan and salaah from the user's chosen masjid as an audio stream. The
  foreground service keeps the audio playing when the screen is off or the app is in the background, with a
  notification that has a Stop button. It starts when the user taps Listen now, or at the adhaan time the user chose."*
- Video: a 30-second screen recording on your phone: open the app, tap **Listen now**, lock the screen, show
  the notification with Stop, tap Stop. Upload it unlisted to YouTube and paste the link.

**Battery optimisation exemption** (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`), if asked:
*"The app's core function is to start playing the adhaan at prayer times, unattended, often with the screen off.
Android's battery optimisation delays alarms and stops the background service, so the adhaan would be missed. The
user grants the exemption from the setup checklist, with an explanation."*
This permission is allowed when it's essential to the app, but reviewers sometimes question it. If Google rejects
it, we remove the button; users can still allow it by hand in Settings.

## 5. Closed test (required for new personal accounts)

1. Testing › Closed testing › Create track › add **at least 12 testers**: a Google Group, or a list of their Gmail
   addresses.
2. Upload `PocketMasjid-play.aab` as a release, roll it out to that track.
3. Share the opt-in link with the testers. Each must join and install it from Play.
4. Keep at least 12 testers opted in for **14 days in a row**.
5. Then Dashboard › **Apply for production**, answer the short questions about the test, and roll out.

## 6. Every new version

1. Raise `versionCode` and `versionName` in `android/app/build.gradle.kts`.
2. `./gradlew bundlePlayRelease` → upload `app/build/outputs/bundle/playRelease/app-play-release.aab` as a new
   release.
3. `./gradlew assembleDirectRelease` is still the APK for GitHub; it checks for its own updates. The Play version
   doesn't.

## What the Play version changes

- Targets Android 16 (API 36), as Google requires for new apps from 31 August 2026.
- No self-update check (Play updates it).
- Exact alarms use the standard permission the user grants in the setup checklist ("Alarms on time"), because Google
  only allows the automatic one for alarm-clock and calendar apps.

## 1.11 additions

- **Android Auto:** the app now declares itself a media app (`automotive_app_desc`). In Play Console go to *Release > Advanced settings > Form factors*, add **Android Auto**, and accept its terms. Google reviews Auto apps separately. The first review can take a few days.
- **Home-screen widget:** nothing to declare.
- **Exact alarms:** the Play build still has no `USE_EXACT_ALARM`. Reminders there rely on the "Alarms on time" setup step (SCHEDULE_EXACT_ALARM).
