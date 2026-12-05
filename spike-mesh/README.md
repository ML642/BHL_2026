# spike-mesh

Throwaway prototype: does Nearby Connections (`P2P_CLUSTER`) link phones of different brands, and does a
message hop across a chain `A ↔ B ↔ C`? No crypto, no records, no `/protocol`. Not the real app.

## Build and install

```powershell
cd spike-mesh
.\gradlew.bat assembleDebug          # APK: app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat installDebug           # installs on every phone connected over USB (USB debugging on)
.\gradlew.bat testDebugUnitTest      # wire-format round-trip tests
```

Or open `spike-mesh/` in Android Studio and press Run.

## On each phone

1. Grant permissions when asked; tap every red row until all are green (Bluetooth, Location).
   Amber rows are recommended: Wi-Fi on, battery optimisation off (needed on Xiaomi/Samsung for screen-off tests).
2. Tap **START MESH**. The big code top-right is this phone's short id.

## Test plan

| # | Setup | Expected |
|---|---|---|
| 1 | 2 phones, different brands, allow-list off | Both show the other as **linked** in < 15 s. Log: `✓ linked XXXX in N ms` |
| 2 | Same, **SEND TEST MESSAGE** on each | Message appears on the other phone, route `XXXX → me`, 1 hop |
| 3 | 3 phones A, B, C. On A: allow-list on, check only B. On C: allow-list on, check only B. B: allow-list off | A and C never link; B has 2 links |
| 4 | Send from A | C shows route `A → B → me`, 2 hops |
| 5 | Stop mesh on C, send from A, start C again | C still gets the message (B syncs stored messages on link) |
| 6 | Turn B's screen off / swipe the app from Recents, send from A | C still receives (foreground service) |
| 7 | Walk C away / behind walls | Note the distance at which the link drops and how fast it comes back |

After each session tap **COPY** on the log and paste it into the team chat; the first line is the device
line for the device table in `docs/PLAN.md`.

## What it does

- `MeshNode` advertises and discovers at once; endpointInfo is the 10-byte SPEC §9.1 layout (magic `RM`).
- Only the smaller nodeId calls `requestConnection`; the larger one calls after 20 s without a call (SPEC §9.2).
- Peers are keyed by nodeId, at most 3 links, retry backoff 3 s … 30 s, 30 s connect timeout (SPEC §9.5).
- Messages are flooded: de-duplicated by id, forwarded to linked peers not yet on the path, max 8 hops.
- Differs from SPEC on purpose: links stay open instead of closing after a gossip session.
