# RubbleMesh — Technical Specification v1

Status: **draft until the 16:00 checkpoint on 2026-12-05, frozen after it.**
After the freeze, any wire-format change must: change `/protocol`, bump `Protocol.VERSION`, update this
file and the test vectors in the same commit, and be announced in the team chat.

Conventions used everywhere below:

- All multi-byte integers are **little-endian**. Java/Kotlin: always `ByteBuffer.order(LITTLE_ENDIAN)`,
  never `DataOutputStream` (big-endian).
- `u8/u16/u32` are unsigned: mask in Java (`& 0xFF`, `& 0xFFFF`, `& 0xFFFFFFFFL`).
- `str` = `u8 length` + UTF-8 bytes, with the stated maximum byte length.
- `nodeId` is shown as 12 lowercase hex chars; the **short id** (first 4 hex chars) is what the UI shows.
- Time: `unix s` = seconds since epoch, `unix ms` = milliseconds.

---

## 0. Decisions that differ from the first concept

| # | Decision | Why |
|---|---|---|
| D1 | One shared Java module `/protocol` used by Android **and** backend | No Kotlin/Java drift in encoders and priority |
| D2 | Beacon is non-connectable, 27-byte payload with a 2-byte magic | `0xFFFF` is used by many test devices; filter must be exact |
| D3 | `minutesSinceTrigger` instead of seconds | uint16 seconds overflow after 18 h; rescue lasts 72 h+ |
| D4 | Every record is signed by a per-node Ed25519 key; `nodeId = SHA-256(pubKey)[0..6)` | HPKE gives secrecy, not authenticity: anyone could overwrite a victim's record |
| D5 | Rescuer commands travel through the gossip, not only over a direct link | In the demo, A is out of the rescuer's range |
| D6 | Commands are bound to the target's SOS session (`targetCreatedAt`), not to a 5-minute clock window | Victim clocks may be wrong; multi-hop adds delay |
| D7 | `BEACON_ONLY` only when **all** SOS records the node holds were downloaded | Otherwise a node cuts off victims deeper in the rubble |
| D8 | HQ receives derived fields (score, tags, position, status) and the profile only as the record's HPKE ciphertext, which it cannot open; the dashboard decrypts it in the browser with the rescuer key (§13.7) | Health data must not be stored in plaintext on the server, but HQ staff need the profile too |
| D9 | Relays are started manually ("I'm safe, help relay") for MVP | IDLE phones do not listen; auto-wake is a stretch goal |
| D10 | Demo mode with an allow-list of peers | In one room every phone reaches every other; multi-hop would be invisible |
| D11 | Key generation is a Gradle task on Tink Java, not Python | Python Tink has no Windows wheels as far as we know; one library = one keyset format |
| D12 | No `has-medical` bit in the clear beacon | It is health data broadcast to anyone |
| D13 | Nearby links stay open after the initial sync; new items are pushed over them. A quiet link (30 s) is rotated out only when all 3 slots are taken and a waiting peer's BLE `dataHash` differs from ours | Field-tested in `spike-mesh`: reconnecting costs seconds per hop, open links make `RING` and `DOWNLOADED` near-instant across hops |
| D14 | `BEACON_ONLY` turns the mesh back on for 60 s after each rescuer beacon sighting (same window as the 100 ms boost) | Otherwise a victim that has switched to `BEACON_ONLY` can never receive `RING` (demo step 5) |
| D15 | The Android gossip store is one binary snapshot file instead of Room | ≤ 500 signed records and ≤ 1000 commands, no plaintext profiles; avoids KSP/Room build risk. Items are re-validated on load |
| D16 | **Protocol v2** (2026-12-05): records carry up to 8 BLE neighbours; beacon flag bit 2 = auto-relay | The HQ neighbour graph needs node-to-node RSSI, and that reaches HQ only inside a signed, gossiped record. v1 and v2 phones ignore each other |
| D17 | Guard mode runs in its own `specialUse` foreground service, not in `NodeService` | It must run in `IDLE`, where `NodeService` is stopped by design |

---

## 1. System overview

```
 Civilian phones (SOS / RELAY)              Rescuer phone                     HQ
 ┌────────────┐  Nearby gossip  ┌────────┐  Nearby gossip  ┌──────────┐  HTTPS   ┌─────────────┐
 │ A (SOS)    │◀──────────────▶│ B relay │◀──────────────▶│ D rescuer │────────▶│ Spring Boot │
 │ BLE beacon │                 └────────┘                 │ decrypt,  │ /api/sync│ H2 + SSE    │
 └────────────┘        ▲ BLE beacon (RSSI) ────────────────│ finder    │          │ dashboard   │
                                                            └──────────┘          └─────────────┘
```

Two independent radio channels:

1. **BLE beacon** — tiny, plaintext, always on in active modes. Used for presence, position hint and RSSI.
2. **Nearby Connections** — bidirectional sessions that gossip signed records and commands.

---

## 2. Roles and node modes

Role is chosen on first launch: **Civilian** or **Rescuer**. The Rescuer role is only usable after a
rescuer key bundle has been imported (§3).

| Mode | Beacon | Beacon interval | Mesh gossip | BLE scan |
|---|---|---|---|---|
| `IDLE` (0) | off | — | off | off; civilians with auto-relay on: OS-held PendingIntent scan for SOS beacons (§15.4) |
| `SOS` (1) | on | 1 s; **100 ms** for 60 s after the last rescuer sighting, or while Nearby sees a rescuer phone (fast finder, §10) | on | `LOW_POWER`, continuous, filtered |
| `RELAY` (2) | on | 1 s; **100 ms** for 60 s after the last rescuer sighting, or while Nearby sees a rescuer phone | on | `LOW_POWER`, continuous, filtered |
| `BEACON_ONLY` (3) | on | 1 s; **100 ms** for 60 s after the last rescuer sighting, or while Nearby sees a rescuer phone | off; **on** for 60 s after the last rescuer sighting (D14) | `LOW_POWER`, continuous, filtered |
| `RESCUER` (4) | on | 250 ms | on | `BALANCED` (list) / `LOW_LATENCY` (finder) |

Transitions (owned by `ModeController`):

```
IDLE ──SOS button / tile──▶ SOS ──all held SOS records downloaded (§8.3)──▶ BEACON_ONLY
BEACON_ONLY ──an SOS record arrives that nobody downloaded yet (§8.3)──▶ SOS
IDLE ──"I'm safe, help relay"──▶ RELAY
IDLE ──SOS beacon heard (auto-relay, §15.4)──▶ RELAY (autoRelay = true)
IDLE ──Guard countdown not answered (§15.4)──▶ SOS
SOS  ──cancel within 5 s──▶ IDLE
any civilian mode ──"I'm rescued" (hold 2 s)──▶ IDLE
```

