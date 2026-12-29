import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.HexFormat;

/**
 * Signs what bundle-server.mjs packed with the key every Coco app is signed with, so that Coco Cloud takes a server only from us:
 *   java SignServer.java <keystore> <file with its password> <SHA-256 of the certificate> <in> <out>
 * out: the length of the signature (4 bytes, the highest first), the signature (SHA256withRSA over all of in), then in.
 */
class SignServer {
  public static void main(String[] args) throws Exception {
    var password = Files.readString(Path.of(args[1])).strip().toCharArray();
    var keys = KeyStore.getInstance(new File(args[0]), password);
    var alias = keys.aliases().nextElement();
    var certificate = keys.getCertificate(alias);
    var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
    if (!sha.equals(args[2])) throw new IllegalStateException("This isn't the shared key: its certificate is " + sha);
    var bytes = Files.readAllBytes(Path.of(args[3]));
    var signer = Signature.getInstance("SHA256withRSA");
    signer.initSign((PrivateKey) keys.getKey(alias, password));
    signer.update(bytes);
    var signature = signer.sign();
    Files.write(Path.of(args[4]), ByteBuffer.allocate(4 + signature.length + bytes.length).putInt(signature.length).put(signature).put(bytes).array());
  }
}
