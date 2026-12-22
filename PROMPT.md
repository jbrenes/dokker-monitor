# Task: build Dokker Monitor

Build my Android car monitor app for a 2017 Dacia Dokker 1.5 dCi. The long-term goal is to show all the information the car's computers (ECUs) make available.

## Starting point

- This folder holds a Kotlin project, "Dokker Monitor". Read `README.md`, the code and the pictures in `docs/mockups` first.
- `core`: plain Kotlin OBD2 code with a simulated ELM327 adapter. Its tests passed.
- `app`: Jetpack Compose screens for connection, live values, fault codes and supported data, plus Bluetooth. Never compiled, so expect errors.
- I have no adapter yet, so everything must work with the simulated car. I plan to use an OBDLink LX (classic Bluetooth, ELM327 commands).
- If the folder is not a Git repository, run `git init` and commit it as it is before you change anything.

Work through the stages in order. After each one, run the tests, fix what fails, update `README.md` and commit locally.

## Rules for every stage

- **Read-only towards the car.** Every command passes `ReadOnlyGuard`. Never send services 04, 10, 11, 27, 2E, 2F or 31, and never open a diagnostic session to get around a refusal.
- **What the guard allows** depends on which ECU is selected, so it must track the last `ATSH`:

  | Selected | Allowed requests |
  | --- | --- |
  | 7DF (everyone, the normal setting) | Services 01, 02, 03, 07, 09 |
  | 7E0, replies on 7E8 (engine) | 22 followed by exactly 4 hex digits |
  | 743, replies on 763 (fuel level, unconfirmed on my car) | 22 followed by exactly 4 hex digits |
  | 745, replies on 765 (body computer, unconfirmed on my car) | Only these ten: `2171`, `2174`, `226300` to `226303`, `226310` to `226313` |

  Use no other addresses. Add only the adapter commands needed for these: `ATSH` for the four addresses, `ATCRA` alone and for the three reply addresses, `ATFCSH` for 7E0, 743 and 745, `ATFCSD300000`, `ATFCSM1` and `ATFCSM0`. Any `ATZ` puts the tracked address back to 7DF. If an `ATSH` fails, send nothing to the car until the address is known again.
- **One queue for everything:** one command at a time, waiting for ">".
- CAN, 11-bit IDs, 500 kbit/s (`ATSP6`), with `ATSP0` as fallback.
- Keep values, formulas, limits and preset requests in data files.
- Always make it obvious when the car is simulated.
- **Keep `README.md` up to date** as you go: features, structure, commands and status. Tick a feature only when it is built and tested, and say when it was tested only with the simulated car.

## Stage 1: Get it building

Run `./gradlew :core:test :app:testDebugUnitTest`, then `./gradlew :app:assembleRelease`. Check every screen, including connection loss and ignition off.

## Stage 2: Connection indicators, on every tab

Two separate indicators, each with icon, text and color:

- **Adapter:** Disconnected, Connecting, Connected, Reconnecting, Failed. "Connected" means the link is open and the adapter answered.
- **Car (ECU):** No data, Searching, Receiving data, Stopped answering. "Receiving data" needs a recent valid ECU reply. `ATRV`, `NO DATA` and errors do not count. Leave it after a few seconds without a valid reply, even if a request is still waiting.
- Next to them, show a "Simulated car" label when it applies.
- Tapping them shows the time since the last valid ECU reply, adapter, protocol, socket voltage, ECUs that answered and the last error. When the car stops answering, show that time in the indicator itself.
- Reuse `Phase`, `carAnswering` and the Notices bar, without showing the same status twice.

## Stage 3: Debug screen

Open this screen, and the scan screen of stage 6, from the Connection tab. The bottom bar keeps its four tabs: Live, Faults, Car data, Connection.

- Live exchange between app, adapter and ECUs: time, direction, raw text, ECU address, response time, and a plain explanation such as "7E8: 1726 rpm".
- Tell adapter-only commands (`AT...`) apart from requests that reach the car. Explain that this is not all the traffic on the CAN bus.
- Pause, clear, share, and filters for ECU, adapter and errors. Cap stored lines. Reuse `SessionLog`. Warn before sharing that the log can contain the car's VIN.
- Preset request buttons, no free text: `ATI`, `ATRV`, `ATDPN`, `0100`, `0101`, `0105`, `010C`, `010D`, `0902`, `03`, `07`. Show raw reply, decoded result, response time, `NO DATA` and timeouts. Disable them when disconnected. Offer to pause live polling.

## Stage 4: Dashboards

The agreed design is in `docs/mockups`. `00-all-screens.png` shows everything, and each screen also has its own picture. Match the layout, symbols and states. The numbers in the pictures are invented. If a picture and this text differ, follow this text.

