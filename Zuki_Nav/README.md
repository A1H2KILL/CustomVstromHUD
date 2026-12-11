# Zuki Nav

**Google Maps turn-by-turn on your Suzuki's dash.** If your bike or scooter
has **Suzuki Ride Connect**, Zuki Nav shows the next turn, the distance to it
and your arrival time on the dash, straight from the Google Maps you already
use. It also keeps a diary of your rides, watches your engine temperature,
learns your real fuel range and handles calls so you don't have to touch your
phone.

Free, open source, no account, no ads. Everything stays on your phone.

**Website:** [th4rv4.github.io/Zuki_Nav](https://th4rv4.github.io/Zuki_Nav/) ·
**Download:** [latest release](https://github.com/th4rv4/Zuki_Nav/releases/latest)

Unofficial and not affiliated with Suzuki. Use at your own risk, and don't
fiddle with your phone while riding.

## What it does

- **Google Maps on your dash.** Real Maps guidance with live traffic and
  reroutes. Nothing new to learn.
- **Calls and messages.** See who's calling or messaging on the dash. Decline
  unknown callers, send a "riding, will call back" reply on WhatsApp, and keep
  bank and OTP texts off the dash.
- **A diary of every ride.** Distance from your bike's own trip meter, time,
  speeds, stops, a map of the route and your parked spot. A chai break doesn't
  cut a ride in two.
- **Engine temperature.** Shown live, with **WARMED UP** and **ENGINE HOT**
  alerts on the dash.
- **Fuel range that learns.** It works out how far each fuel bar really takes
  you, so the range gets better with every tank.
- **Share your ride.** Turn any ride into a route poster for Instagram or
  WhatsApp.
- **Easy on the battery.** With **Wake On Ignition** the app doesn't run at
  all while the bike is parked.
- **Private.** Nothing leaves your phone except update checks and place names
  for your trips. A backup after every ride goes to your own Google Drive or
  Downloads folder.

## Screenshots

Real screens from a phone connected to a Gixxer SF 250. Every number came from the bike's own dash.

<table>
  <tr>
    <td align="center" valign="top"><img src="docs/screens/ride.webp" width="200" alt="Ride"><br><sub><b>Ride</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/trips.webp" width="200" alt="Trips"><br><sub><b>Trips</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/trip.webp" width="200" alt="A Trip"><br><sub><b>A Trip</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/share.webp" width="200" alt="Share Image"><br><sub><b>Share Image</b></sub></td>
  </tr>
  <tr>
    <td align="center" valign="top"><img src="docs/screens/fuel.webp" width="200" alt="Fuel"><br><sub><b>Fuel</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/thermals.webp" width="200" alt="Thermals"><br><sub><b>Thermals</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/service.webp" width="200" alt="Service"><br><sub><b>Service</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/dash.webp" width="200" alt="Dash"><br><sub><b>Dash</b></sub></td>
  </tr>
  <tr>
    <td align="center" valign="top"><img src="docs/screens/calls.webp" width="200" alt="Calls"><br><sub><b>Calls</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/messages.webp" width="200" alt="Messages"><br><sub><b>Messages</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/appearance.webp" width="200" alt="Appearance"><br><sub><b>Appearance</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/backup.webp" width="200" alt="Backup"><br><sub><b>Backup</b></sub></td>
  </tr>
</table>

### On the bike

<table>
  <tr>
    <td align="center" valign="top"><img src="docs/screens/real-message.webp" width="400" alt="A new SMS shown on the dash's message screen"><br><sub><b>A message, without picking up the phone</b></sub></td>
    <td align="center" valign="top"><img src="docs/screens/real-widget.webp" width="400" alt="The square Zuki Nav widget on a home screen, showing 267 km of range, fuel bars and ODO"><br><sub><b>Range, fuel and ODO on your home screen</b></sub></td>
  </tr>
</table>

## Which bikes work

Any bike or scooter that works with Suzuki Ride Connect in India: Gixxer,
Gixxer SF, Gixxer 250 and SF 250, V-Strom SX, Access (including the TFT
edition and e-ACCESS), Burgman Street (including EX and TFT) and Avenis.

The author rides a Gixxer SF 250, and that's the only bike it has been tested
on so far. If you try another model, please share how it went. Bikes sold
outside India use other connectivity systems and aren't supported.

## Getting started

1. Install the APK from the [latest release](https://github.com/th4rv4/Zuki_Nav/releases/latest).
2. Open Zuki Nav and follow the setup screen:
   - **Nearby Devices** and **Notification Access**. This is how it reads
     Google Maps, calls and messages. Nothing else is needed for them.
   - **Contacts** (optional): shows callers by the name you saved them under.
     Read on the phone only.
   - **Remove Suzuki Ride Connect.** The dash talks to one app at a time, and
     Suzuki's app can take it back mid-ride. Setup has an Uninstall button.
   - **Your Name** for the greeting (optional).
3. Switch the ignition on, pick your bike from the list and tap **Finish Setup**.
4. Start a route in Google Maps and ride.

Good to know:
- Turn on **Wake On Ignition** (Settings, Android 12 and newer) so Android
  wakes the app when you switch on, and nothing runs while you're parked.
- Allow location **all the time** if you want trips with start and end places,
  routes and your parked spot. The ride ends with the phone in your pocket.
- If the dash shows nothing, check that the bike isn't paired in your phone's
  Bluetooth settings. The Ride tab tells you if it is.

## Using it

### On the ride

- **Turn arrows** on the dash, with the distance to the turn, your arrival
  time and the distance left.
- **Calls and messages** with the name from your contacts. **Skip Business
  SMS** keeps bank, OTP and promo texts off the dash.
- **Reject Unknown Callers** (optional): declines numbers not in your contacts,
  while riding or always. **Allow Repeat Callers** lets a second call within
  5 minutes ring through, in case it's urgent.
- **Auto-Reply** (optional): answers WhatsApp chats with your own message while
  you ride. Pick contacts only, and how often the same chat gets a reply.
  Group chats are skipped.
- **Greeting** by name when you switch on, with an optional spinning compass.
- **Speed Alert** sets the dash's own speed warning.
- **Engine alerts**: **WARMED UP** at your warm-up temperature, **ENGINE HOT**
  at your limit, and again every 5 minutes while it stays hot.
- **The Ride tab** is a live copy of your dash: next turn, speed, fuel, engine
  temperature, ODO, both trip meters and this month's totals.

### After the ride

- **Trips**: every ride is saved with distance, time, speeds, engine
  temperature and ODO. Rename, star, share or delete them.
- **When a ride ends:**
  - A ride goes on while the bike is switched on, even standing still.
  - Switch off for under 10 minutes and it's still the same ride. The break
    shows as a stop.
  - With a Google Maps route open, a ride waits up to 2 hours, so a long lunch
    on a trip stays one ride. Reaching your destination or closing the route
    brings back the 10 minutes.
  - A stop is 2 minutes or more switched off, or 5 minutes or more standing
    still (a long jam). Red lights count as plain stationary time.
  - While the bike is off, the Current Ride card shows when the ride will end
    by itself, and an **End Ride** button (with Undo) if you're done early.
- **Stops and route maps**: a timeline of the ride, with each stop marked on
  the map and labelled Fuel, Chai Break, Food and so on. Maps work offline.
- **Share Image**: turns any ride into a route poster.

  <table>
    <tr>
      <td align="center" valign="top"><img src="docs/screens/share-story.webp" width="250" alt="A ride's route doodle with distance, speeds and engine temperature, laid over a photo of a Gixxer SF 250 in the hills"><br><sub><b>Transparent, over a photo from the ride</b></sub></td>
      <td align="center" valign="top"><img src="docs/screens/share-card.webp" width="320" alt="The Share Image preview: a route coloured by speed with the ride's stats"><br><sub><b>The image as the app makes it</b></sub></td>
    </tr>
  </table>

  Pick a **Transparent** (for your own photo), Dark or Light background, a
  line colour, and which stats to show. Then **Share** to Instagram or
  WhatsApp, or **Save** it to your gallery.
- **Month Recap**: a shareable card with last month's km, rides and riding time.
- **Merge With Next Ride** joins two rides into one.
- **Parked Spot**: where the bike was switched off, with walking directions back.

## How the app behaves

You don't need to do anything for any of this. It's here so nothing surprises
you.

### Connecting to the dash

- Switch the ignition on and the app finds the dash by itself, greets you and
  starts sending. Each connection try gives up after 20 seconds and tries
  again, a little later each time (2, 4, 8, then every 15 seconds).
- If the dash goes quiet for 20 seconds while connected, the app drops the
  link and reconnects.
- Only one app can talk to the dash at a time. If the dash shows nothing,
  check that Suzuki Ride Connect isn't installed and the bike isn't paired in
  your phone's Bluetooth settings.

### When you park

- **First 5 minutes:** the app keeps trying to reconnect, so a quick stop for
  chai, fuel or a photo picks up where it left off.
- **After 5 minutes:** it goes easy on the battery.
  - With **Wake On Ignition** on (Settings, Android 12 and newer), the app
    stops itself completely and Android wakes it when you switch the bike on.
    Nothing runs while you're parked.
  - Without it, the app waits quietly and checks for the bike about every
    2 minutes. After an hour it only waits for Android to see the bike.
- While a Google Maps route is open the app stays awake, because the
  notification still shows you the way.

### Dash drops out, or you switched off?

The dash looks the same to the app in both cases, so it goes by whether the
bike was moving:

- **It was moving** (even at a crawl in traffic): the dash dropped out. Your
  ride carries on and the trip stays in one piece. The app retries every
  2 seconds for the first minute, then as usual. If the dash isn't back
  within 5 minutes, it counts as the bike switched off where it dropped.
- **It was standing still:** the app waits up to a minute and watches your
  phone's location. If you haven't ridden off, the bike is off: your parked
  spot is saved and alerts wait for the next ride. The ride itself follows
  the rules in "When a ride ends" above, so switching on again soon
  carries on the same ride.

### Alerts while parked

Calls and messages that arrive while the bike is off can't reach the dash.
They stay on your phone as usual. **Missed While Parked** (Settings, Calls)
sets whether missed calls and unread messages from while you were parked show
on the dash at the next ride: Never, 30 Min, 1 Hr or Always.

### Arriving and rerouting

- When Google Maps says you've arrived, the dash shows **DESTINATION REACHED**
  for about 7 seconds, then goes back to the normal screen.
- While Google Maps recalculates after a missed turn, the dash shows
  **RE-ROUTING** instead of an old, wrong arrow.

### Fuel and range

- The bike only tells the app how many of the 6 fuel bars are lit. The app
  learns how many km each bar lasts while it's connected, so **Range Left**
  improves with every tank. A **"--"** on the Fuel screen is still the
  estimate from your tank size.
- The first bar, the one with the **E**, is the last bar. When it starts
  **blinking** on the dash, you're on **reserve**, and the app says so on the
  Ride tab and the Fuel screen.
- Refuels are noticed on their own when the bars jump back up, and you can
  add one by hand. Average, Last Tank and Cost per km need two full refills
  to measure a whole tank between them.

## If something's not working

- **The dash shows nothing.** Make sure Suzuki Ride Connect is uninstalled and
  the bike isn't paired in your phone's Bluetooth settings.
- **My ride got split in two.** A ride ends after the bike has been off for
  10 minutes (up to 2 hours with a Maps route open). See "When a ride ends".
- **Missed calls didn't show on the dash.** Check **Missed While Parked** in
  Settings, Calls.
- **Range shows "--" or "estimate".** The app is still learning. It gets
  better with every tank, and a full-to-full pair of refills unlocks Average
  and Cost.
- **Anything else.** Settings, Troubleshooting has **Dash Test** (try every
  turn icon on your dash), a view of what's being sent, and the log to share
  when you report a problem.

## Settings at a glance

- **Dash**: speed alert, startup animation, greeting and how long it shows.
- **Calls** and **Messages**: what reaches the dash, Reject Unknown Callers,
  Auto-Reply.
- **Appearance**: System, Light, Dark or AMOLED, and an accent colour (or
  your wallpaper's colours on Android 12 and newer).
- **Backup & Restore**: one zip with everything, in a folder you choose,
  optionally after every ride. Restoring checks the file first and changes
  nothing if it's damaged.
- **Updates**: checks this page for a new version and installs it, if you
  allow it to. That's the only time the app goes online, apart from place
  names for your trips.
- **Troubleshooting**: Dash Test, what's being sent, and the log to share.

## Support The Developer

Zuki Nav is free and open source, built in spare time on real rides. If it
made your trips better, you can support its development with a UPI tip:

**UPI ID: `atharvaagnihotri@upi`**

Paste it into GPay, PhonePe, Paytm or any UPI app, or use **Pay With UPI**
on the [website](https://th4rv4.github.io/Zuki_Nav/#support) or in the
app (Settings > About & Support) from your phone. Stars, bug reports and test results from other models help just as
much.

## For developers

Suzuki Ride Connect only navigates with Mappls. Zuki Nav reads the guidance
notification Google Maps already shows and sends it to the cluster over
Bluetooth LE, using the cluster's own protocol (see
[docs/PROTOCOL.md](docs/PROTOCOL.md)). It was built from the Indian Suzuki
Ride Connect app and defaults to left-hand traffic. Suzuki bikes sold outside
India use other connectivity systems and are not supported.

### Supported models

Every vehicle Suzuki Ride Connect 8.0 can pair with. The model is detected
from the cluster's Bluetooth name (`S` + family letter + model code, e.g.
`SBM21…`).

| Model | Type | Name code | Family |
|---|---|---|---|
| Gixxer / Gixxer SF | Motorcycle | `BM11` | B |
| Gixxer 250 / SF 250 / FFV | Motorcycle | `BM21`, `BM22` | B |
| V-Strom SX | Motorcycle | `BM01` | B |
| Access 125 | Scooter | `AS01`, `AS02` | A |
| Access | Scooter | `AS21`, `BS4x` | A / B |
| Access TFT Edition | Scooter | `CS0x` | C |
| e-ACCESS | Scooter | `CEx` | C |
| Burgman Street | Scooter | `AS11`, `AS12`, `BS11`, `BS12`, `BS51` | A / B |
| Burgman Street EX | Scooter | `BS31`, `BS32` | B |
| Burgman Street TFT Edition | Scooter | `CS1x` | C |
| Avenis | Scooter | `BS21`, `BS22` | B |

What changes between models, all taken from the Suzuki app:

- **Family A** uses a different checksum and a status frame without weather.
- **Family C** (TFT) shows the ETA without a leading zero and gets no status
  frame (the Suzuki app's own status frame for them is broken).
- **Access-type** clusters (Access, e-ACCESS, TFT editions, Burgman `BS51`)
  use other icon IDs for a left off-ramp and the first exit of a
  counter-clockwise roundabout.

An unknown code still works: the family letter picks the checksum and layout.

Status: frame bytes are verified against the Suzuki app's own code for every
model above, but no model has been tested on a real bike yet. The author's
own bike is a Gixxer SF 250. Reports from other models are welcome,
especially results from **Dash Test → Cycle All**.

### How the turn arrow is chosen

1. **The Maps arrow itself.** Google Maps ships its arrows as named drawables
   (`maneuver_turn_sharp_left`, `maneuver_roundabout_enter_and_exit_cw_slight_right`, …).
   On first use the app renders those from the installed Maps app and
   fingerprints their shapes. Each notification arrow is matched to the
   nearest one. No Google artwork is bundled.
2. **The instruction text**, if Maps spells the maneuver out ("Sharp right",
   "take the 2nd exit"). English only.
3. **The previous arrow**, if neither gives an answer.

This approach, and the Maps notification layouts, follow
[KTM-Nav-GEN3](https://github.com/Pavanayi1/KTM-Nav-GEN3) (MIT).

### Turn icons

Run **Dash Test → Cycle All** once to check every icon on your dash.
Icons 1 to 46 have all been checked on a Gixxer SF 250. Icons 47 to 64
depend on the traffic side and the model: on a Gixxer SF 250, icon 46 is a
"!" and 47 to 64 are blank. The app sends the icon the Traffic Side setting
asks for either way.

### Build

GitHub Actions (`.github/workflows/build.yml`) builds when a version tag
is pushed, or when started by hand (Actions → Build → Run workflow). Plain
commits don't trigger it. Unit tests run and the APK is attached to the run
as an artifact.

Releases are signed with a private release key kept in the repo's Actions
secrets: `RELEASE_KEYSTORE_BASE64` (the `.jks` file, base64), `RELEASE_STORE_PASSWORD`,
`RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`. Without them the workflow
falls back to the debug APK, which Google Play Protect flags as harmful
because its key is public. Moving from a debug-signed build to the release
key needs one uninstall and reinstall, as Android only updates an app
signed with the same key.

A tag push also publishes a GitHub Release named after the tag, with the
APK attached and every commit since the previous `v*` tag listed in the
notes. The app's version name is taken from the tag (`v0.2.0` → `0.2.0`).

```
git tag v0.2.0
git push origin v0.2.0
```

To build locally:

```
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds are signed with `app/debug.keystore` (password `android`), which
is checked in so that every build, local or CI, can update the previous one.
It is a public key: anyone can sign an APK with it, so only install builds
from this repo's releases.

Needs JDK 17+ and an Android SDK with platform 36 (`local.properties` → `sdk.dir`).
For a signed release, add `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`,
`RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD` to `local.properties` (or set
them as environment variables) and run `./gradlew assembleRelease`.

### Code layout

```
protocol/   frame builder, checksum, distance format, icon table, model table (pure Kotlin)
nav/        Maps notification parsing, arrow fingerprinting, listener
ble/        GATT client
service/    foreground service, boot receiver
trips/      ride and stop rules, route recording, trip storage
alerts/     calls, messages, Reject Unknown Callers, Auto-Reply
fuel/       refills, mileage and range
thermal/    engine temperature and its alerts
maint/      service reminders
papers/     PUC, insurance and licence with expiry reminders
backup/     Backup & Restore
update/     in-app updates from GitHub releases
widget/     home screen widget
ui/         screens (Ride, Trips, Dash Test, Settings, Setup), themes and shared components
```

## License

MIT