- Entering `SOS` sets `createdAt = now` (unix s) and captures position once (§5).
- Leaving `IDLE` starts the foreground service `NodeService`; returning to `IDLE` stops it.
- Returning to `IDLE` (cancel, "I'm rescued", relay stopped) first **retires** the own record: if it is not `IDLE`
  yet, the node signs a final record with mode `IDLE`, `createdAt = 0` and no profile, keeps the mesh up until a
  peer has it (the radio confirmed a frame carrying it, or a peer's `INVENTORY` lists it), at most 60 s, then stops.
  A fixed window is not enough: a link that died unnoticed (Nearby notices after ~30 s) swallows the record.
  Without it a cancelled or finished SOS would stay in every store as a phantom victim and block other nodes'
  `BEACON_ONLY` (§8.3). Beacon and scan stop at once.
- The rescuer list shows, for a victim not heard over BLE right now, how many minutes have passed since its newest
  sign (last beacon heard, or its last signed record's `version`); red after 5 min. A lost final record cannot be
  ruled out, so old news must look old.

---

## 3. Identity and keys

| Key | Type | Where generated | Where stored |
|---|---|---|---|
| Node signing key | Ed25519 (raw 32-byte keys, 64-byte signatures) | each phone, first launch | private key encrypted with the local AEAD key |
| Local AEAD key | Tink `AES256_GCM` keyset | each phone, first launch | `AndroidKeysetManager`, master key in Android Keystore |
| Rescue HPKE keypair | Tink HPKE `DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_128_GCM_RAW` | `generateKeys` task | public: `keys/public/hpke_public.json` (committed); private: rescuer bundle |
| Rescue command key | Ed25519 raw | `generateKeys` task | public: `keys/public/command_public.b64` (committed); private: rescuer bundle |

- `nodeId = SHA-256(nodePublicKey)[0..6)`.
- Ed25519: use `com.google.crypto.tink.subtle.Ed25519Sign` / `Ed25519Verify` (raw keys, no Tink prefix).
- HPKE: Tink `HybridEncrypt` / `HybridDecrypt`, with the `_RAW` template so there is no 5-byte Tink prefix.
  Check the template name against the pinned Tink version.
- Pin one exact Tink version in both Gradle builds: `tink-android` on Android, `tink` on the backend.

### Key generation

```bash
cd backend && ./gradlew generateKeys
# writes:
#   keys/public/hpke_public.json        (commit — public)
#   keys/public/command_public.b64      (commit — public)
#   keys/private/rescuer_bundle.json    (git-ignored — share privately, never commit)
```

`rescuer_bundle.json` = `{ "hpkePrivateKeyset": <Tink JSON keyset>, "commandPrivateKey": <base64 32 bytes> }`.

Run it **once** for the whole team. Everyone builds against the same public keys.
The Android build copies `keys/public/*` into assets and fails with a clear message if they are missing.

### Rescuer provisioning

Choosing "Rescuer" opens an import screen. The bundle comes from `adb push rescuer_bundle.json /sdcard/Download/`
and is opened through the system file picker (SAF). It is re-encrypted with the local AEAD key, and the app asks the
user to delete the source file. Without a bundle, the rescuer screens are not reachable.

---

## 4. BLE beacon

### 4.1 Advertising settings

- Use `BluetoothLeAdvertiser.startAdvertisingSet` (API 26) with
  `AdvertisingSetParameters`: `setLegacyMode(true)`, `setConnectable(false)`, `setScannable(false)`,
  `setTxPowerLevel(TX_POWER_HIGH)`, interval from §2 (`INTERVAL_HIGH` = 1 s, `INTERVAL_MEDIUM` = 250 ms,
  `INTERVAL_LOW` = 100 ms).
- `AdvertiseData`: only `addManufacturerData(0xFFFF, payload)`; no device name, no TX power level, no service UUIDs.
- Non-connectable legacy advertising has no Flags field, so the manufacturer payload can be **27 bytes**
  (31 − 2 AD header − 2 company id).
- Update fields with `AdvertisingSet.setAdvertisingData()`. Change the interval by stopping and restarting the set.
- **Fallback (decide at the 16:00 checkpoint):** if a demo phone rejects 27 bytes, drop `flags`, shorten
  `magic` to 1 byte and `dataHash` to 3 bytes → 24 bytes.

### 4.2 Payload v2 (27 bytes)

| Offset | Size | Field | Type | Notes |
|---|---|---|---|---|
| 0 | 2 | magic | bytes | `0x52 0x4D` ("RM") |
| 2 | 1 | version | u8 | `2` (= `Protocol.VERSION`) |
| 3 | 6 | nodeId | bytes | §3 |
| 9 | 1 | mode | u8 | §2 numeric values |
| 10 | 1 | battery | u8 | percent, 0–100 |
| 11 | 1 | txPower1m | i8 | dBm at 1 m; default `-59` (no per-model calibration in MVP) |
| 12 | 2 | dx | i16 | metres east of the grid cell's SW corner (§5) |
| 14 | 2 | dy | i16 | metres north of the grid cell's SW corner |
| 16 | 1 | floor | i8 | `-128` = unknown |
| 17 | 2 | dh | i16 | height change at collapse, decimetres, negative = fell; `0` = unknown |
| 19 | 1 | accuracy | u8 | metres, capped at 255; `0` = position from home address |
| 20 | 2 | minutesSinceTrigger | u16 | saturates at `0xFFFF`; `0` when not triggered |
| 22 | 4 | dataHash | bytes | §9.4 |
| 26 | 1 | flags | u8 | bit 0 `positionValid`, bit 1 `hasProfile`, bit 2 `autoRelay` (relay that woke itself on an SOS, §15.4); other bits 0 |

When to update the payload: when `minutesSinceTrigger` ticks (once a minute), when the battery crosses a whole percent,
when the mode changes, or when `dataHash` changes (debounced 5 s). Do not update it every second.

### 4.3 Scanning

- One `ScanFilter`: `setManufacturerData(0xFFFF, [0x52,0x4D,0x02], [0xFF,0xFF,0xFF])`.
  The finder adds the target `nodeId` to the filter (bytes 3–8).
- The scan runs continuously. **Never** time it with your own timers: the controller does the duty cycle
  in `LOW_POWER` (~0.5 s of every 5 s). Android silently blocks an app that starts a scan more than 5 times in 30 s,
  so restart a scan at most 4 times per 30 s.
- Unfiltered scans return nothing while the screen is off; always pass the filter.
- Never identify a device by its BLE MAC address: Android randomizes it. Use `nodeId`.

---

## 5. Position and height

### 5.1 Encoding (shared code in `/protocol`, `Position`)

```
k       = π/180 × 6_371_000                       // metres per degree of latitude
cellLat = floor(lat × 10) / 10
cellLon = floor(lon × 10) / 10
dy      = round((lat − cellLat) × k)
dx      = round((lon − cellLon) × k × cos(cellLat in radians))   // cos of the CELL's south edge, both sides
```

### 5.2 Decoding (rescuer)

The rescuer takes its own GPS position and the 9 candidate cells around its own cell (±0.1° in each axis).
It decodes the victim position for each candidate and picks the one **closest to the rescuer**.
This is correct as long as the victim is within ~3.5 km of the rescuer.

### 5.3 Capture at trigger (once, no continuous GPS)

This section is about the civilian phone. The rescuer phone also takes a fresh fix for every HQ sync (§13.1).

1. `FusedLocationProviderClient.getLastLocation()`. If it is older than 30 min or null, call
   `getCurrentLocation(PRIORITY_BALANCED_POWER_ACCURACY)` with a 10 s timeout.
2. If that fails and the profile has a home position, use it (`accuracy = 0`).
3. Otherwise set `positionValid = 0`.

Capture the position in the foreground activity at the moment SOS is pressed, before starting the service.
That way background-location permission is not needed.

- **Floor:** taken from the profile only if the position source is the home address, or the location is within 100 m
  of home. Otherwise `-128`.
- **Home position:** geocode the address when the profile is saved (Geocoder needs network). Store lat/lon.
  Never geocode at trigger time.

### 5.4 Height (stretch S2)

`dh` requires barometer history from *before* the collapse, which only exists when the opt-in "Guard" service
(§15.4) is running. Without it, `dh = 0`.

```
dh_dm = round(83 × (median(p[t−120 s .. t−10 s]) − median(p[t+50 s .. t+60 s])))   // 8.3 m/hPa × 10
```

Skip ±10 s around the event: slamming doors and pressure waves produce outliers.
Never compare absolute pressure between phones.

Implementation (`location/Barometer.kt`): the event time `t` is the moment Guard's shaking trigger fired. `dh` is
computed 72 s after it (60 s window + one 10-s batching interval + margin); each window needs ≥ 3 samples, otherwise
`dh` stays `0`. It is attached to an SOS session that starts up to 5 min after the shaking (or 30 s before it, for an
SOS pressed during the shaking), and the record is re-signed with it.

---

## 6. Profile

### 6.1 ProfileV1 (plaintext, never leaves the phone unencrypted)

| Field | Type | Notes |
|---|---|---|
| profileVersion | u8 | `1` |
| birthYear | u16 | `0` = unknown |
| adults | u8 | people in household ≥ 14 y |
| children | u8 | people in household < 14 y |
| medFlags | u16 | bit 0 INSULIN, 1 CRITICAL_MEDICATION, 2 PREGNANT, 3 REDUCED_MOBILITY, 4 HEARING_IMPAIRED |
| homeFloor | i8 | `-128` unknown |
| homeLatE6 | i32 | microdegrees; `Integer.MIN_VALUE` = unknown |
| homeLonE6 | i32 | microdegrees |
| displayName | str ≤ 48 | |
| medicalNotes | str ≤ 160 | free text: allergies, medication names |
| emergencyContact | str ≤ 24 | phone number |

### 6.2 Storage and encryption

- **Owner copy:** ProfileV1 bytes encrypted with the local AEAD key (§3), in app-private storage.
  This lets the owner edit the profile.
- **Shared copy:** `HybridEncrypt(profileBytes, contextInfo = "RM1" ‖ nodeId)` with the rescue HPKE public key.
  It is recomputed every time the profile is saved and becomes the `ciphertext` of the node's record.
  Binding to `nodeId` stops anyone from moving a ciphertext into another record.
- Consent: the profile form requires an explicit checkbox for health data (RODO/GDPR art. 9) before saving.
  Store `consentAt` locally.
- Never log profile fields. Never put them in crash reports, toasts or notifications.
- Never keep them in the Activity's saved instance state (`rememberSaveable`, `onSaveInstanceState`): the system
  stores that unencrypted. The profile form uses plain `remember`; unsaved edits are lost on rotation.
- A new home address that cannot be geocoded clears the stored home position; an SOS without GPS must never fall
  back to the previous home.

---

## 7. NodeRecord v2

| Offset | Size | Field | Type | Notes |
|---|---|---|---|---|
| 0 | 1 | format | u8 | `2` |
| 1 | 6 | nodeId | bytes | must equal `SHA-256(pubKey)[0..6)` |
| 7 | 8 | version | i64 | unix ms of the owner's last change |
| 15 | 8 | createdAt | i64 | unix s of SOS trigger; `0` = never triggered (relay) |
| 23 | 27 | beacon | bytes | beacon snapshot with `dataHash` and `minutesSinceTrigger` **zeroed** |
| 50 | 32 | pubKey | bytes | node Ed25519 public key |
| 82 | 2 | ctLen | u16 | `0` = no profile (relay); max 1024 |
| 84 | ctLen | ciphertext | bytes | §6.2 |
| 84+ctLen | 1 | nNeighbours | u8 | 0–8 |
| 85+ctLen | 7·n | neighbours | n × (`nodeId[6]`, `rssi i8`) | BLE nodes heard in the last 60 s, strongest first (RSSI in dBm) |
| 85+ctLen+7n | 64 | signature | bytes | Ed25519 by the node key over everything before it |

- The owner bumps `version` only for meaningful changes: mode change, position capture, profile save,
  battery crossing a 10 % boundary, `dh` measured, or a change in **which** neighbours it hears (debounced 10 s;
  RSSI changes alone never re-sign). Zeroing `dataHash`/minutes in the snapshot prevents an endless
  version → hash → beacon → version loop.
- **Validation** (every receiver, before storing): format known, `nodeId` matches `pubKey`, signature valid,
  `ctLen ≤ 1024`, `nNeighbours ≤ 8`. Drop invalid records silently (count them in the debug screen).
- **Merge:** per `nodeId`, keep the higher `version`; if equal, keep the existing one.
- **Local metadata (not on the wire):** `receivedAt`, `receivedFrom` (peer nodeId) — used for "via B" in the demo.
- **Limits:** at most 500 records. When full, a new record evicts the oldest `receivedAt` among `createdAt = 0`
  records, then the oldest `receivedAt` among SOS records that already have a `DOWNLOADED` command. An SOS record
  nobody downloaded is never evicted (nor the node's own record): the new record is dropped instead. Anyone can make
  node keys, so a flood of fresh fake SOS records must not push out real victims who called first.

---

## 8. Rescuer commands

### 8.1 Command v1 (102 bytes)

| Offset | Size | Field | Type | Notes |
|---|---|---|---|---|
| 0 | 1 | format | u8 | `1` |
| 1 | 8 | commandId | bytes | random |
| 9 | 1 | kind | u8 | 1 `DOWNLOADED`, 2 `RING`, 3 `RING_STOP` |
| 10 | 6 | targetNodeId | bytes | |
| 16 | 8 | targetCreatedAt | i64 | the target record's `createdAt`; binds the command to one SOS session |
| 24 | 8 | issuedAt | i64 | unix s, display only |
| 32 | 6 | rescuerId | bytes | rescuer's nodeId |
| 38 | 64 | signature | bytes | Ed25519 by the **rescue command key** over `[0, 38)` |

### 8.2 Propagation

Commands are gossiped like records (§9). Every node verifies the signature against the bundled command public key
and drops invalid commands. Commands are kept for 24 h counted from the local `receivedAt`, so no node relies on its
clock being right. Limit: 1000 commands. The ids of commands dropped by age or by the limit are remembered
(in memory, up to 4000), so a peer that received the command later cannot hand it back again.

When a node receives a **new** command, it pushes it immediately to all connected peers and bypasses the reconnect
cooldown (§9.3). That keeps `RING` latency low across hops.

### 8.3 Execution by the target

A node executes a command when all of these hold: the signature is valid, `targetNodeId == me`,
`targetCreatedAt == my createdAt`, and the `commandId` has not been seen before.

- `DOWNLOADED` — mark own record as downloaded. The node switches `SOS → BEACON_ONLY` once **every** record it holds
  with `createdAt ≠ 0` (its own and relayed ones) has a matching `DOWNLOADED` command. Relays learn about
  `DOWNLOADED` for others through the same gossip. A `BEACON_ONLY` node that receives an SOS record nobody
  downloaded yet (while its mesh is on, D14) goes back to `SOS`, so its mesh stays on until a rescuer has that record.
- `RING` — siren for 30 s (§15.3). `RING_STOP` stops it.

Replaying an old command can only affect the same SOS session, and all commands are safe to repeat.

---

## 9. Gossip over Nearby Connections

### 9.1 Discovery

- `serviceId = "app.rubblemesh.v1"`, `Strategy.P2P_CLUSTER`. Advertise and discover at the same time
  in `SOS`, `RELAY` and `RESCUER`.
- `endpointInfo` (10 bytes): `magic(2) ‖ version(1) ‖ nodeId(6) ‖ mode(1)`. Ignore endpoints with another magic.
- Accept every incoming connection automatically, without an auth-token UI. All content is signed (§7, §8).

### 9.2 Who connects

On discovering peer `P`:

1. If demo mode is on and `P` is not allow-listed (§16), ignore it.
2. If there are already 3 active connections, wait.
3. If `P`'s latest BLE beacon `dataHash` equals mine and nothing new has arrived since the last session with `P`, skip.
4. If a session with `P` ended less than 15 s ago, wait, unless something new has arrived locally since then.
5. **Tie-break:** only the node with the smaller `nodeId` (unsigned, byte by byte) calls `requestConnection`.
   Fallback: if the larger node has seen `P` for more than 20 s (+ 0–5 s random jitter) with no incoming connection,
   it initiates.

### 9.3 Session

Frames are `BYTES` payloads: `type u8 ‖ body`. Each frame is at most 30 000 bytes
(Nearby limit `MAX_BYTES_DATA_SIZE` is ~32 KB).

| Type | Name | Body |
|---|---|---|
| `0x01` | HELLO | `protocolVersion u8, nodeId[6], mode u8` |
| `0x02` | INVENTORY | `u16 nRec, nRec × (nodeId[6], version i64), u16 nCmd, nCmd × commandId[8]` |
| `0x03` | RECORDS | `u16 count, count × (u16 len, NodeRecord)` |
| `0x04` | COMMANDS | `u16 count, count × Command` |
| `0x05` | DONE | empty |

Flow:

1. Both sides send `HELLO` and then `INVENTORY`.
2. After receiving the peer's `INVENTORY`, each side sends the records the peer lacks or has older,
   and the commands the peer lacks. Batch them into frames of ≤ 30 KB, then send `DONE`.
3. Each side validates and merges what it receives, recomputes `dataHash`, and updates its beacon.
4. The link stays open (D13). `DONE` only marks the end of the initial sync.
5. Items that arrive while a session is open are pushed right away in a new `RECORDS`/`COMMANDS` frame.
   Per peer, each side tracks what the peer is known to hold (its `INVENTORY`, plus everything sent to it or received
   from it), so an item never crosses the same link twice and nothing loops.
6. A frame the transport reports as not delivered (`sendPayload` failure, transfer `FAILURE`/`CANCELED`) does not
   count as held: its items are sent again at once, at most 3 times in a row (reset when the peer is heard). A lost
   `INVENTORY` is sent again the same way. 3 failed sends in a row close the link; the reconnect resyncs from
   inventories.
7. A peer that sends more than 10 frames, records or commands that fail validation is disconnected.

The rescuer takes part as a normal peer in mode `RESCUER`. It does not publish its own record.

### 9.4 dataHash

```
input  = for each record sorted by nodeId (unsigned): nodeId ‖ version(i64 LE)
         ‖ 0xFF
         ‖ for each commandId sorted (unsigned): commandId
dataHash = SHA-256(input)[0..4)
```

### 9.5 Transport robustness (Nearby edge cases)

- **Data before `onConnectionResult`:** the peer may send its first frame as soon as *its* side finishes the
  handshake, before our `CONNECTED` callback has run. Accept payloads from endpoints whose handshake is still in
  progress (known from `onConnectionInitiated`); do not drop them.
- **One phone, several endpointIds:** the same device can be discovered under more than one `endpointId`.
  Key peers by `nodeId` (from `endpointInfo`) and never open a second connection to a `nodeId` that is
  already connected or connecting.
- **Retries:** if `requestConnection` fails or a connection drops, retry with backoff 3 s, 6 s, 9 s … capped at
  30 s, plus 0–5 s random jitter drawn once per retry, for as long as the endpoint stays discovered. The jitter keeps
  two phones from calling each other, or the same third phone, in lockstep: a phone placing a Bluetooth call cannot
  answer one (field logs: every failed call overlapped an outgoing call of the callee). Reset the counter on success;
  cancel pending retries in `onEndpointLost`. A peer found under a new `endpointId` (it restarted its radio) starts again with no backoff.
- **Call over every medium** (default `ConnectionOptions`): Nearby picks Bluetooth Classic, BLE or Wi-Fi LAN.
  BLE-only calls (`setLowPower(true)`) never connected between a Galaxy M32 and a Lenovo Tab M11 (L2CAP and GATT
  both failed on both sides), while Bluetooth Classic linked in ~3 s with Wi-Fi off and Wi-Fi LAN in ~1 s. Some
  phones may still show a Bluetooth pairing dialog on a Classic call (seen in an earlier field test, not on this pair):
  a known limitation. Advertising and discovery stay at full power: their `setLowPower` also lowers TX power and the
  scan duty cycle, and phones side by side did not find each other in 20 s.
- **One outgoing call at a time, 10 s timeout:** a `requestConnection` that does not connect does not fail by itself;
  it hangs until cancelled, and parallel calls hang together while the phone stops answering others. Links that work
  come up in under 4 s. When several peers are due, the one with the fewest failed calls goes first, so an
  unreachable phone does not hold the radio while a reachable one waits.
- **Incoming calls win:** when all slots are taken and a peer calls us, our own pending call is cancelled (not counted
  as a failure) to make room, before a quiet link is rotated out. A call from a peer we are calling under an older
  `endpointId` also replaces that call.
- **Idempotent start:** `STATUS_ALREADY_ADVERTISING`, `STATUS_ALREADY_DISCOVERING` and
  `STATUS_ALREADY_CONNECTED_TO_ENDPOINT` are not errors. Ignore them. Any other failure of `startAdvertising` or
  `startDiscovery` is retried every 5 s while the mesh runs.
- **Early frames:** at most 64 frames are buffered before `onConnectionResult`; more drop the link.
- **Ownership:** `NearbyTransport` and the BLE advertiser/scanner live in `NodeService`, never in an Activity or
  ViewModel. Swiping the app out of Recents must not stop relaying or the beacon. The UI only observes state.

---

## 10. Hot/cold finder (rescuer)

- The rescuer's own beacon is on (`mode = RESCUER`), so the target switches to 100 ms advertising (§2).
  Expect up to ~10 s before the speed-up, because the target scans in `LOW_POWER`.
- Scan with `SCAN_MODE_LOW_LATENCY`, `CALLBACK_TYPE_ALL_MATCHES`, filter on magic + target `nodeId`.
  Start the scan once when the screen opens; never restart it in a loop.
- The screen shows the target's packets per second (last 5 s), so a starved radio is visible: a 100-ms beacon
  should give several per second. "Signal lost" only after 20 s without a packet: some phones pass one packet
  every few seconds.
- Signal pipeline:
  1. `m` = median of the last 5 RSSI samples
  2. `s = 0.3·m + 0.7·s_prev` (EMA)
  3. `peak = max(peak, s)` for this target in this finder session
  4. **heat** = `clamp((s − peak + 20) / 20, 0, 1)` → background colour blue (0) → red (1), beep rate 1–10 Hz
  5. **trend** = `s(now) − s(now − 2.5 s)`: arrow ▲ if > +2 dB, ▼ if < −2 dB, otherwise ●
- Distance zone (small secondary text only): `d = 10^((txPower1m − s) / 30)`, `n = 3`,
  shown as `>10 m`, `3–10 m`, `1–3 m`, `here`.
- Heat is relative to the observed peak, so no per-phone calibration is needed. RSSI differs by 5–8 dB between
  advertising channels, which is why the median is mandatory.
- Buttons: `RING`, `RING_STOP` (§8), each at least 56 dp tall.

### 10.1 Body-shadow direction (stretch)

Hot/cold says *warmer or colder*, not *which way*. The rescuer's body supplies the direction: 2.4 GHz barely passes
through a human body, so with the phone held upright against the chest the target's RSSI is highest while the
rescuer **faces** it and lowest with the back to it (typically 5–15 dB apart).

1. "Direction: turn 360°" starts a sweep. `TYPE_ROTATION_VECTOR` runs only while the finder is open.
2. Heading = where the back of the phone points: `atan2(−R[2], −R[5])` from the rotation matrix
   (fallback for a phone lying flat: its top edge, `atan2(R[1], R[4])`).
3. Each sighting is binned by heading into 12 sectors of 30°. The sweep ends when 10 sectors have ≥ 2 samples.
4. Per sector: median RSSI (channel jumps), then 1-2-1 circular smoothing. The best sector, refined by parabolic
   interpolation with its neighbours, is the bearing. Contrast = best − worst smoothed sector:
   ≥ 6 dB "clear", ≥ 3 dB "weak", otherwise "no clear direction".
5. The screen then shows an arrow rotated by `bearing − currentHeading` ("Turn right 40°", "Straight ahead").

Code: `ble/DirectionSweep.kt` (pure, unit-tested), UI in `ui/finder`.

---

## 11. Priority score (in `/protocol`, `Priority`)

```
base  = 3·[children > 0]
      + 2·[birthYear ≠ 0 and currentYear − birthYear ≥ 70]
      + 3·[INSULIN or CRITICAL_MEDICATION]
      + 2·[PREGNANT]

score = base + min(72, floor((now − createdAt) / 3600)) + 2·[battery < 20]
```

Sort by `score` descending, then `createdAt` ascending. The same Java code runs on the rescuer phone and on HQ.
Keep the formula transparent: no ML.

Tags derived from the profile (sent to HQ instead of the profile):
`CHILD`, `ELDERLY`, `CRITICAL_MEDICATION`, `PREGNANT`, `REDUCED_MOBILITY`, `HEARING_IMPAIRED`.

---

## 12. Rescuer app

- **Victim list:** records with `createdAt ≠ 0`. Profiles are decrypted on demand and cached in memory only.
- **Card:** short id, score, tag icons, floor, `dh`, distance and bearing from the rescuer, battery,
  minutes since trigger, "via <short id>". Tap the card for name, notes and emergency contact.
- **Card actions:** `Mark downloaded` (issues `DOWNLOADED`), `Find` (§10), `Ring`.
- **Auto-downloaded** (Settings → HQ, off by default so the demo shows the button): after a successful sync, the
  phone issues `DOWNLOADED` for every uploaded SOS victim that HQ lists in `stored` (§13.1) and that has none yet.
  HQ holding the data is as safe as the rescuer holding it, so the victim's phone may stop spending battery.
  Commands are signed with the rescuer key, which HQ never has: only the phone can issue them.
- **Helpers:** records with `createdAt = 0` appear in a separate grey "relays" section.
- Battery, mode, minutes and signal come from the live beacon only when it was heard in the last 60 s;
  otherwise from the record.
- **Mesh graph:** who is connected through whom. This phone in the centre; victims red (green once downloaded),
  relays grey, rescuers blue. Solid edge = a Nearby link of this phone (open now, or a record arrived over it);
  dashed edge = BLE hearing from the nodes' signed neighbour lists and this phone's own scan, labelled in dBm.
  Tap a node to highlight the route its data took: a direct Nearby peer is one hop; otherwise the route starts at
  the peer that handed us its record (`receivedFrom`) and continues along BLE hearing from there. Labels show the decrypted name
  (`displayName`) or the short id; a "Show names" switch toggles them. Names stay in memory on this phone only.
- **Sync to HQ:** a button, plus automatic syncs while on duty: when the network becomes available
  (ConnectivityManager callback), when the mesh brings news (at most every 10 s), and every 10 s while the app
  is on screen (lifecycle `STARTED`; stops in the background, no wake lock). The HQ URL and API key are set in
  Settings.

---

## 13. HQ backend API

Spring Boot 3, Java 21, H2 file DB at `backend/data/hq` (git-ignored). Every endpoint requires the header
`X-Api-Key` (or the query parameter `key`, because the browser's `EventSource` cannot send headers). The value comes from env `RM_API_KEY` (demo default in `application.yml` for local runs only; HQ logs a warning when it runs
with it, and refuses to start with an empty key). The filter is fail-closed: only the dashboard's own files
(`/`, `/index.html`, `/app.js`, `/profile.js`, `/style.css`, `/favicon.ico`, matched exactly) are public, so path parameters
(`/api;x/…`) or dot segments cannot skip it.

### 13.1 `POST /api/sync`

```json
{
  "rescuerId": "a1b2c3d4e5f6",
  "sentAt": 1764939600,
  "victims": [{
    "nodeId": "0f1e2d3c4b5a",
    "recordVersion": 1764939512345,
    "createdAt": 1764939000,
    "lat": 52.2297, "lon": 21.0122, "accuracyM": 25,
    "floor": 3, "dhDm": -62,
    "battery": 41, "mode": "BEACON_ONLY",
    "tags": ["CHILD", "CRITICAL_MEDICATION"],
    "basePriority": 6,
    "observedAt": 1764939590,
    "lastRssi": -78,
    "profileCt": "bkZBZDew0Nvq…"
  }]
}
```

`lat/lon/accuracyM/floor/lastRssi` may be `null`. `profileCt` is the record's profile ciphertext (§6.2), base64,
exactly as gossiped; `null` when the record has no profile.

Optional `links` (RSSI neighbour graph, §14), next to `victims`:

```json
"links": [
  { "from": "0f1e2d3c4b5a", "to": "a1b2c3d4e5f6", "rssi": -71, "observedAt": 1764939512, "fromMode": "RELAY" }
]
```

Optional `rescuer`: the rescuer phone's own GPS position. Every sync, manual or automatic (§12), first takes a
fresh fix: last known location if under 10 s old, else `getCurrentLocation(PRIORITY_HIGH_ACCURACY)` with a 10 s
timeout. The same fix is used to decode the victims' positions in that upload. Omitted when no fix came in time
(HQ then keeps the previous one and its time), and never filled from the profile's home address. No
location-updates subscription: while on duty, auto-sync runs every 10 s with the app on screen, and in the
background only when the mesh brings news (at most every 10 s), so the dot then moves less often.
Without background-location permission Android may refuse a fix while the app is not visible; that sync then
goes out without `rescuer`.

```json
"rescuer": { "lat": 52.2301, "lon": 21.0119, "accuracyM": 12 }
```

`links`: one entry per directed pair: every neighbour in every record the rescuer holds (`observedAt` = record version in s,
`fromMode` = the record's mode), plus what the rescuer phone itself heard in the last 2 min (`from` = rescuerId,
`fromMode = RESCUER`). Node ids and RSSI only.

Response: `{ "accepted": <victims>, "stored": [<nodeId>…], "acceptedLinks": <links>, "acceptedRescuer": 0|1 }`.
`stored` lists the node ids of the accepted (well-formed) victims, changed or not: HQ holds their data (§12 auto-downloaded).

Upsert by `nodeId`:

- Record fields are replaced only when `recordVersion` is higher.
- `observedAt` and `lastRssi` are replaced when `observedAt` is newer.
- `battery` and `mode` follow whichever of the two is newer (they come from the live beacon as well as the record).
- A new victim starts as `DETECTED`. Sync never changes the status, except that a newer record with another
  non-zero `createdAt` (a new SOS session of the same phone) starts again at `DETECTED`.
- The rescuer also uploads retired records (`createdAt = 0`, mode `IDLE`, §2). They update a known victim
  (its priority becomes 0) and never create one.
- `basePriority` is clamped to 0…10 (§11); `lat`/`lon` outside the valid range are stored as `null`.
- Links: upsert by `(from, to)`; replaced only when `observedAt` is newer. Malformed ids and self-loops are dropped,
  RSSI is clamped to −128…127, unknown modes become `RELAY`.
- Rescuer position: upsert by `rescuerId`, replaced only when `sentAt` is newer (`updatedAt = sentAt`).
  Malformed ids, missing or out-of-range `lat`/`lon` are dropped; a negative `accuracyM` becomes `null`.

- A report stamped more than 24 h ahead of the HQ clock (`recordVersion`/1000, `createdAt`, `observedAt`; `sentAt`
  for the rescuer position; `observedAt` for links) is dropped: one far-future value would freeze the row.
- The position is decoded on the rescuer phone against its own fix, so the first upload of a record may have none.
  A newer `observedAt` for the **same** `recordVersion` fills in `lat`/`lon`/`accuracyM` while the stored ones are
  `null` (important for `BEACON_ONLY` victims, whose record may not change for a long time).
- Profile ciphertext: upsert by `nodeId`, replaced only when `recordVersion` is newer. Malformed ids, bad base64 and
  ciphertexts shorter than 48 or longer than 1024 bytes are dropped. HQ has no private key and never decrypts it.
- At most 1000 victims and 4500 links per upload; a bigger one gets `413`.

Uploads may arrive out of order and repeat. Both must be harmless.

### 13.2 `GET /api/victims`

Array of `{ ...summary, "status": "DETECTED|TEAM_ASSIGNED|EXTRACTED", "priority": <score now>, "updatedAt": <unix s> }`,
sorted by §11.

### 13.3 `PATCH /api/victims/{nodeId}`

Body `{ "status": "TEAM_ASSIGNED" }`. Only forward transitions are allowed
(`DETECTED → TEAM_ASSIGNED → EXTRACTED`). Responses: `200`, `404` for an unknown node, `409` for a backward transition.

### 13.4 `GET /api/stream`

Server-Sent Events. Event `victim` with the same object as in `GET /api/victims`, sent after every upsert or status
change. Event `link` with one link object (§13.5) after every link upsert. Event `rescuer` with one rescuer object
(§13.6) after every rescuer position upsert. A comment heartbeat goes out every 15 s.
Each dashboard gets events in publish order (one queue per connection). At most 32 dashboards at once (`503` beyond);
one that falls 500 events behind is closed and reconnects. On (re)load the dashboard keeps any entry it already holds
in a strictly newer version (`updatedAt`, links `observedAt`) than the fetched list.

### 13.5 `GET /api/links`

Array of every stored directed link `{ from, to, rssi, observedAt, fromMode }`. The dashboard decides what is stale.

### 13.6 `GET /api/rescuers`

Array of `{ rescuerId, lat, lon, accuracyM, updatedAt }`, one per rescuer phone that ever sent a fix.

### 13.7 `GET /api/victims/{nodeId}/profile`

`{ nodeId, recordVersion, ciphertext }` (ciphertext base64, as uploaded in `profileCt`), or `404` when HQ has none.
Not pushed over SSE: the dashboard fetches it only when the operator opens a profile.

---

## 14. HQ dashboard

`backend/src/main/resources/static/`: plain HTML/JS with Leaflet, no build step.

- **Map:** marker colour = status, marker size = priority. Popup: short id, tags, floor, `dh`, minutes since trigger.
- **Rescuers on the map:** blue dots with a white rim and the short id, plus a faint GPS-accuracy circle
  (§13.6). Fixes older than 30 min are faded. A "Rescuers" button shows or hides them; the choice is kept in
  `localStorage`.
- **Side list:** sorted by priority, with status buttons (`Assign team`, `Extracted`) and `Profile`. Status chips
  above it (with counts) choose which statuses the list shows, kept in `localStorage`; the map and graph show everyone.
- **Profiles:** "Load rescuer key" reads `keys/private/rescuer_bundle.json` into the tab's memory (never uploaded,
  never in `localStorage`; reloading the page forgets it). `Profile` fetches the ciphertext (§13.7) and opens it in
  `profile.js` with WebCrypto: HPKE base mode, DHKEM(X25519, HKDF-SHA256), HKDF-SHA256, AES-128-GCM, `info` =
  `"RM1" ‖ nodeId`, Tink RAW output (`enc[32] ‖ ct`). The plaintext is shown in a dialog and removed from the page
  when it closes. The button shows "Rescuer key loaded"; clicking it again forgets the key after a confirmation.
- **People** (tab next to the map and graph): every victim as a card, same order and status filter as the side list,
  with the decrypted profile inline when the key is loaded and the status buttons. The side list is hidden there
  (same victims) and its status filter moves into the tab. One fetch per record version, kept in memory only and
  dropped when the key changes; the cards leave the page when another tab is opened. Needs a browser with WebCrypto X25519 (Firefox 130+, Chrome 133+, Safari 17+).
- **Mesh graph** (tab next to the map): who hears whom over BLE. Nodes: victims (status colour), relays (grey),
  rescuers (blue squares). Both directions of a pair merge into one edge labelled with the best RSSI; a stronger
  signal pulls the nodes closer in a force layout. The live mesh is drawn bright, the rest faded: a node is live while HQ
  had news of it in the last 10 min, it is not `IDLE` and, for a victim, not `Extracted` (a `BEACON_ONLY` victim
  stays live: it still waits for rescue) (a current link, a beacon sighting, a
  rescuer fix); a record link is current while it is in its node's newest record, a rescuer's own sighting for 3 min.
  An edge is live when it is current and both its nodes are live. Plain SVG, no library.
  It needs no GPS, so it works indoors where the map has no points.
- **AI analysis** (tab, optional, needs internet and `ANTHROPIC_API_KEY` on the HQ machine): `GET /api/ai/input`
  shows what would be sent (counts, model, the exact text); `POST /api/ai/analyze` sends it to Claude
  (`claude-opus-5-5`, structured output, server-side refusal fallback) and returns a summary, who to send a team to
  next, clusters one team can take, and alerts. Only fields HQ already stores go out (score, tags, mode, status,
  timing, battery, floor, fall, position, RSSI, neighbour links): never a profile, plaintext or encrypted. One analysis
  at a time; ids the model invents are dropped. Advisory only: the score order stays the source of priority.
- **Live updates:** over SSE, with a fallback to polling `GET /api/victims`, `GET /api/links` and `GET /api/rescuers` every 5 s if SSE
  drops.
- **Map tiles:** OSM tiles need internet. Keep a static screenshot of the map as a fallback slide.

---

## 15. Android platform requirements

### 15.1 Service, permissions, readiness

- `NodeService` is a foreground service with `foregroundServiceType="connectedDevice"`. It runs in every mode except
  `IDLE`, and its notification includes a "Cancel SOS / I'm rescued" action.
- Permissions: `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT` (API 31+), `NEARBY_WIFI_DEVICES` (API 33+),
  `ACCESS_FINE_LOCATION`, `POST_NOTIFICATIONS` (API 33+), `FOREGROUND_SERVICE_CONNECTED_DEVICE` (API 34+);
  for §15.4: `FOREGROUND_SERVICE_SPECIAL_USE` (API 34+) and `RECEIVE_BOOT_COMPLETED`.
- **Readiness screen** (shown after the profile is saved and reachable from Settings): one large green or red row each
  for Bluetooth on, Location on (on some Android versions Nearby discovery silently fails without it),
  permissions granted, battery optimisation disabled, keys present.
- Demo phones: disable battery optimisation manually (Samsung/Xiaomi kill background apps).
- No wake locks, no polling loops, no continuous GPS on civilian phones; the rescuer phone takes one fix per HQ
  sync and, on duty with the app on screen, syncs every 10 s (§12, §13.1). BLE duty cycling is done by the controller (§4.3).

### 15.2 SOS UX

- Home screen: one huge SOS button. Pressing starts SOS immediately and shows a 5-second "Cancel" countdown.
- Quick Settings tile "SOS" (P1): opens `SosActivity` (`showWhenLocked`), which triggers SOS, so it works from the
  lock screen.
- UI rules: high contrast, touch targets ≥ 56 dp, no text walls, works with gloves and in poor light.

### 15.3 Siren (RING)

`AudioAttributes.USAGE_ALARM`, `STREAM_ALARM` volume set to maximum, a generated tone pattern, vibration, and a torch
strobe (`CameraManager.setTorchMode`), for 30 s or until `RING_STOP`. `USAGE_ALARM` bypasses silent mode; full Do Not
Disturb is not bypassed in the MVP.

### 15.4 Stretch: auto-wake and Guard mode

- **S1 Auto-relay** (`node/AutoRelay.kt`; Settings switch, **on** by default for civilians): while `IDLE`, one
  `startScan(filters, LOW_POWER, PendingIntent)` with a masked filter `magic ‖ version ‖ ignored nodeId ‖ mode = 1`
  (`Beacon.modeFilterPrefix(SOS)`, `Beacon.modeFilterMask()`). The OS holds the scan even after process death; on a
  match it wakes `AutoRelayReceiver`, which switches the phone to `RELAY` with `autoRelay = true` (beacon flag bit 2).
  The scan is re-registered at process start and after `BOOT_COMPLETED`, and removed when leaving `IDLE`.
  - After the owner leaves `RELAY`/`SOS` by hand, SOS beacons are ignored for 30 min, or an SOS phone next to them
    would switch them straight back on.
  - Android 12+ allows starting a foreground service from the background when battery optimisation is off (the
    readiness check asks for it). If Android still refuses, the phone stays `IDLE` and shows "Someone nearby needs
    help — tap to relay".
  - Rescuers see an auto-woken relay as "phone present, no SOS — owner may be unconscious".
- **S2 Guard mode** (`node/GuardService.kt`; opt-in Settings switch; `specialUse` foreground service with a
  persistent notification and a "Turn off" action):
  - Barometer at 1 Hz into a 5-min ring buffer → `dh` (§5.4). Without a barometer, only the shaking trigger runs.
  - Accelerometer at 25 Hz → `ShakeDetector`: over 3 s, RMS of `| |a| − g |` ≥ 3 m/s² **and** ≥ 60 % of samples
    ≥ 2 m/s². Walking (short step peaks) does not pass both; then a 2-min cooldown.
  - Shaking while `IDLE` starts a 60-s countdown (high-priority notification and full-screen panel with
    "I'm OK" / "SOS now"). No answer → SOS by itself: the owner may be trapped or unconscious.
  - Sensors use their wake-up variants with batching (3 s / 10 s), so no wake lock and no polling.

---

## 16. Demo mode

- Demo mode is off by default: a phone links with every phone nearby.
- Settings → "Nearby phones" → "Demo: link only chosen phones" turns it on. Then each discovered peer (by short id)
  has a toggle, and only peers switched on may link. Both the switch and the list are persisted.
- Every screen shows the phone's own short id in large type in the top-right corner, so the team can set up the
  topology fast.
- Demo topology: `A ↔ B ↔ C ↔ D`. A is not allow-listed on D and vice versa.
- With demo mode on, the BLE neighbours a node reports in its record (§7), and the rescuer phone's own sightings in
  `links` (§13.1), are limited to allow-listed phones, so the mesh graphs show the simulated topology rather than
  every phone on the demo table. The beacon, finder and victim list are not filtered.
- The rescuer card shows "via <short id>" from `receivedFrom`.
- A debug screen (behind a long-press on the short id) lists BLE sightings (short id, mode, RSSI), Nearby connections,
  record and command counts, and invalid-record counts.

---

## 17. Code layout

```
/protocol                      pure Java library, `java-library`, `options.release = 17`, no dependencies
  app.rubblemesh.protocol      Protocol (VERSION, constants), LeWriter/LeReader, Beacon, Position,
                               ProfileV1, NodeRecord, Command, GossipFrame, DataHash, Priority, Tags
/android/app/.../app/rubblemesh
  crypto/                      LocalKeys (AndroidKeysetManager), NodeSigner, ProfileCrypto, RescuerKeys, CommandSigner
  data/                        NodeStore (+ file snapshot, D15), own state, profile, settings
  ble/                         BeaconAdvertiser, BeaconScanner, RssiFilter, DirectionSweep (§10.1)
  mesh/                        NearbyTransport, PeerPolicy, GossipSession, DemoTopology
  node/                        NodeService, ModeController, Siren, AutoRelay (S1), GuardService + ShakeDetector (S2)
  location/                    PositionCapture, Barometer (PressureHistory, HeightChange; stretch S2)
  sync/                        HqClient, MeshLinks
  ui/                          setup, civilian, rescuer, finder, settings, debug
/backend                       Spring Boot; consumes /protocol; `generateKeys` task
/keys/public                   committed public keys
/keys/private                  git-ignored
/docs                          SPEC.md (this file), PLAN.md, test-vectors.md
```

- `/protocol` is consumed through Gradle composite builds: `includeBuild("../protocol")` in both
  `android/settings.gradle.kts` and `backend/settings.gradle.kts`.
- It has no crypto dependency. It produces "bytes to sign" and parses signatures; each platform signs and verifies
  with its own Tink artifact (`tink-android` cannot share a classpath with `tink`).

---

## 18. Testing

| What | Where | Command |
|---|---|---|
| Round-trip for every encoder, golden hex vectors | `protocol/src/test` (vectors in `src/test/resources/vectors.json`) | `cd protocol && ./gradlew test` |
| Gossip diff, PeerPolicy, ModeController rules, RssiFilter | `android/app/src/test` (pure JVM, fake transport) | `cd android && ./gradlew test` |
| Multi-hop scenarios on simulated phones (`InMemoryMesh`, see PLAN) | `android/app/src/test/.../mesh` | `cd android && ./gradlew test` |
| Upsert/out-of-order rules, status monotonicity, API | `backend/src/test` | `cd backend && ./gradlew test` |

`docs/test-vectors.md` lists the golden vectors in human-readable form and must match `vectors.json`.

Must-have test cases:

- beacon with negative `dx/dh` and `floor = -128`;
- `minutesSinceTrigger` saturation;
- position encode/decode near a cell boundary and at lat 54°;
- record with a tampered byte fails validation;
- command for another `targetCreatedAt` is ignored;
- chain A–B–C–D (in memory): A's record reaches D, D's `DOWNLOADED` reaches A, no record or command loops forever;
- duplicate endpoint for the same `nodeId` does not create a second session;
- `BEACON_ONLY` is not entered while a relayed SOS record is still not downloaded, and is left for a new one;
- a frame reported as lost is sent again on the open link, with bounded retries;
- a store full of undownloaded SOS records refuses a new one instead of evicting;
- `/api;x/…` without a key returns `401`; a far-future `recordVersion` does not freeze a victim;
- sync with an older `recordVersion` does not overwrite;
- `PATCH` backwards returns `409`;
- record neighbours round-trip, are covered by the signature, and more than 8 are rejected;
- body-shadow sweep finds the bearing within one sector; a flat signal gives "no clear direction";
- `dh` of a 3-m fall is −30 dm and ignores the pressure spike at the event;
- shaking fires once, walking and a still phone never fire;
- an older link observation does not overwrite a newer one.

---

## 19. Out of scope and known limitations

- iOS: background BLE advertising is too restricted.
- Bluetooth through concrete and rebar reaches a few metres to ~20 m. The system narrows the search area; the exact
  spot comes from the siren, dogs or acoustic devices.
- The app must be installed, and the profile filled in, before the disaster.
- The BLE beacon is unauthenticated and can be spoofed. Records and commands cannot be forged. A spoofed SOS beacon
  can wake auto-relays nearby, and a spoofed `RESCUER` beacon turns the mesh of `BEACON_ONLY` nodes back on; both cost
  battery. A spoofed beacon with a victim's `nodeId` can also skew battery and mode on the rescuer's card and HQ (§12)
  and mislead the hot/cold finder; the signed record stays the reference.
- Nearby peers are identified by the unauthenticated `nodeId` in `endpointInfo`. A hostile phone can claim another
  `nodeId` (bypassing the demo allow-list) or fill a phone's 3 link slots. It cannot forge data; peers that send
  invalid data are disconnected (§9.3). Production would sign the Nearby handshake with the node key.
- Anyone can create node keys and signed SOS records with made-up profiles (Sybil). Eviction protects real victims
  already held (§7), but fake records still show up in lists and keep neighbours out of `BEACON_ONLY`.
- Body-shadow direction relies on the compass; steel and rebar distort it. It is a hint, used together with hot/cold.
- Guard's shaking trigger can fire on a hard fall or a bumpy ride; the 60-s countdown exists for that.
- A single shared rescuer key: a lost rescuer phone exposes all profiles. Production would use per-team keys
  and rotation.
- Cell-based locators (drone-mounted "base stations") find any phone without an app, and 700–900 MHz penetrates
  rubble better than 2.4 GHz. Our value is the medical triage, height and floor hints, and working with zero
  infrastructure.