**Structure**
- The Live tab gets a switch: Driving, Engine health, All values. "All values" is the current grid.
- Use the colors in `Theme.kt`: normal `primary`, attention `tertiary`, danger `error`, with the matching `on` colors. Driving is always dark. The other screens follow the phone.
- Never use color alone: a warning always has a symbol too. Give symbols a spoken description for TalkBack.
- Hide values that the car does not support, and let the other cards take the space.

**Driving** (pictures 01 to 04)
- Speed is the largest number, then engine speed with a bar from 0 to 5000 rpm.
- Cards: coolant with a small gauge that marks the usual range, turbo boost in bar, battery voltage, and tyres (stage 5).
- Sideways it fills the screen and hides the bottom tabs. The X brings them back. Upright it keeps the switch and tabs. Keep the screen on.
- Coolant too hot: the card turns red and a large temperature warning light appears between speed and engine speed. No sentence. Between the usual range and "too hot", only the card changes, to amber.
- Car stops answering: all numbers turn gray with their age, the engine speed bar empties, and the crossed-out car with a clock and the time appears in the same place, outlined in red.
- Upright, put the warning light to the right of the engine speed number.
- Show one light at a time, in this order: car stopped answering, coolant too hot, tyre flat, tyre low or over-inflated. Every affected card stays highlighted.
- Once I confirm fuel level (`2201`, stage 6) on my car, it replaces battery voltage here. Battery stays in Engine health. Until then, do not show fuel level on Driving.

**Engine health** (pictures 05 and 06)
- Four indicators at the top: Cooling, Air, Fuel, Electrical. Check mark when its values are in the usual range. Solid amber with a warning sign when one is not, or red if it is at the danger limit. Plain gray when there is no range to judge by, or no current value. No summary sentence.
- Below, one row per value, grouped the same way: number, status, and a trend of the last 10 minutes with the usual range shaded. Highlight the card of a value that is out of range.
- Rows: coolant; turbo boost, air flow, intake air temperature; fuel rail pressure; battery at the socket.
- Boost, air flow, rail pressure and intake air have no fixed range, because they depend on driving or weather. Say so in the row.
- `Reading.history` keeps the last 60 samples, which is a different length of time for each value. Store timestamps instead and keep 10 minutes, thinned out for fast values. All charts share the same time axis. Use fixed scales from the data file. Leave a gap where data is missing instead of joining the points.

**Limits**, in a data file. These are starting guesses, not Renault figures. Say so in the file:

| Value | Usual | Attention | Danger |
| --- | --- | --- | --- |
| Coolant | 80 to 100 °C. Below 80: "Warming up", not a warning | Above 100 for 1 minute | 110 °C or more |
| Battery at the socket, engine running | 13.2 to 14.8 V | Outside for 1 minute | None |

With the engine off, do not judge the battery. Avoid flicker when a value sits at a limit.

**Boost** = intake pressure (`0B`) minus outside air pressure, in bar. Use `33` for outside air if the car supports it. A similar Dacia did not. Otherwise use the intake pressure read with the ignition on and the engine at 0 rpm, and save it. If there is neither, use 101 kPa and mark boost "approx."

**Old values:** a value is old when it has missed about three of its normal updates. Gray it out and show its age.

## Stage 5: Tyre pressure

My car may or may not report this. The "Tyre pressure" section of `README.md` has the requests, decoding and sources. Everything there is unconfirmed on the Dokker. Follow its tables, including the wheel order, which differs between the two formats.

**Talking to one ECU** (shared with stage 6)
- Before: `ATSH<request>`, `ATCRA<reply>`, `ATFCSH<request>`, `ATFCSD300000`, `ATFCSM1`. Check these against the ELM327 data sheet.
- Pause live polling, and always restore the adapter afterwards, also after errors and cancellation: `ATCRA`, `ATFCSM0`, `ATSH7DF`. If that fails, set the adapter up again from the start before polling.

**Check at start**
- Run it after connecting, once the engine ECU answers. It must not delay the live values noticeably, and a failure must not affect them.
- Ask on 745, listen on 765. Send `2171`, then `2174` (format A). Unless that gives pressures, or shows fitted sensors that have no reading yet, try `226300` to `226303` (format B).
- `7F .. 78` means wait for the final answer.
- Results:

  | Result | Panel | Next connection |
  | --- | --- | --- |
  | Supported | On | Use the known format |
  | Waiting for sensors | On, "Waiting for sensors. Drive for a few minutes." | Check again, also while driving |
  | Not fitted | Off | Do not repeat |
  | Not available (every request refused with 11, 12 or 31) | Off | Do not repeat |
  | Blocked for now (22, 33, 7E or 7F) | Off | Check again |
  | Unknown (`NO DATA`) | Off | Check again |
  | Unknown format | Off, keep the raw reply | Check again |

  For a mix of failures, Blocked comes before Unknown format, then Unknown. Never store `NO DATA` as "not supported".
