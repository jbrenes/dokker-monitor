# Dokker Monitor

An Android app that shows what a car's computers report, through a Bluetooth OBD2 adapter. It is built for a 2017 Dacia Dokker 1.5 dCi, and it includes a simulated car, so you can try it without any hardware.

The app only reads. It cannot clear fault codes, change settings or move any part of the car.

**Contents:** [Features](#features) · [Get started](#get-started) · [How the code is organised](#how-the-code-is-organised) · [How OBD2 works](#how-obd2-works) · [Wiring](#wiring) · [Values the car can show](#values-the-car-can-show) · [Tyre pressure](#tyre-pressure) · [Safety rules](#safety-rules) · [Troubleshooting](#troubleshooting) · [Sources](#sources)

## Features

**Status:** the app builds, and its tests pass with the simulated car. Nothing has been tried with a real adapter or car.

Built and tested with the simulated car only:

- [ ] Connect to a paired classic Bluetooth adapter that accepts ELM327 commands (written, needs a real adapter to test)
- [x] Simulated car, for use without an adapter
- [x] Scan of the standard values the car supports, shown live
- [x] Stored and pending fault codes, and engine light status
- [x] Shareable raw log of the conversation with the car
- [x] Separate indicators for "adapter connected" and "receiving data from the car", with details on tap
- [x] Debug screen with the live message exchange, filters and preset requests
- [x] Driving dashboard, upright and sideways, with one warning light at a time
- [x] Engine health dashboard, with usual ranges and ten-minute trends
- [x] Tyre pressure panel, shown only if a check finds that the car reports pressures. The requests are unconfirmed on a real Dokker
- [x] Scan screen for Renault-specific values: known list, or full scan with stop and resume, CSV export and repeated reading of one identifier
- [x] Fuel level on Driving, after you confirm the value on your car

Planned:

- [ ] Trip history
- [ ] Bluetooth Low Energy adapters, such as the OBDLink CX

Still to be checked with a real adapter and car: the Bluetooth link, the timing of a real adapter, which values the Dokker reports, every Renault value, the tyre requests, and a long scan with the screen off on a real phone.

Tick an item, and update the status, when it is built and tested.

## Get started

### Build

You need a Java Development Kit (17 or later, tested with 21) and the Android SDK, platform 36. Open the folder in Android Studio, or run:

```sh
./gradlew :core:test :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

The app needs Android 8.0 (API 26) or later. The APK is written to `app/build/outputs/apk/release/`.

If Android Studio is not installed, set `ANDROID_HOME` to the SDK folder and `JAVA_HOME` to the JDK first.

Unit tests save pictures of the screens in `app/build/screens` when run with `-Proborazzi.test.record=true`.

`app/personal.keystore` signs personal installs, so that new builds update old ones. Its password is public. Create a private key before publishing the app.

### Install

1. Copy `app/build/outputs/apk/release/app-release.apk` to the phone.
2. Open it on the phone and allow installing from that source if Android asks.

Or connect the phone by USB with USB debugging on, and run `adb install -r app/build/outputs/apk/release/app-release.apk`. A newer build installs over an older one and keeps the saved data. Uninstalling the app deletes scans and settings, so export a scan first.

### Try it without a car

Open the **Connection** tab and choose a situation, such as a normal drive or a car that stops answering, and press **Start simulated car**. The simulated values and fault codes are invented and say nothing about a real car.

For a full scan, choose **Parked, ignition on, engine off**. In the other situations the simulated car drives, so the scan pauses.

### Use it with the car

1. Get an adapter from [Recommended adapters](#recommended-adapters).
2. Plug it into the OBD2 socket. On the Dokker, it is [left of the steering wheel, behind the plastic cover of the left storage compartment](https://www.klavkarr.com/location-plug-connector-obd/Dacia-dokker).
3. Turn the ignition on.
4. Pair the adapter in Android's Bluetooth settings.
5. Open the app, allow Bluetooth and press **Connect** next to the adapter.

### Recommended adapters

The app needs an adapter with **classic Bluetooth** (Bluetooth 2 or 3, serial port profile) that accepts **ELM327 commands**, including the flow control ones (`ATFCSH`, `ATFCSD`, `ATFCSM`) for the tyre and Renault requests. None of these has been tried with this app yet. The choice is based on the makers' pages, read in December 2026.

| Adapter | Bluetooth | Why | Check first |
| --- | --- | --- | --- |
| [OBDLink LX](https://www.obdlink.com/products/obdlink-lx/) (**first choice**) | 3.0 | Works with Android. Sleeps by itself, and pairing needs a press of its button | Nothing special |
| [OBDLink MX+](https://www.obdlink.com/products/obdlink-mxp/) | 3.0 | Same basics as the LX, plus iPhone support and extra Ford and GM networks | Costs more, and this app does not use the extras |
| [Vgate vLinker MC+](https://vgatemall.com/products-detail/i-5/) | 3.0 and 4.0, depending on the version | The maker claims the full ELM327 command set. Sleeps by itself | Buy a version with Bluetooth 3.0. The Wi-Fi and 4.0-only versions do not work with this app |

These do not work with the app, or are a gamble:

- **Bluetooth Low Energy only**, such as the [OBDLink CX](https://support.obdlink.com/support/solutions/articles/43000713351): not supported yet.
- **Wi-Fi and USB adapters:** not supported.
- **Very cheap or "mini" ELM327 clones:** they may lack commands or invent replies. [Car Scanner's adapter guide](https://www.carscanner.info/?p=40) lists brands to avoid.

## How the code is organised

| Part | Contents |
| --- | --- |
| `core` | The OBD2 code in plain Kotlin, with no Android in it |
| `app` | The Android screens and the Bluetooth link |

In `app`, `MonitorEngine` holds the connection for as long as the process lives, so closing the screen does not end a scan. `ScanService` keeps the process running meanwhile. Without a scan, closing the app disconnects.

The main pieces of `core`, from the adapter upwards:

| File | Job |
| --- | --- |
| `ObdTransport` | A text link to an adapter. `BluetoothTransport` (in `app`) and `SimulatedElm327` implement it |
| `Elm327` | Sends one command at a time and waits for the `>` prompt. `withEcu` talks to one ECU and always restores the adapter |
| `ReadOnlyGuard` | Blocks every command that is not allowed for the selected ECU |
| `ReplyParser` | Joins long replies and separates replies from different ECUs |
| `ObdReader` | Asks the standard questions: supported values, live values, VIN and faults |
| `CarSession` | Connects, scans, polls and reconnects. Everything that uses the adapter waits in its one queue |
| `CarState` | Everything the screens show, including the two connection indicators |
| `Limits` | Judges values against their usual ranges, works out turbo boost and picks the warning light |
| `Tyres` | Decodes the tyre replies, decides whether the car reports pressures, and reads them every 30 seconds |
| `Scanner`, `ScanJournal` | The known list and the full scan of Renault values, and the saved progress |
| `CarStore` | Facts saved per car, such as the outside air pressure and the tyre check |
| `Explainer`, `SessionLog` | Plain explanations of the raw messages, and the capped log behind the debug screen |
| `pids.csv`, `dtcs.csv`, `renault.csv` | Definitions of the values and fault codes |
| `limits.csv` | Usual ranges, danger limits and chart scales of Engine health |
| `tyres.csv` | Limits and timing for tyre pressure |
| `presets.csv`, `commands.csv`, `refusals.csv` | Debug buttons, and the explanations of commands and refusals |

### Add a standard value

Add a line to `core/src/main/resources/pids.csv`. No new code is needed. For example, engine speed:

```csv
# pid,name,bytes,mul,div,offset,unit,decimals,min,max,rate
0C,Engine speed,2,1,4,0,rpm,0,0,5000,fast
```

The value is `raw * mul / div + offset`, where `raw` is the first `bytes` bytes of data. The app only shows values that the car says it supports.

### Change a limit

The usual ranges are starting guesses, not Renault figures. Change the minimum, maximum and danger limits in **Car data**. The app saves them for that car, and **Use defaults** goes back. The defaults, the chart scales and the timing are in `core/src/main/resources/limits.csv`, with an explanation of each column:

| Value | Usual | Needs attention | Danger |
| --- | --- | --- | --- |
| Coolant | 80 to 100 °C. Below 80 it is only warming up | Above 100 °C for 1 minute | 110 °C or more |
| Battery at the socket, engine running | 13.2 to 14.8 V | Outside for 1 minute | None |

A warning ends only when the value is back inside by a small margin, so it does not flicker. The battery is not judged while the engine is off.

**Turbo boost** is the intake pressure minus the outside air pressure. The outside air comes from PID 33 if the car has it. Otherwise it is the intake pressure read with the ignition on and the engine stopped, saved for next time. Until that has been read, 101 kPa is used and the boost is marked "Approx.".

## How OBD2 works

OBD2 is a question-and-answer protocol. The app asks for one value by number, and one of the car's computers (an ECU) replies with a few bytes that the app converts with a formula. Nothing arrives unless the app asks.

### The four layers

Getting one value out of the car means solving four separate problems, and a different standard solves each one. Posting a letter works the same way.

| Problem to solve | In a letter | Standard | On the Dokker | Handled by |
| --- | --- | --- | --- | --- |
| Where do I connect? | Postbox | SAE J1962 | 16-pin plug, data on pins 6 and 14 | Adapter |
| How fast do we talk, and who is the message for? | Address | ISO 15765-4 | CAN bus, 11-bit IDs, 500 kbit/s | Adapter, with settings from the app |
| What if the message does not fit? | Page numbers | ISO-TP (ISO 15765-2) | 8 bytes per CAN message, so long replies are split | Adapter and `ReplyParser` |
| What does the message mean? | Language | SAE J1979 | Service 01 with PID 0D means "current vehicle speed" | `ObdReader` and `pids.csv` |

The protocol comes from a [public listing for this model](https://www.klavkarr.com/compatible/dacia-dokker-12000103). If it does not work, the app lets the adapter search for another one.

### The full conversation

The app never talks to the car directly. It sends short text commands to the adapter, which turns them into CAN messages. This is a simplified exchange. The last block is a Renault request.

```mermaid
sequenceDiagram
    participant App
    participant Adapter
    participant Engine as Engine ECU
    participant Other as ECU at 743

    Note over App,Adapter: 1. Set up the adapter
    App->>Adapter: ATSP6
    Adapter-->>App: OK

    Note over App,Other: 2. Short question to everyone (speed)
    App->>Adapter: 010D
    Adapter->>Engine: 7DF: 02 01 0D
    Adapter->>Other: 7DF: 02 01 0D (same message)
    Engine-->>Adapter: 7E8: 03 41 0D 32
    Adapter-->>App: 7E8 03 41 0D 32, then the prompt
    Note over App: 32 hex = 50 km/h

    Note over App,Other: 3. Long answer in pieces (VIN)
    App->>Adapter: 0902
    Adapter->>Engine: 7DF: 02 09 02
    Engine-->>Adapter: 7E8: 10 14 ... first piece
    Adapter->>Engine: 7E0: 30 00 00, go ahead
    Engine-->>Adapter: 7E8: 21 ... next piece
    Engine-->>Adapter: 7E8: 22 ... last piece
    Adapter-->>App: 3 pieces, then the prompt

    Note over App,Other: 4. Renault question to one ECU (fuel level)
    App->>Adapter: ATSH743, then ATCRA763
    Adapter-->>App: OK to each
    App->>Adapter: 222201
    Adapter->>Other: 743: 03 22 22 01
    Other-->>Adapter: 763: 05 62 22 01 A B
    Adapter-->>App: 763 05 62 22 01 A B, then the prompt
```

On the CAN side, the number before the colon is the message ID: 7DF asks every ECU, 7E0 asks the engine ECU, and 7E8 is the engine's reply.

### Adapter commands

Commands starting with `AT` configure the adapter and stay there. Everything else goes to the car. They come from the [ELM327 data sheet](https://www.scantool.net/scantool/downloads/103/elm327dsh.pdf).

| Command | Effect | Used |
| --- | --- | --- |
| `ATZ` | Reset | Yes |
| `ATE0`, `ATL0`, `ATS0` | Echo, line feeds and spaces off | Yes |
| `ATH1` | Show which ECU sent each reply | Yes |
| `ATSP6` | Use CAN, 11-bit IDs, 500 kbit/s | Yes |
| `ATSP0` | Let the adapter search for the protocol | Yes, as a fallback |
| `ATDPN` | Report the protocol number | Yes |
| `ATRV` | Report the voltage at the socket | Yes |
| `ATSH743` | Ask only the ECU at 743 | For Renault values |
| `ATCRA763` | Accept only replies from 763 | For Renault values |
| `ATFCSH743`, `ATFCSD300000`, `ATFCSM1` | Let an ECU outside standard OBD2 send long replies. The address and data must be set before `ATFCSM1`, or it fails | For Renault values |

After a Renault request, send `ATCRA` and `ATSH7DF`, and `ATFCSM0` if flow control was changed. Otherwise the next standard request fails.

### Services

| Service | Returns | In the app |
| --- | --- | --- |
| 01 | Live data | Yes |
| 02 | Snapshot of the data when a fault was stored | Allowed, not used yet |
| 03 | Stored fault codes | Yes |
| 07 | Pending fault codes | Yes |
| 09 | Vehicle information, including the VIN | Yes |
| 21 | Older Renault data by 1-byte identifier. Not part of standard OBD2 | Yes, for tyre pressure only |
| 22 | Renault data by 2-byte identifier. Not part of standard OBD2 | Yes, on 7E0 and 743 only |

Older Renault ECUs may use service 21 instead of 22. One reply often holds several values in one block.

### Example requests

All numbers are in hex, and A to D are the data bytes to decode. The first byte of each short message is its length, which the adapter adds. The app sends only the service and the PID, such as `010C`.

| What you want | Destination | Service | PID or identifier | Message sent | Expected reply |
| --- | --- | --- | --- | --- | --- |
| Supported PIDs 01 to 20 | 7DF (everyone) | 01 | 00 | `02 01 00` | 7E8: `06 41 00 A B C D` |
| Engine speed | 7DF (everyone) | 01 | 0C | `02 01 0C` | 7E8: `04 41 0C A B` |
| Coolant temperature | 7DF (everyone) | 01 | 05 | `02 01 05` | 7E8: `03 41 05 A` |
| Fuel rail pressure | 7DF (everyone) | 01 | 23 | `02 01 23` | 7E8: `04 41 23 A B` |
| Stored fault codes | 7DF (everyone) | 03 | None | `01 03` | 7E8: `43`, then the codes. Length varies |
| Pending fault codes | 7DF (everyone) | 07 | None | `01 07` | 7E8: `47`, then the codes. Length varies |
| VIN | 7DF (everyone) | 09 | 02 | `02 09 02` | 7E8: `10 14 49 02 01`, then more pieces |
| Temperature before the particulate filter | 7E0 (engine) | 22 | 2432 | `03 22 24 32` | 7E8: `05 62 24 32 A B` |
| Fuel level | 743 | 22 | 2201 | `03 22 22 01` | 763: `05 62 22 01 A B` |

### Read a line of the log

In the shared log, `>` marks what the app sent and `<` marks what came back:

```text
> 010C
< 7E804410C1AF8AAAAAA
```

| Part | Meaning |
| --- | --- |
| `7E8` | The engine ECU is speaking |
| `04` | Four useful bytes follow |
| `41` | Answer to service 01 (the service plus 40 in hex) |
| `0C` | The PID that was asked for: engine speed |
| `1A F8` | A = 26 and B = 248. (256 × 26 + 248) / 4 = 1726 rpm |
| `AA AA AA` | Padding, ignored |

### Refusals and errors

| Reply | Meaning |
| --- | --- |
| `NO DATA` | Nothing answered in time. The value may not be supported, or the ignition is off |
| `7F 22 11` | The ECU does not support this service. The second byte repeats the service, so a refusal of 21 starts with `7F 21` |
| `7F 22 31` | The ECU does not have this identifier, or will not give it now |
| `7F 22 33` | Locked behind security access |
| `7F 22 78` | Wait, the answer is coming |

### How supported values are found

**Standard values:** PID 00 returns 32 bits, one for each PID from 01 to 20 in hex. A 1 means supported. PID 20 covers the next 32, and so on. The app runs this scan at every connection.

**Renault values:** service 22 has no such question, so each identifier has to be tried. A known list takes seconds. Trying all 65,536 identifiers on one ECU takes about 1 to 2 hours at 50 to 100 ms each, which is why the full scan can be stopped and resumed.

### Scan for Renault values

Open **Connection**, then **Renault scan**, at the top. Park first.

| | Known list | Full scan |
| --- | --- | --- |
| Asks for | The values in `renault.csv` | Every identifier from 0000 to FFFF, or your own range |
| On | 7E0 and 743 | One of them. Not 745 |
| Takes | Seconds | 1 to 2 hours for the whole range |

- **Stop** finishes the current request and saves. **Resume** goes on at the next identifier that was not tested, also after closing the app, restarting the phone or losing the connection.
- An identifier only counts as tested if the ECU was certainly listening. After five silent identifiers in a row, the app asks for one that answered before. If that is silent too, the scan pauses and asks the silent ones again later.
- Every 5 seconds the app checks the car. The scan pauses if the car moves, if its speed cannot be read, or if the socket voltage is below 12.0 V three times in a row.
- With the screen off, the scan goes on. Its notification has a **Stop** button.
- Tap a result to read it again and again. The bytes that change are marked, which helps to find out what they mean.
- Tap a known value to mark it as confirmed on this car. Once fuel level is confirmed, it takes the place of the battery on Driving.

| Reply | Result |
| --- | --- |
| `62` and the same identifier | Found. The raw bytes are saved |
| `7F 22 31` | Not available. Only counted as tested |
| `7F 22 33` | Locked |
| `7F 22 22`, `7F 22 21`, or `7F 22 78` without a final answer | Try again later. Asked once more at the end |
| `7F 22 11` or `7F 22 7F` | The ECU refuses the service now. The scan stops and explains it |
| `NO DATA` | Asked once more, then silent |

## Wiring

A phone app needs no custom wiring. The adapter plugs in and uses these pins:

| Pin | Signal | On the Dokker |
| --- | --- | --- |
| 6 | CAN high | Data |
| 14 | CAN low | Data |
| 4 | Chassis ground | Power return |
| 5 | Signal ground | Reference |
| 16 | Battery 12 V | Powers the adapter |
| 7 | K-line | Older protocols, not needed for standard OBD2 here |
| 2, 10 | SAE J1850 | Older American cars |

```mermaid
flowchart LR
    E[Engine ECU] --- B{{CAN bus}}
    O[Other ECUs] --- B
    B ---|pins 6 and 14| P[OBD2 plug]
    P --- A[Adapter]
    A -. Bluetooth .- H[Dokker Monitor]
```

This is simplified. [Pyren's vehicle list](https://github.com/emtee40/pyren-OBD2) gives the Dokker a second CAN bus on pins 13 and 12, which a normal OBD2 adapter does not read. Which ECUs are on it is not known yet.

**If you build your own adapter:** use a CAN controller with a CAN transceiver, remove the board's 120-ohm resistor, keep the cable at 5 m or less, and protect pin 16 with a fuse and an automotive-rated regulator.

## Values the car can show

No real Dokker has been tested yet. The best evidence is a [published list from a 2015 Dacia Lodgy 1.5 dCi 110](https://github.com/gdincu/DaciaLodgy-K9K-OBD2-PIDs), which has the same engine family but not necessarily the same software.

### Standard values

The Lodgy reported support for these. `pids.csv` defines more, in case the Dokker supports them.

| PID | Value | Formula | Unit |
| --- | --- | --- | --- |
| 04 | Engine load | A × 100 / 255 | % |
| 05 | Coolant temperature | A − 40 | °C |
| 0B | Intake pressure (shows turbo boost) | A | kPa |
| 0C | Engine speed | (256 × A + B) / 4 | rpm |
| 0D | Vehicle speed | A | km/h |
| 0F | Intake air temperature | A − 40 | °C |
| 10 | Air flow | (256 × A + B) / 100 | g/s |
| 11 | Throttle position | A × 100 / 255 | % |
| 21 | Distance with the engine light on | 256 × A + B | km |
| 23 | Fuel rail pressure | (256 × A + B) / 10 | bar |
| 30 | Warm-ups since codes were cleared | A | |
| 31 | Distance since codes were cleared | 256 × A + B | km |

The Lodgy did not report standard fuel level (2F), oil temperature (5C) or fuel rate (5E).

### Renault-specific values

**Unconfirmed on the Dokker.** These use service 22. "Raw" means 256 × A + B.

| Value | Ask on | Reply on | Identifier | Formula | Unit |
| --- | --- | --- | --- | --- | --- |
| Temperature before the particulate filter | 7E0 | 7E8 | 2432 | (raw − 2730) / 10 | °C |
| Pressure difference across the filter | 7E0 | 7E8 | 2542 | raw − 32768 | mbar |
| Time since last filter regeneration | 7E0 | 7E8 | 2488 | raw / 3600 | h |
| Coolant temperature, finer steps | 7E0 | 7E8 | 2001 | (raw − 2730) / 10 | °C |
| Fuel temperature | 7E0 | 7E8 | 2008 | (raw − 2730) / 10 | °C |
| Clutch pedal | 7E0 | 7E8 | 222F | First bit of A. Bit order is unclear | on/off |
| Outside temperature | 743 | 763 | 200C | Third byte − 40 | °C |
| Fuel level | 743 | 763 | 2201 | (2.56 × A + 0.01 × B) / 50 × 100 | % |

- The 743 and 763 pair comes from [pyren's Renault address list](https://github.com/emtee40/pyren-OBD2).
- The fuel formula divides by 50, which looks like a 50-litre tank. Check that against the Dokker.
- Compare each value with the dashboard or a known reading before trusting it.

## Tyre pressure

**Status: promising, but unconfirmed on the Dokker.** Standard OBD2 has no tyre pressure value, so this needs Renault-specific requests. No published request was found for the Dokker itself. The requests below come from other Renault-group cars, so the app must check the car before it shows a tyre panel.

### Does the car measure pressure at all?

There are two kinds of system, and only the first has pressures to read:

| System | How it works | Can the app show pressures? |
| --- | --- | --- |
| Direct | A battery-powered sensor in each wheel sends its pressure by radio | Possibly |
| Indirect | The brake computer notices a wheel turning at a different speed | No. There is only a warning |

A [Dokker handbook](https://sd95d2cbd361a0b8d.jimcontent.com/download/version/1578484727/module/15560849522/name/Renault%20Dokker%20Owner%20Manual.pdf) describes sensors in the valves, where the system is fitted. An owner of a 2017 Dokker also [reports sensors in the wheels](https://forum.daciaklub.pl/viewtopic.php?p=1799828). Equipment can vary by version, and `SEt tP` in the dashboard menu does not prove which kind is fitted, because indirect systems can use the same reset.

### Where the data is

The sensors report to the body computer, which Renault calls UCH or BCM. In the same forum discussion, the owner of a 2015 Logan MCV II says that a diagnostic program shows its tyre pressures and temperatures.

| | Address | Evidence |
| --- | --- | --- |
| Ask on | 745 | Body computer in [pyren](https://github.com/emtee40/pyren-OBD2), [CanZE](https://github.com/fesch/CanZE) and [OVMS](https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3) |
| Reply on | 765 | Same sources |

### Requests to try

| Format | Request | Returns | Known from |
| --- | --- | --- | --- |
| A | `2171` | Whether wheel sensors are configured, and the sensor IDs | CanZE, Renault Zoe |
| A | `2174` | Wheel states and pressures, all in one reply | CanZE, Renault Zoe |
| B | `226300` to `226303` | Pressure: front left, front right, rear left, rear right | OVMS, newer Renault Zoe |
| B | `226310` to `226313` | Temperature, in the same wheel order | OVMS, newer Renault Zoe |

Both projects read these without opening a diagnostic session. Whether the Dokker allows that is unknown.

**Format A.** Count bytes from 0, starting at the `61` of the joined reply:

| Reply | Byte | Meaning |
| --- | --- | --- |
| `61 71` | 2, highest bit | 1 = with wheel sensors, 0 = without |
| `61 71` | 3 to 14 | Four sensor IDs, 3 bytes each |
| `61 74` | 9, 10, 11, 12, highest 3 bits | State: rear right, rear left, front right, front left |
| `61 74` | 14, 15, 16, 17 | Pressure: **rear right, rear left, front right, front left** |

- Pressure in mbar = byte × 13.725. For example, `A8` is 168, which gives 2306 mbar, or 2.31 bar. `FF` means no reading.
- States: 0 = OK, 1 = no information, 2 = over-inflated, 4 and 5 = flat, 6 = under-inflated.

**Format B.** The data follows `62` and the identifier:

- Pressure in mbar = (256 × A + B) × 7.5. For example, `01 34` is 308, which gives 2310 mbar, or 2.31 bar. A result of 7672 or more means no reading.
- Temperature in °C = A − 30. A value of 127 or more means no reading.

It is not confirmed that these are pressures above the outside air, as a tyre gauge shows. If every wheel reads about 1 bar too high, they are absolute pressures.

### Check whether the car supports it

The app runs this check two seconds after connecting, in two short parts so that live values keep moving. It stores the result for this car. **Car data** shows it with its date and a **Check again** button, and **Check tyre pressure** on the debug screen shows every request and reply.

1. Send `ATSH745`, `ATCRA765`, `ATFCSH745`, `ATFCSD300000` and `ATFCSM1`. The last three are needed because the `2174` reply is longer than one message.
2. Send `2171`, then `2174`.
3. If format A is refused or its reply does not fit the table, send `226300` to `226303`.
4. Always restore the adapter, even after an error: `ATCRA`, `ATFCSM0` and `ATSH7DF`.

| What comes back | Result | Tyre panel |
| --- | --- | --- |
| At least one wheel between 0.5 and 3.4 bar (A), or 0.5 and 6 bar (B) | Supported | Show it. Mark wheels without a reading |
| A valid reply, but every wheel has no reading | Waiting for sensors | Show "Waiting for sensors. Drive for a few minutes", and check again while driving |
| `2171` says "without", and no format gives a pressure | Not fitted | Hide it |
| Every request refused with `7F 21` or `7F 22` and code 11, 12 or 31 | Not available by these requests | Hide it |
| Refused with code 22, 33, 7E or 7F | Blocked for now | Hide it, and show the code on the debug screen. Do not open a session to get around it |
| `NO DATA` to everything | Unknown. The body computer did not answer, or is on another bus | Hide it, and try again at the next connection |
| A reply of the wrong length, or values outside the range | Unknown format | Hide it, and keep the raw reply |

**Not fitted** and **Not available** are remembered, so the check does not run again by itself. The other results that hide the panel are checked again at the next connection. A car that has shown pressures before keeps its panel, in gray, when it stops answering.

For a mix of failures, "Blocked" comes first, then "Unknown format", then "Unknown". Refusal codes that are not in the table count as "Blocked for now". `NO DATA` must never be stored as "not supported". The pressure limits are sanity checks chosen for this app, not values from Renault.

### Low, over-inflated and flat

These limits are starting guesses, in `core/src/main/resources/tyres.csv`. Enter the pressures from the car's label in **Car data** to use the first two.

| State | When |
| --- | --- |
| Low | 20% or more below the label, or the car says so (format A) |
| Over-inflated | 20% or more above the label, or the car says so (format A) |
| Flat | Below 1.0 bar, or the car says so (format A) |

### Confirm it on the car

1. Compare all four wheels with a tyre gauge, with the tyres cold.
2. Let about 0.3 bar out of one tyre, drive for a few minutes and check that the right wheel changes. Repeat for another wheel to confirm the order.
3. Pump the tyres back to the pressure on the car's label.
4. Tick **I checked these readings with a gauge** in **Car data**. Until then, the panel says "Unconfirmed".

The sensors measure periodically while driving, so a reading may be old when the car has been parked. The panel does not replace the car's own warning light or a gauge.

## Safety rules

- **Keep the app read-only.** Every command must pass `ReadOnlyGuard`. What it allows depends on the selected ECU: services 01, 02, 03, 07 and 09 to everyone (7DF), service 22 to 7E0 and 743, and only ten tyre requests to 745. While the address is unknown, for example after a failed `ATSH`, it blocks everything.
- **Never send these services:** 04 (clear codes), 10 (change session), 11 (reset an ECU), 27 (security access), 2E (write), 2F (control a part) or 31 (run a routine).
- **Park before testing new requests or running a full scan,** and watch the 12 V battery during long scans.
- **Do not operate the app while driving.**
- **Unplug the adapter when the car is parked for long periods.** Pin 16 can stay powered and drain the battery.
- **Check a log before sharing it.** It contains the car's VIN.

## Troubleshooting

| Problem | Try this |
| --- | --- |
| The adapter is not listed | Pair it in Android's Bluetooth settings first |
| "Could not reach the adapter" | Check that it is plugged in, near the phone and not in use by another app |
| "The adapter works, but the car is not answering" | Turn the ignition on and connect again |
| A cheap ELM327 adapter behaves oddly | [Clones may claim any version and have missing features](https://docs.kernel.org/7.1/_sources/networking/device_drivers/can/can327.rst.txt). Try another adapter before changing the code |
| A value is missing | The car probably does not report it. **Car data** lists what the car does and does not report |

## Sources

- [OBD2 explained, CSS Electronics](https://csselectronics.com/pages/obd2-explained-simple-intro): protocol, pins and message examples
- [OBD-II PIDs, Wikipedia](https://en.wikipedia.org/wiki/OBD-II_PIDs): standard values and formulas
- [ELM327 data sheet](https://www.scantool.net/scantool/downloads/103/elm327dsh.pdf): adapter commands
- [DaciaLodgy-K9K-OBD2-PIDs](https://github.com/gdincu/DaciaLodgy-K9K-OBD2-PIDs): values from a similar Dacia. No licence was found on its page, so ask its author before copying more of it
- [CanZE](https://github.com/fesch/CanZE) and [OVMS](https://github.com/openvehicles/Open-Vehicle-Monitoring-System-3): tyre pressure requests for the Renault Zoe
- [pyren](https://github.com/emtee40/pyren-OBD2): Renault ECU addresses and vehicle list
- [k9k_pids](https://github.com/MeganeClubUkraine/k9k_pids): lists for other versions of this engine, under the MIT licence
- [DDT4All](https://github.com/cedricp/ddt4all): a diagnostic program for Renault-group cars. The origin of the ECU database shared for it is unclear, so do not add that database to this repository

The wiring notes for custom adapters, the refusal codes and the safety rules are general engineering knowledge. They were not checked against Dacia documentation.

This project is not affiliated with Dacia or Renault.
