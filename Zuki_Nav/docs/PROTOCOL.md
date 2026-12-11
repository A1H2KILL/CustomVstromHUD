# Suzuki Ride Connect cluster protocol

Recovered from **Suzuki Ride Connect 8.0** (`suzuki.com.suzuki`, version code 244)
for interoperability. The class names below are the obfuscated R8 names in
that build, so they will change in later releases.

## BLE link

| Step | Detail | Source |
|---|---|---|
| Discover | Device name is 12 characters and contains `SA`, `SB` or `SC` | `adapter/j.a()` |
| Model | Character 1 is the family (`A`, `B`, `C`), the next 2–3 the model; full table under *Models* below | `DeviceListingScanActivity.i()` |
| Connect | FastBLE, MTU 250 requested | `com/clj/fastble/b.j()` |
| Service | `gatt.getServices().get(3)`: the UUIDs are not hard-coded | `MyBleService.a()` |
| Write | characteristic `[0]` of that service | `MyBleService.f()` |
| Notify | characteristic `[1]` of that service (the app ignores what arrives) | `MyBleService.a()`, `services/c` |

No pairing, bonding or authentication step was found.

## Frame

Every frame is 30 bytes:

```
[0]      0xA5
[1]      type, ASCII
[2..27]  payload
[28]     checksum
[29]     0x7F
```

Checksum = sum of bytes 1..27, mod 256. A-series clusters (name char 1 = `A`)
use `255 - sum` instead (`SuzukiApplication.a()`, flag `k0.g` set in
`DeviceListingScanActivity.i()`).

| Type | Meaning | Built in |
|---|---|---|
| `'1'` | Turn-by-turn navigation | `application/fragment/d2.D()` |
| `'2'` | Incoming call | `CallReceiverBroadcast.d()`, `NotificationService.r()` |
| `'3'` | Status / clock / weather | `application/fragment/b0.run()` |
| `'4'` | Missed call | `NotificationService.q()` |
| `'5'` | SMS / WhatsApp message | `IncomingSms.c()`, `NotificationService.p()` |
| `'6'` | Hello (rider name) | `b0.run()`, `d2.E()` |

### `'1'` navigation

```
[2]      cluster turn-icon ID (raw byte, table below)
[3]      0xFF
[4..7]   distance to the turn, 4 ASCII chars
[8]      'M' metres / 'K' kilometres
[9..14]  ETA, 6 ASCII chars: "0742PM" (12 h) or "001942" (24 h)
[15..17] 0xFF
[18..21] remaining distance, 4 ASCII chars
[22]     'M' / 'K'
[23]     status: '1' OK, '0' no SIM, '2' rerouting, '3' via point reached, '4' GPS lost,
         '5' arrived, '6' no network ('2' and '3' from the international app, below)
[24]     '1' navigating, '0' navigation ended
[25..27] 0xFF
```

If the status is anything other than `1`, `3` or `5`, byte 2 is replaced with
46. Sent every 200 ms while navigating (`y1.run()` default case). On exit the
frame goes out 10 times with byte 24 = `'0'`.

Distance strings come from the Mappls formatter followed by Suzuki's own string
handling:

| Distance | Digits | Unit |
|---|---|---|
| 356 m (to the turn, floored to 10 m) | `0350` | M |
| 2.58 km | `02.5` | K (second decimal truncated) |
| 12.34 km | `12.3` | K |
| 123.4 km | `0123` | K |

### `'3'` status

```
[2..3]   "1N"
[4..6]   speed-alert limit "080", or FF FF FF when off
[7]      signal bars '1'..'3', or 0x00
[8..13]  clock "hhmmss", 12-hour
[14]     'Y' = clear SMS indicator, else 'N'
[15]     'Y' = clear missed-call indicator, else 'N'
[16..20] 0xFF
[21]     weather: 0 none, 1 clear, 2 cloudy, 3 fog, 4 showers, 5 thunder, 6 rain, 7 snow, 8 sleet, 9 hot, 10 cold, 11 windy
[22]     115 + temperature in °F (0 = none)
[23]     1
[24..27] 0xFF
```

That is the B-series layout. The A-series layout matches it up to byte 15,
except that byte 7 is always an ASCII digit. Bytes 16..27 are all 0xFF and
the checksum is inverted.

For C-series clusters the Suzuki app first does
`Integer.parseInt(f0.H.substring(2), 16)`, but nothing ever sets `f0.H`. The
exception is caught and an all-zero 30-byte frame goes out instead. Suzuki
Nav sends no status frame to them.

### `'6'` hello

```
[2..21]  rider name, NUL padded
[22..26] 0xFF
[27]     'F' first connection to this cluster, 'R' reconnect
```