- Save the result per car (VIN). Show it in Car data with its date and a "Check again" button. If a car that was Supported stops answering these requests, keep the panel with gray values.

**Panel on Driving** (pictures 01, 02, 04, 07 to 10)
- A car seen from above with the pressure in bar next to each wheel. When it is off, the other cards take its space.
- States: normal, one wheel without a reading, waiting for sensors, low, flat (red), over-inflated (amber, like low), old.
- Read it about every 30 seconds. Skip temperatures for now.
- Let me enter the front and rear pressures from my car's label, once. Low is 20% or more below, over-inflated is 20% or more above, flat is below 1.0 bar. Also use the wheel states of format A. Until I enter the label pressures, use only the wheel states and the flat limit. These limits are guesses, so keep them in the data file.
- Show "Unconfirmed" until I say, in Car data, that I checked the readings with a gauge.
- Save the last readings and show them in gray with their age until a new one arrives. The body computer may repeat an old reading after parking and the app cannot detect that, so do not claim that a reading is fresh from the sensor.

**Debug button "Check tyre pressure"**
- On the debug screen, next to the presets. It runs the same check, on demand, even if an earlier result was "not fitted".
- Show each request, raw reply, response time, decoded meaning and the final result, and update the saved result and the panel.

## Stage 6: Renault scan screen (service 22)

Two options:
- **Known list:** tries the identifiers below. Takes seconds.
- **Full scan:** tries 0000 to FFFF on one chosen ECU, or a range I set. May take 1 to 2 hours. Offer only 7E0 and 743, not 745.

Known list, all marked "unconfirmed". A is the first data byte, B the second, raw = 256*A + B:

- 7E0: 2432 temperature before particulate filter, (raw - 2730) / 10 °C
- 7E0: 2542 filter pressure difference, raw - 32768 mbar
- 7E0: 2488 time since last regeneration, raw / 3600 h
- 7E0: 2001 coolant temperature, (raw - 2730) / 10 °C
- 7E0: 2008 fuel temperature, (raw - 2730) / 10 °C
- 7E0: 222F clutch pedal, first bit of A. Bit order is unclear, so show the raw byte
- 743: 200C outside temperature, third byte - 40 °C
- 743: 2201 fuel level, (2.56*A + 0.01*B) / 50 * 100 %

Source: https://github.com/gdincu/DaciaLodgy-K9K-OBD2-PIDs (2015 Dacia Lodgy). Check its licence before copying more. Let me mark a value as confirmed on my car.

Full scan controls:
- Start, Stop, Resume, and Start over with a confirmation.
- Stop finishes the current request and saves. Resume continues at the next untested identifier, even after closing the app, a phone restart or a lost connection.
- Save progress and results as it runs, per ECU and car. Never mark an identifier as tested if the link dropped or the ECU went quiet.
- Show ECU, current identifier, percent, number found, speed and time left.
- Keep running with the screen off, using a foreground service whose notification has a Stop button.

Classify replies:
- `62` + the same identifier: found, save the raw bytes.
- `7F 22 31`: not available. `7F 22 33`: locked. `7F 22 22`: conditions not right, retry later. `7F 22 78`: wait for the final answer.
- `7F 22 11` or `7F 22 7F`: explain that the ECU refuses this service now, and stop.
- `NO DATA`: retry once. After several in a row, check that the ECU still answers, and pause if not.

Results: list with ECU, raw bytes, and name and value if known. Filter by known, unknown and locked. Export as CSV. Let me re-read an identifier repeatedly and highlight the bytes that change.

Safety: tell me to park before starting. Pause and explain if the car moves or socket voltage stays below 12.0 V. Check both between batches.

## Stage 7: Tests and delivery

- Extend the simulator with service 22 on 7E0 and 743, and with the body computer on 745. Let me choose a situation when starting the simulated car: normal, coolant too hot, car stops answering, and each tyre case.
- Test the connection and scan: ignition off, ECU going quiet, Bluetooth loss and reconnect, preset during polling, every reply type above, multi-frame replies, stop and resume, resume after app restart, link loss mid-scan, low voltage, and settings restored after a scan.
- Test the guard: blocked services, a request sent to the wrong ECU, and anything but the ten tyre requests on 745.
- Test tyre pressure: both formats including wheel order, one wheel missing, sensors asleep, not fitted, each refusal, `NO DATA`, malformed replies, a result saved and reused, link loss during the check, and settings restored after it.
- Test the dashboards: every state in the mockups, upright and sideways, with and without the tyre panel, large font size, two warnings at once, and gaps in the charts. Save pictures of them and compare them with `docs/mockups`.
- Build the final APK. Tell me where it is, how to install it, and what you could not test without the adapter and car.

## Later, not now

Trip history, Bluetooth Low Energy adapters, clearing fault codes, a particulate filter screen, comparing values on stacked charts, tyre temperatures, other ECUs.
