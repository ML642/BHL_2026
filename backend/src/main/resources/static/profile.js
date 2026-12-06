// Profile decryption in the HQ browser (SPEC §14). The server stores and serves only the HPKE ciphertext; the rescuer
// key bundle is read into this tab's memory, never uploaded or stored, and plaintext never leaves the page.
// HPKE base mode, RFC 9180: DHKEM(X25519, HKDF-SHA256), HKDF-SHA256, AES-128-GCM; Tink RAW output (enc || ct).
'use strict';

const RmProfile = (() => {
  const utf8 = new TextEncoder();
  const KEM_SUITE = concat(utf8.encode('KEM'), [0x00, 0x20]);
  const HPKE_SUITE = concat(utf8.encode('HPKE'), [0x00, 0x20, 0x00, 0x01, 0x00, 0x01]);
  const PKCS8_X25519 = [0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x04, 0x22, 0x04, 0x20];
  const ENC_LEN = 32;
  const EMPTY = new Uint8Array(0);
  const MED_FLAGS = ['Insulin', 'Critical medication', 'Pregnant', 'Reduced mobility', 'Hearing impaired'];
  const FLOOR_UNKNOWN = -128;
  const LAT_UNKNOWN = -2147483648;

  function concat(...parts) {
    const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
    let at = 0;
    parts.forEach((p) => { out.set(p, at); at += p.length; });
    return out;
  }

  function fromBase64(s) { return Uint8Array.from(atob(s), (c) => c.charCodeAt(0)); }

  function fromHex(hex) { return Uint8Array.from(hex.match(/../g), (b) => parseInt(b, 16)); }

  // ------------------------------------------------------------ HKDF / HPKE key schedule

  async function hmac(key, data) {
    const k = await crypto.subtle.importKey('raw', key, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
    return new Uint8Array(await crypto.subtle.sign('HMAC', k, data));
  }

  /** An empty salt is HashLen zero bytes (RFC 5869); WebCrypto refuses a zero-length HMAC key. */
  function extract(salt, ikm) { return hmac(salt.length ? salt : new Uint8Array(32), ikm); }

  async function expand(prk, info, length) {
    const blocks = [];
    let t = EMPTY;
    for (let i = 1; blocks.length * 32 < length; i++) {
      t = await hmac(prk, concat(t, info, [i]));
      blocks.push(t);
    }
    return concat(...blocks).slice(0, length);
  }

  function labeledExtract(suite, salt, label, ikm) {
    return extract(salt, concat(utf8.encode('HPKE-v1'), suite, utf8.encode(label), ikm));
  }

  function labeledExpand(suite, prk, label, info, length) {
    return expand(prk, concat([length >> 8, length & 0xff], utf8.encode('HPKE-v1'), suite, utf8.encode(label), info), length);
  }

  async function sharedSecret(key, enc) {
    const pkE = await crypto.subtle.importKey('raw', enc, { name: 'X25519' }, false, []);
    const dh = new Uint8Array(await crypto.subtle.deriveBits({ name: 'X25519', public: pkE }, key.privateKey, 256));
    const prk = await labeledExtract(KEM_SUITE, EMPTY, 'eae_prk', dh);
    return labeledExpand(KEM_SUITE, prk, 'shared_secret', concat(enc, key.publicKey), 32);
  }

  async function open(key, ciphertext, info) {
    const enc = ciphertext.slice(0, ENC_LEN);
    const shared = await sharedSecret(key, enc);
    const context = concat([0x00],
      await labeledExtract(HPKE_SUITE, EMPTY, 'psk_id_hash', EMPTY),
      await labeledExtract(HPKE_SUITE, EMPTY, 'info_hash', info));
    const secret = await labeledExtract(HPKE_SUITE, shared, 'secret', EMPTY);
    const aesKey = await crypto.subtle.importKey('raw', await labeledExpand(HPKE_SUITE, secret, 'key', context, 16),
      'AES-GCM', false, ['decrypt']);
    const nonce = await labeledExpand(HPKE_SUITE, secret, 'base_nonce', context, 12);
    return new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-GCM', iv: nonce }, aesKey, ciphertext.slice(ENC_LEN)));
  }

  // ------------------------------------------------------------ Tink keyset (protobuf) → X25519 key

  /** Minimal protobuf reader: field number → value (varint as number, length-delimited as bytes). */
  function protoFields(bytes) {
    const fields = new Map();
    let at = 0;
    const varint = () => {
      let v = 0; let shift = 0; let b;
      do { b = bytes[at++]; v += (b & 0x7f) * 2 ** shift; shift += 7; } while (b & 0x80);
      return v;
    };
    while (at < bytes.length) {
      const tag = varint();
      if ((tag & 7) === 0) fields.set(tag >> 3, varint());
      else if ((tag & 7) === 2) { const n = varint(); fields.set(tag >> 3, bytes.slice(at, at + n)); at += n; }
      else throw new Error('unexpected protobuf wire type');
    }
    return fields;
  }

  /** HpkePrivateKey { public_key = 2: HpkePublicKey { params = 2, public_key = 3 }, private_key = 3 }. */
  async function importKeyset(keyset) {
    const entry = keyset.key.find((k) => k.keyId === keyset.primaryKeyId);
    if (!entry || !entry.keyData.typeUrl.endsWith('HpkePrivateKey')) throw new Error('no HPKE private key in bundle');
    if (entry.outputPrefixType !== 'RAW') throw new Error('unsupported Tink output prefix');
    const priv = protoFields(fromBase64(entry.keyData.value));
    const pub = protoFields(priv.get(2));
    const params = protoFields(pub.get(2));
    if (params.get(1) !== 1 || params.get(2) !== 1 || params.get(3) !== 1) throw new Error('unsupported HPKE suite');
    const privateKey = await crypto.subtle.importKey('pkcs8', concat(PKCS8_X25519, priv.get(3)),
      { name: 'X25519' }, false, ['deriveBits']);
    return { privateKey, publicKey: pub.get(3) };
  }

  // ------------------------------------------------------------ ProfileV1 (SPEC §6.1, little-endian)

  function decodeProfile(bytes) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    let at = 0;
    const u8 = () => view.getUint8(at++);
    const u16 = () => { const v = view.getUint16(at, true); at += 2; return v; };
    const i32 = () => { const v = view.getInt32(at, true); at += 4; return v; };
    const str = () => { const n = u8(); const s = new TextDecoder().decode(bytes.subarray(at, at + n)); at += n; return s; };
    if (u8() !== 1) throw new Error('unsupported profile version');
    const birthYear = u16(); const adults = u8(); const children = u8(); const medFlags = u16();
    const homeFloor = view.getInt8(at++); const lat = i32(); const lon = i32();
    return {
      displayName: str(), medicalNotes: str(), emergencyContact: str(),
      birthYear: birthYear || null, adults, children,
      medical: MED_FLAGS.filter((_, bit) => medFlags & (1 << bit)),
      homeFloor: homeFloor === FLOOR_UNKNOWN ? null : homeFloor,
      home: lat === LAT_UNKNOWN ? null : { lat: lat / 1e6, lon: lon / 1e6 },
    };
  }

  // ------------------------------------------------------------ public API

  let key = null;

  return {
    /** Reads keys/private/rescuer_bundle.json; only the HPKE key is kept, in memory. */
    async loadBundle(json) {
      key = await importKeyset(JSON.parse(json).hpkePrivateKeyset);
    },
    hasKey() { return key !== null; },
    forget() { key = null; },
    /** info = "RM1" || nodeId (SPEC §6.2), so a ciphertext only opens for the node it was made for. */
    async decrypt(nodeIdHex, ciphertextBase64) {
      if (!key) throw new Error('no rescuer key loaded');
      const info = concat(utf8.encode('RM1'), fromHex(nodeIdHex));
      return decodeProfile(await open(key, fromBase64(ciphertextBase64), info));
    },
  };
})();

if (typeof module !== 'undefined') module.exports = RmProfile;