### `'2'` call

```
[2..21]  caller name/number, NUL padded, '+' removed
[22]     'N' phone, 'W' WhatsApp
[23]     '1' ringing, '2' answered
[24..27] 0xFF
```

Sent when the phone starts ringing ('1') and again when the call is
answered ('2').

### `'4'` missed call

```
[2]      0xFF
[3]      number of missed calls
[4..23]  caller name/number, NUL padded, '+' removed
[24]     'N' phone, 'W' WhatsApp
[25..27] 0xFF
```

Sent when a call stops ringing without being answered.

### `'5'` message

```
[2]      0xFF
[3]      'N'
[4]      number of unread messages
[5..24]  sender name/number, NUL padded, '+' removed
[25]     'N' SMS, 'W' WhatsApp, 'X' any other app (the Gixxer SF 250 shows
         nothing for 'X'; only 'N' and 'W' light the envelope)
[26..27] 0xFF
```

Call and message frames are each sent 3 times, 200 ms apart. The dash
keeps a missed-call and a message indicator lit until a status frame
arrives with byte 14 (messages) or 15 (missed calls) set to `'Y'`.

### `'7'` bike data (from the dash)

The dash sends this on its own every 5 s while connected.

```
[2..4]   road speed, km/h, ASCII digits
[5..10]  odometer, km, ASCII digits
[11..16] Trip A, 0.1 km, ASCII digits ("000748" = 74.8 km)
[17..22] Trip B, 0.1 km, ASCII digits
[23]     units set on the dash: '1' km/L, °C, metric; '2' L/100 km, °C, metric;
         '3' MPG (US), °F, imperial; '4' MPG (Imperial), °C, imperial;
         anything else (the Gixxer SF 250 sends 'N') is read as km/L, °C, metric
[24]     fuel gauge bars '0'..'6'; e-ACCESS: battery % + 64
[25]     engine temperature, whole °C as one binary byte (0x26 = 38 °C);
         0xFF = no reading
[26..27] 0xFF on the Gixxer and V-Strom
```

Suzuki Ride Connect reads bytes 25..27 together as a 24-bit fuel or energy
consumption value on some models (TFT Access and Burgman, e-ACCESS). On the
Gixxer SF 250 and V-Strom SX, bytes 26..27 are always 0xFF and byte 25 tracks
the engine warming up (29, then 30, from cold on a V-Strom SX), so it is read
as engine temperature.

Checked against the usual sum checksum.

## Turn icons

`d2.C()` turns Mappls maneuver IDs into cluster IDs. The meaning of each
Mappls ID comes from the `$N` suffixes in
`translations/mappls-directions-en_short_instructions.json`. For roundabouts
it comes from `DirectionsUtils.getManeuverId()`, which buckets the angle
travelled into 45° steps: 65–71 for left-hand traffic and 58–64 for
right-hand traffic.

| Cluster | Mappls | Meaning |
|---|---|---|
| 1 | 0 | Turn left |
| 2 | 1 | Sharp left |
| 3 | 2 | Slight left / keep left |
| 4 | 3 | Turn right |
| 5 | 4 | Sharp right |
| 6 | 5 | Slight right / keep right |
| 7 | 6 | U-turn (right-hand traffic) |
| 8 | 7 | Straight |
| 9 | 8, 9, 10 | Destination |
| 10 | 75 | Off-ramp right |
| 11, 12 | 11, 12 | Branch left / right (road continues straight) |
| 13 | 13 | End of road, left |
| 14 | 14 | End of road, right |
| 15–19 | 53–57 | Head southeast, south, southwest, west, northwest |
| 20–26 | 65–71 | Roundabout exit, left-hand traffic, ≤45° … >270° |
| 27 | 19 | Fork / keep left |
| 28 | 20 | Fork / keep right |
| 29 | 17 | Fork sharp left |
| 30 | 18 | Fork sharp right |
| 31 | 15, 26, 27, 28 | Continue slight left / merge left |
| 32 | 16, 30, 31 | Continue slight right / merge right |
| 33 | 21 | Continue straight |
| 34–37 | 22–25 | Curve: sharp left, right, sharp right, left |
| 38 | 73 | Take the ramp (Access-type clusters: also 74) |
| 39 | 41 | U-turn (left-hand traffic) |
| 40–42 | 50–52 | Head north, northeast, east |
| 43 | 36 | Ferry |
| 44 | 74 | Off-ramp left |
| 45 | 72 | Enter roundabout |
| 46–52 | 58–64 | Roundabout exit, right-hand traffic |

Also used: 46 as the "no GPS / no network" placeholder, and 61, flashed
alternately with the arrow for alerts.

## Models

