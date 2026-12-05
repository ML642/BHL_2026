# Golden test vectors

Mirror of [`protocol/src/test/resources/vectors.json`](../protocol/src/test/resources/vectors.json); checked by
`VectorsTest` (`cd protocol && ./gradlew test`). Change both files together, and only with a `Protocol.VERSION` bump.

Inputs (all little-endian):

- Fake node public key = 32 × `0x11`, fake signature = 64 × `0x22` (the protocol does not verify signatures).
- `nodeId = SHA-256(pubKey)[0..6)` = `02d449a31fbb`.
- Beacon: mode `SOS`, battery 41, txPower −59, dx −1234, dy 5678, floor −128 (unknown), dh −62 dm, accuracy 25 m,
  minutes 17, dataHash `deadbeef`, flags positionValid + hasProfile.
- Record: version `1764939512345`, createdAt `1764939000`, ciphertext `aabb`, no neighbours.
- Record with neighbours: relay (createdAt `0`, minimal relay beacon, no ciphertext), neighbours
  `0102030405a6` at −61 dBm and `ff0000000001` at −87 dBm.
- Command: id `0102030405060708`, `DOWNLOADED`, target = node above, targetCreatedAt `1764939000`,
  issuedAt `1764939600`, rescuerId `ff0000000001`.

| Name | Hex |
|---|---|
| `nodeId_from_pubkey_0x11` | `02d449a31fbb` |
| `beacon_sos` | `524d02 02d449a31fbb 01 29 c5 2efb 2e16 80 c2ff 19 1100 deadbeef 03` |
| `beacon_relay_minimal` | `524d02 02d449a31fbb 02 64 c5 0000 0000 80 0000 00 0000 00000000 00` |
| `beacon_relay_auto` | `524d02 02d449a31fbb 02 64 c5 0000 0000 80 0000 00 0000 00000000 04` (flag bit 2 = autoRelay) |
| `profile` | `019e07020111000344f61c03e89e40010a416e6e61204e6f77616b1b496e73756c696e2c2070656e6963696c6c696e20616c6c657267790f2b3438203630302031303020323030` |
| `record` | `02 02d449a31fbb 19ba97ee9a010000 f8d4326900000000` ‖ beacon snapshot `524d0202d449a31fbb0129c52efb2e1680c2ff19 0000 00000000 03` ‖ 32 × `11` ‖ `0200 aabb` ‖ `00` (no neighbours) ‖ 64 × `22` |
| `record_with_neighbours` | `02 02d449a31fbb 19ba97ee9a010000 0000000000000000` ‖ beacon snapshot `524d0202d449a31fbb0264c5000000008000000000000000000000` ‖ 32 × `11` ‖ `0000` ‖ `02 0102030405a6 c3 ff0000000001 a9` ‖ 64 × `22` |
| `command_downloaded` | `01 0102030405060708 01 02d449a31fbb f8d4326900000000 50d7326900000000 ff0000000001` ‖ 64 × `22` |
| `endpoint_info` | `524d02 02d449a31fbb 02` |
| `frame_hello` | `01 02 02d449a31fbb 01` |
| `frame_inventory` | `02 0100 02d449a31fbb 19ba97ee9a010000 0100 0102030405060708` |
| `data_hash` | `47ae9a8b` |
| `data_hash_empty` | `a8100ae6` (= first 4 bytes of SHA-256 of the single separator byte `ff`) |

Position (SPEC §5), as `dx,dy` in metres from the cell's SW corner:

| Position | dx,dy |
|---|---|
| 52.2297, 21.0122 (Warsaw) | `831,3302` |
| 54.3520, 18.6466 (Gdańsk) | `3024,5782` |

Note the record's beacon snapshot: `minutesSinceTrigger` and `dataHash` are zeroed (SPEC §7).
