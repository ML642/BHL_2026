# AGENTS.md

Instructions for AI coding agents (Claude, Gemini, Codex, etc.) working in this repository.
Read this file fully before making changes.

## Project

**RubbleMesh** (working name) — an offline-first system for locating people trapped under rubble
after an earthquake, explosion or building collapse.

Built for BEST Hacking League 2026, Software track, "Cyfrowa Tarcza: Systemy Odporne na Kryzys".
Hard time window: 2026-12-05 12:00 → 2026-12-06 12:00. Prefer working, demoable code over completeness.

### Concept in one paragraph

Every phone with the app is a **node**. A node stores the owner's encrypted profile (age, household,
medical needs). On a trigger (manual SOS; stretch: shaking detected by accelerometer), nearby phones form
a **mesh** over Nearby Connections and gossip signed records to each other, so data from phones
deep in the rubble reaches a rescuer through a chain of neighbours. Only a rescuer can decrypt profiles.
Every active node broadcasts a small unencrypted **BLE beacon** (ID, mode, battery, approximate position,
floor). The rescuer app shows a prioritized victim list and a **hot/cold finder** based on beacon RSSI.
Signed rescuer commands (`DOWNLOADED`, `RING`) travel back through the same mesh; once everything a node holds
has been downloaded, it switches to **beacon-only** mode to save battery.

## Source of truth

| Document | What it defines |
|---|---|
| [`docs/SPEC.md`](docs/SPEC.md) | **Everything technical:** modes, beacon and record formats, keys, gossip, commands, finder, priority, HQ API, Android requirements, demo mode |
| [`docs/PLAN.md`](docs/PLAN.md) | Who owns which area, timeline, checkpoints, cut list, demo script |
| `/protocol` | The only implementation of wire formats, position encoding, dataHash and priority |

If this file and `docs/SPEC.md` disagree, SPEC wins. Report the mismatch.

## Repository layout

```
/protocol    Pure Java library (release 17, no dependencies): all wire formats, Position, DataHash, Priority.
             Consumed by android and backend via Gradle includeBuild("../protocol").
/android     Android app (Kotlin). One APK, role chosen on first launch: Civilian | Rescuer
/backend     Spring Boot (Java 21) — HQ server: sync endpoint, victim registry, SSE stream, generateKeys task
/backend/src/main/resources/static   HQ dashboard (plain JS + Leaflet, no build step)
/keys/public   Public demo keys (committed)
/keys/private  Rescuer key bundle (git-ignored, never commit)
/docs        SPEC.md, PLAN.md, test vectors, presentation material
```

## Tech stack

| Area | Choice |
|---|---|
| Android | Kotlin, minSdk 26, Jetpack Compose; gossip store is a binary snapshot file (SPEC D15) |
| Shared protocol | Plain Java library `/protocol`, `options.release = 17` |
| Mesh transport | Google Nearby Connections API, strategy `P2P_CLUSTER` |
| Beacon | BLE legacy, non-connectable `AdvertisingSet` (27-byte manufacturer payload) + filtered `BluetoothLeScanner` |
| Crypto | Google Tink (one pinned version): HPKE X25519/HKDF-SHA256/AES-128-GCM for profiles; Ed25519 (raw) for node records and rescuer commands; Keystore-backed AEAD for local data |
| Location | `FusedLocationProviderClient`: civilian once, at trigger; rescuer a fresh fix on every HQ sync (SPEC §13.1). `Sensor.TYPE_PRESSURE` only in stretch Guard mode |
| Backend | Spring Boot 3, Java 21, H2 (file mode), REST + SSE |
| Dashboard | Static HTML/JS, Leaflet |

iOS is out of scope (background BLE advertising is too restricted). Say so in docs, do not try to support it.

## Build and run

```bash
# Shared protocol
cd protocol && ./gradlew test

# Android
cd android && ./gradlew assembleDebug
./gradlew installDebug          # to all connected devices: use adb -s <serial> per device

# Backend + dashboard (http://localhost:8080)
cd backend && ./gradlew bootRun

# Tests
cd android && ./gradlew test
cd backend && ./gradlew test

# Demo keys — run ONCE for the whole team; commit keys/public, share keys/private privately
cd backend && ./gradlew generateKeys
```