From `DeviceListingScanActivity.i()`. "Name" is the BLE name from character 1.

| Name | Model | Family | Checksum | Status layout |
|---|---|---|---|---|
| `CE…` | e-ACCESS | C | sum | none (see above) |
| `CS0…` | Access TFT Edition | C | sum | none |
| `CS1…` | Burgman Street TFT Edition | C | sum | none |
| `BS4…` | Access | B | sum | B |
| `AS21` | Access | A | 255 − sum | A |
| `AS01`, `AS02` | Access 125 | A | 255 − sum | A |
| `AS11`, `AS12` | Burgman Street | A | 255 − sum | A |
| `BS11`, `BS12`, `BS51` | Burgman Street | B | sum | B |
| `BS21`, `BS22` | Avenis | B | sum | B |
| `BS31`, `BS32` | Burgman Street EX | B | sum | B |
| `BM01` | V-Strom SX | B | sum | B |
| `BM11` | Gixxer / Gixxer SF | B | sum | B |
| `BM21`, `BM22` | Gixxer 250 / SF 250 / FFV | B | sum | B |

Other per-model rules in `d2`:

- e-ACCESS, Access TFT and Burgman Street TFT: if the ETA starts with `'0'`,
  byte 9 of the nav frame becomes a space (`d2.D()`).
- e-ACCESS, Access TFT, Burgman Street TFT, Access, and any `SBS51` cluster:
  Mappls 74 (off-ramp left) maps to cluster 38 instead of 44, and Mappls 58
  (first right-hand-traffic roundabout exit) to 44 instead of 46 (`d2.C()`).

## Verified behaviour: Gixxer SF 250

Cluster `SBM21`:

- Service `fff0`; write `fff1` (write with response); notify `fff2`.
  Negotiated MTU 65.
- A nav frame with 350 m, ETA 09:00 PM and 12.3 km shows on the bottom
  line as `350m ETA 9:00Pm 12.3K`, and the dash adds the colon to the ETA
  itself.
- The status frame lights the signal-bar, Bluetooth and navigation icons
  and sets the clock.
- Icons 11, 12, 15–19, 34–37 and 40–42 show the pictures listed in the
  icon table above. The compass arrows (15–19, 40–42) are what the Suzuki
  app shows for "Head north", "Head southwest" and so on.
- Icon 43 is a ferry. Icon 46 is a "!" (the warning placeholder).
  Icons 47 to 64 are not drawn, including the right-hand-traffic
  roundabouts (47–52).
- Switching the ignition off ends the link with status 19.
- Nav status (byte 23) each shows its own text on the bottom line, tested
  with the Dash Test Protocol Test: `0` SEARCHING NETWORK, `2` RE-ROUTING,
  `3` VIA POINT, `4` SEARCHING GPS SIGNAL, `5` DESTINATION REACHED, `6`
  SEARCHING INTERNET. `2`, `4` and `6` swap the turn arrow for the "!"
  placeholder; `3` and `5` keep the arrow.
- Message app (byte 25): `N` and `W` light the envelope and show the
  sender; `X` shows nothing.
- The cluster sends a `'7'` frame every 5 s (see above). ODO, both trip
  meters and the fuel bars match the dash. Bytes 26 and 27 of the fuel
  economy field stay `FF FF` on this model.

## Suzuki Ride Connect international app

**SUZUKI RIDE CONNECT 1.0.7** (code in `suzuki.app`), the version for countries with
Google Maps turn-by-turn, talks to the same clusters with the same frames. Its
code fills in a few blanks:

- **Nav status** (`MonoStartNavigation.i()`, `.j()`): `'2'` while Google Maps
  is rerouting (with icon 46), `'3'` on reaching a via point, `'4'` when the
  phone's GPS is off, `'5'` on arriving (only icons 9, 62 and 63 kept).
- **Reading byte 23** (`z8/I.a()`): the units chosen on the dash, as listed
  under `'7'` above. It sets the app's fuel unit, temperature unit and
  metric or imperial distances; imperial odometers are miles × 1.609344.
- **Reading bytes 25..27** (`HomeScreenActivity.onClusterDataRecev()`): fuel
  used since the last reading, as 24 bits: the top 13 are a whole number,
  the low 11 a fraction of 2048, and the total is in tenths. TFT clusters
  `XF241`, `XF21C` and `XE2F1` use ÷ 50 instead of ÷ 10, and the EV build
  reads the 24 bits ÷ 10000 as energy. Summed over a ride and divided into
  the distance, it gives km/L.
- **Message app** (`y8/f.t()`): `'X'` for every app other than SMS and
  WhatsApp: Telegram, LINE, KakaoTalk, Teams, Zoom, Webex, Meet and calendar
  reminders.

