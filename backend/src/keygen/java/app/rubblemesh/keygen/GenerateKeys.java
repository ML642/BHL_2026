package app.rubblemesh.keygen;

import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.KeyTemplates;
import com.google.crypto.tink.KeysetHandle;
import com.google.crypto.tink.TinkJsonProtoKeysetFormat;
import com.google.crypto.tink.hybrid.HybridConfig;
import com.google.crypto.tink.subtle.Ed25519Sign;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Base64;

/**
 * Generates the demo key material (SPEC §3). Run once for the whole team:
 * <pre>cd backend && ./gradlew generateKeys</pre>
 * Refuses to overwrite existing keys, because every phone must be built against the same public keys.
 */
public final class GenerateKeys {
    static final String HPKE_TEMPLATE = "DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_128_GCM_RAW";

    private GenerateKeys() {
    }

    public static void main(String[] args) throws Exception {
        Path keys = Path.of(args.length > 0 ? args[0] : "../keys").toAbsolutePath().normalize();
        Path publicDir = keys.resolve("public");
        Path privateDir = keys.resolve("private");
        Path bundleFile = privateDir.resolve("rescuer_bundle.json");
        if (Files.exists(bundleFile) || Files.exists(publicDir.resolve("hpke_public.json"))) {
            System.err.println("Keys already exist in " + keys + ". Delete them first if you really want new ones.");
            System.exit(1);
        }

        HybridConfig.register();
        KeysetHandle hpkePrivate = KeysetHandle.generateNew(KeyTemplates.get(HPKE_TEMPLATE));
        String hpkePublicJson = TinkJsonProtoKeysetFormat.serializeKeysetWithoutSecret(hpkePrivate.getPublicKeysetHandle());
        String hpkePrivateJson = TinkJsonProtoKeysetFormat.serializeKeyset(hpkePrivate, InsecureSecretKeyAccess.get());

        Ed25519Sign.KeyPair command = Ed25519Sign.KeyPair.newKeyPair();
        Base64.Encoder b64 = Base64.getEncoder();

        Files.createDirectories(publicDir);
        Files.createDirectories(privateDir);
        write(publicDir.resolve("hpke_public.json"), hpkePublicJson);
        write(publicDir.resolve("command_public.b64"), b64.encodeToString(command.getPublicKey()));
        write(bundleFile, "{\n  \"hpkePrivateKeyset\": " + hpkePrivateJson + ",\n  \"commandPrivateKey\": \""
                + b64.encodeToString(command.getPrivateKey()) + "\"\n}\n");

        System.out.println("Wrote " + publicDir + " (commit these)");
        System.out.println("Wrote " + bundleFile + " (NEVER commit; share privately with rescuer phones)");
    }

    private static void write(Path file, String content) throws IOException {
        Files.writeString(file, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }
}