On Windows PowerShell use `.\gradlew.bat` instead of `./gradlew`.

## Key facts agents get wrong (details in SPEC)

- Little-endian everywhere: use `ByteBuffer.order(LITTLE_ENDIAN)`, never `DataOutputStream`.
- `nodeId = SHA-256(nodePublicKey)[0..6)`. Records are signed and validated before merge; never trust an unsigned record.
- Commands are gossiped through the mesh and bound to the target's `createdAt`. There is no wall-clock freshness check.
- `BEACON_ONLY` only when every SOS record the node holds has a `DOWNLOADED` command.
- BLE scans: one continuous filtered scan; never start/stop scans on a timer (Android throttles more than 5 starts per 30 s).
- Nearby: the smaller `nodeId` initiates a connection; the larger one only after 20 s without an incoming call
  (fallback, SPEC §9.2); at most 3 connections; frames ≤ 30 KB.
- HQ never receives a plaintext profile: derived fields (score, tags, position, status) plus the record's HPKE
  ciphertext, which only the dashboard opens in the browser with the rescuer key (SPEC §13.7).

## Rules for agents

1. **Stay inside MVP scope** (below). Ask before adding dependencies or new modules.
2. Never log, print or persist **plaintext profiles** outside the owner's Keystore-encrypted copy and the
   rescuer app's in-memory decryption (and the HQ browser tab's, SPEC §14). The backend stores only the profile
   ciphertext and never holds a key to open it.
3. Do not hard-code private keys in source. Demo keys come from `./gradlew generateKeys`;
   `keys/private/` is git-ignored.
4. Every encoder/decoder in `/protocol` needs a round-trip unit test and a golden vector in
   `protocol/src/test/resources/vectors.json` (mirrored in `docs/test-vectors.md`).
   A wire-format change means: change `/protocol`, bump `Protocol.VERSION`, update `docs/SPEC.md` in the same commit.
5. UI: high contrast, large touch targets (≥ 56 dp), SOS reachable in one tap, no text walls.
   Assume the user is stressed, wearing gloves, or in poor light.
6. Battery matters: no polling loops, no wake locks, no timer-driven BLE scans. No continuous GPS on civilian
   phones. The rescuer phone may use GPS: one fresh fix per HQ sync (manual and automatic), never a
   location-updates subscription. One exception to "no polling": while the rescuer is on duty and the app is
   on screen, HQ sync runs every 10 s (SPEC §13.1); it stops when the app goes to the background.
7. Keep functions small and code readable — judges review the code.
8. Write commit messages in English, imperative mood.

## MVP scope (must work for the demo)

1. Civilian: profile form → encrypted locally; SOS button with 5-s cancel; "I'm safe, help relay" button.
2. Mesh gossip of signed records and commands across ≥ 3 phones (multi-hop, forced by demo allow-list).
3. Rescuer: key import, decrypt, prioritized list, hot/cold finder, `DOWNLOADED` command → node goes BEACON_ONLY.
4. Backend sync + dashboard map with victim statuses.

Stretch, in order: `RING` siren command, Quick Settings SOS tile, auto-relay via PendingIntent scan,
Guard mode (barometer `dh`, accelerometer trigger), body-shadow direction finding (RSSI vs compass azimuth),
RSSI neighbour graph on the dashboard.

## Demo script (5 minutes)

See [`docs/PLAN.md`](docs/PLAN.md#demo-script-5-min). Topology `A ↔ B ↔ C ↔ D` is enforced by the demo allow-list.

## Known limitations (be upfront in docs and pitch)

- Bluetooth through concrete and rebar: a few to ~20 m. The system narrows the search area;
  final location comes from the siren, dogs or acoustic devices.
- Works only if the app was installed and the profile filled in before the disaster.
- Android only.
- Health data is a special category under RODO/GDPR: explicit consent at profile creation.
- The BLE beacon is unauthenticated (spoofable); records and commands are signed. Spoofed SOS/RESCUER beacons can
  wake auto-relays or turn a `BEACON_ONLY` mesh back on (battery cost).
- Nearby peer identity (`nodeId` in endpointInfo) is not authenticated; anyone can make keys and signed fake SOS
  records. See SPEC §19.
- Set `RM_API_KEY` for any demo on a shared network: the default `rubblemesh-demo` is public (it is in the APK).
