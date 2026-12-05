# RubbleMesh — Team Plan (BHL 2026, 4 people)

Window: **2026-12-05 12:00 → 2026-12-06 12:00**. Spec: [SPEC.md](SPEC.md).
Replace `A/B/C/D` with names in the table below.

## Roles

| Who | Area | Owns (code) | Also owns |
|---|---|---|---|
| **A — Core** | `/protocol`, crypto, data, civilian screens | `/protocol`, `crypto/`, `data/`, `ui/setup`, `ui/civilian`, `generateKeys` task | Spec freeze; test vectors |
| **B — Radio** | BLE beacon, position, finder, siren | `ble/`, `location/`, `ui/finder`, `node/Siren`, readiness screen | **Hardware spike**; device table |
| **C — Mesh** | Nearby, gossip, commands, modes | `mesh/`, `node/NodeService`, `node/ModeController`, demo-topology screen | Multi-hop soak tests |
| **D — HQ & integration** | Backend, dashboard, rescuer list, sync | `/backend`, dashboard, `ui/rescuer`, `sync/`, Android project skeleton | Merges to `main` at checkpoints; demo script; slides; backup video |

## Contracts to agree at 15:00 (so everyone can work in parallel)

A publishes `/protocol` class stubs (signatures only) by 15:30. Until the real implementations land, everyone codes
against these Android interfaces with in-memory fakes:

```kotlin
// A
interface NodeStore {
    val records: StateFlow<List<StoredRecord>>        // NodeRecord + receivedAt + receivedFrom
    val commands: StateFlow<List<StoredCommand>>
    suspend fun upsertRecord(bytes: ByteArray, from: NodeId?): UpsertResult   // validates signature
    suspend fun addCommand(bytes: ByteArray, from: NodeId?): Boolean
    fun inventory(): Inventory
    fun dataHash(): ByteArray
}
interface ProfileCrypto { fun encryptForRescuer(p: ProfileV1, nodeId: NodeId): ByteArray; fun decrypt(ct: ByteArray, nodeId: NodeId): ProfileV1 }
interface CommandSigner { fun sign(kind: CommandKind, target: NodeId, targetCreatedAt: Long): ByteArray }

// B
interface BeaconRadio {
    fun advertise(beacon: Beacon, interval: AdvInterval)   // start or update
    fun stopAdvertising()
    val sightings: SharedFlow<BeaconSighting>              // nodeId, beacon, rssi, elapsedRealtimeNanos
}

// C
class ModeController { val mode: StateFlow<Mode>; fun onSos(); fun onRelay(); fun onCancel(); fun onRescued() }
interface MeshTransport { fun start(self: NodeId, mode: Mode); fun stop(); val peers: StateFlow<Set<NodeId>> }
```

## Mesh without radios: `InMemoryMesh` (owner: C)

Nearby on real phones is slow to debug: connections take seconds, logs live on four devices. So the gossip
logic is developed and tested **in memory first**, and Nearby is only the last adapter.

- `MeshTransport` (the interface above) gets a second implementation, `InMemoryTransport`. An `InMemoryMesh`
  object wires several simulated nodes with an explicit link list, for example `link(A, B); link(B, C); link(C, D)`,
  and delivers frames between linked nodes synchronously (or with a controllable delay).
- Each simulated node is the real `GossipSession` + `PeerPolicy` + `ModeController` + an in-memory `NodeStore`.
  Only the radio is fake.
- Helpers: `unlink(A, B)` (a peer walks away), `link(...)` later (store-and-forward across a gap),
  `duplicateEndpoint(B)` (the same `nodeId` under a second endpoint), `dropNextFrame(...)`.
- Scenarios to cover (also listed in SPEC §18):
  1. A–B–C–D chain: A's SOS record reaches D.
  2. D's `DOWNLOADED` reaches A over 3 hops; A enters `BEACON_ONLY` only when its held SOS records are all downloaded.
  3. Gap: A meets B, they separate, B meets C — C receives A's record.
  4. Duplicate endpoint for one `nodeId` → one session, not two.
  5. Tampered record from a peer is rejected and not forwarded.
  6. Nothing loops: after the network converges, all `dataHash` values are equal and no frames are sent.
- These run in `cd android && ./gradlew test` in seconds. Do not merge a gossip change while any scenario is red.

## Timeline

