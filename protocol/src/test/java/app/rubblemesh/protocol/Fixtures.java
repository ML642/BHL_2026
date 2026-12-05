package app.rubblemesh.protocol;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

/** Shared test data. Uses the JDK's own Ed25519, so tests need no crypto library. */
final class Fixtures {
    /** X.509 SubjectPublicKeyInfo header for a raw 32-byte Ed25519 key. */
    private static final byte[] ED25519_X509_PREFIX = Bytes.fromHex("302a300506032b6570032100");

    static final NodeId NODE_A = NodeId.fromHex("0102030405a6");
    static final NodeId NODE_B = NodeId.fromHex("ff0000000001");

    private Fixtures() {
    }

    static Beacon sampleBeacon(NodeId id) {
        return Beacon.builder(id, Mode.SOS)
                .battery(41)
                .position(-1234, 5678, 25, true)
                .floor(Beacon.FLOOR_UNKNOWN)
                .dh(-62)
                .minutesSinceTrigger(17)
                .dataHash(new byte[] {(byte) 0xde, (byte) 0xad, (byte) 0xbe, (byte) 0xef})
                .hasProfile(true)
                .build();
    }

    static ProfileV1 sampleProfile() {
        return ProfileV1.builder()
                .birthYear(1950).adults(2).children(1)
                .medFlags(ProfileV1.MED_INSULIN | ProfileV1.MED_HEARING_IMPAIRED)
                .homeFloor(3).home(52_229_700, 21_012_200)
                .displayName("Anna Nowak").medicalNotes("Insulin, penicillin allergy").emergencyContact("+48 600 100 200")
                .build();
    }

    /** A JDK Ed25519 key pair with helpers to export the raw 32-byte public key and sign. */
    static final class Ed25519 implements SignatureVerifier {
        final KeyPair pair;

        Ed25519() {
            try {
                pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        byte[] rawPublicKey() {
            byte[] encoded = pair.getPublic().getEncoded();
            return Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
        }

        byte[] sign(byte[] message) {
            try {
                Signature s = Signature.getInstance("Ed25519");
                s.initSign(pair.getPrivate());
                s.update(message);
                return s.sign();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public boolean verify(byte[] publicKey, byte[] message, byte[] signature) {
            try {
                byte[] x509 = new byte[ED25519_X509_PREFIX.length + publicKey.length];
                System.arraycopy(ED25519_X509_PREFIX, 0, x509, 0, ED25519_X509_PREFIX.length);
                System.arraycopy(publicKey, 0, x509, ED25519_X509_PREFIX.length, publicKey.length);
                PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(x509));
                Signature s = Signature.getInstance("Ed25519");
                s.initVerify(key);
                s.update(message);
                return s.verify(signature);
            } catch (Exception e) {
                return false;
            }
        }
    }
}