| Time | A — Core | B — Radio | C — Mesh | D — HQ & integration |
|---|---|---|---|---|
| **14:30–16:00** | `/protocol` skeleton: LeWriter/Reader, Beacon, Position, Priority + tests | **Spike app** on all 4 phones: 27-byte non-connectable advertising + filtered scan + Nearby running together. Fill the device table | Nearby hello-world on 2 phones: discover, connect, send bytes, tie-break | Android skeleton (Compose, nav, role choice, short id in corner, settings) pushed by **15:15**; Spring skeleton + H2 |
| **16:00** | **Checkpoint 1 (15 min, all):** spike results → 27 B or fallback 24 B; freeze SPEC v1; agree interfaces | | | |
| **16:00–20:00** | NodeRecord, Command, GossipFrame, DataHash + vectors; `generateKeys`; Tink wrappers (local AEAD, node Ed25519, HPKE); profile form + consent + encrypted storage | BeaconAdvertiser (AdvertisingSet), BeaconScanner, PositionCapture at SOS; BLE section of the debug screen | `InMemoryMesh` harness first (below), then GossipSession on it; NearbyTransport + PeerPolicy with SPEC §9.5 edge cases; NodeService owns Nearby + BLE | `/api/sync`, `/api/victims`, `PATCH`, SSE + tests; dashboard list + map |
| **20:00** | **M1:** 2 phones — civilian SOS → signed record gossiped → rescuer phone shows it; beacon RSSI visible in debug. Dinner | | | |
| **20:00–00:00** | Room NodeStore; rescuer bundle import; decrypt; CommandSigner | Finder screen (pipeline §10, colours, beeps, arrow); rescuer beacon + 100 ms boost in BEACON_ONLY | Command propagation + BEACON_ONLY rule; demo allow-list; 3-hop test | Rescuer victim list (decrypt via A); HqClient sync; dashboard live via SSE |
| **00:00** | **M2:** `A → B → C → D` with allow-list; DOWNLOADED reaches A over 2 hops; finder works; victim on dashboard | | | |
| **00:00–04:00** | SOS cancel countdown; QS tile; bug fixes | RING siren + strobe; readiness screen; tune the finder in the real room | Robustness: reconnects, timeouts, 30-min soak with 4 phones | Run the demo script end to end; draft slides; README |
| **04:00** | **M3:** full demo script passes twice in a row | | | |
| **04:00–06:30** | sleep | stretch (S2 barometer) or fixes | sleep | fixes, slides |
| **06:30–09:00** | **record backup video** with C; fixes | sleep | backup video with A; fixes | sleep |
| **08:00** | **Feature freeze** — bug fixes only from here | | | |
| **09:00–11:00** | Rehearse ×3 (A–D on fixed phones), Q&A prep: limitations, "why not cellular", GDPR | | | |
| **11:30** | Submit: repo, video, slides | | | |

## If we are behind

| Missed checkpoint | Cut (in this order) |
|---|---|
| M1 | QS tile → consent screen reduced to one checkbox → SSE replaced by polling |
| M2 | RING siren → dashboard map (list only) → record signature verification (keep the format, skip the check) |
| M3 | Finder audio → demo from the debug screen instead of the polished rescuer list |

Never cut: multi-hop delivery, decryption on the rescuer, finder colour + arrow, the dashboard showing the victim.

## Demo script (5 min)

| Phone | Holder | Role | Allowed peers |
|---|---|---|---|
| A | C | Victim, hidden in a bag in the far corner | B |
| B | A | Relay ("I'm safe, help relay") | A, C |
| C | B | Relay | B, D |
| D | D | Rescuer | C |

1. A presses SOS (profile: child in household, insulin). Show the 5-s cancel and A's short id.
2. D's list shows A with a high score, "via C". Open the card: floor, tags, minutes since trigger.
3. D taps **Mark downloaded** → the command travels D → C → B → A → A turns `BEACON_ONLY` (show A's screen).
4. D opens **Find**, walks: colour and arrow change, beeps speed up near the bag.
5. **Ring** → A's siren and strobe go off in the bag.
6. D taps **Sync** → A appears on the HQ dashboard as `DETECTED` → click **Assign team**.
7. Last slide: limitations, and what scales next (auto-relay, Guard mode).

## Devices (fill in during the spike)

| Phone | Model | Android | Play Services | 27 B adv OK | Adv + Nearby together | Notes |
|---|---|---|---|---|---|---|
| A | | | | | | |
| B | | | | | | |
| C | | | | | | |
| D | | | | | | |

## Working rules

- Branch per task: `feat/<area>-<short>`, small PRs, `main` must always build. D merges at every checkpoint.
- Commit messages in English, imperative mood.
- `keys/private/` is never committed; the rescuer bundle is shared once, privately.
- Run each person's area tests before a merge (`./gradlew test` in the touched project).
- Blocked for more than 30 min → say so in the chat and switch to a fake.
