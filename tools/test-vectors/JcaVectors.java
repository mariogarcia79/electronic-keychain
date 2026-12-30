// Generates ECDSA P-256 signatures with JCA (what Android uses) so the server can check it accepts them.
// Uso: java JcaVectors.java > ../../test-vectors/jca-ecdsa.json
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

public class JcaVectors {
  static String b64u(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }

  public static void main(String[] a) throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
    g.initialize(new ECGenParameterSpec("secp256r1"));
    KeyPair sign = g.generateKeyPair(), dh = g.generateKeyPair();
    String signPub = b64u(sign.getPublic().getEncoded()), dhPub = b64u(dh.getPublic().getEncoded());
    String host = "cdn.stealthdebug.org", challenge = "dGVzdC1jaGFsbGVuZ2UtMDEyMzQ1Njc4OWFiY2RlZmdo";
    String name = "Mario";
    String reg = "ojos-register-v1\n" + host + "\n" + challenge + "\n" + name + "\n" + signPub + "\n" + dhPub;
    String userId = "AAAAAAAAAAAAAAAAAAAAAA";
    String auth = "ojos-auth-v1\n" + host + "\n" + challenge + "\n" + userId;
    Signature s = Signature.getInstance("SHA256withECDSA");
    s.initSign(sign.getPrivate()); s.update(reg.getBytes(StandardCharsets.UTF_8));
    String regSig = b64u(s.sign());
    s.initSign(sign.getPrivate()); s.update(auth.getBytes(StandardCharsets.UTF_8));
    String authSig = b64u(s.sign());
    System.out.println("{\n  \"host\": \"" + host + "\",\n  \"challenge\": \"" + challenge + "\",\n  \"name\": \"" + name
        + "\",\n  \"userId\": \"" + userId + "\",\n  \"signPub\": \"" + signPub + "\",\n  \"dhPub\": \"" + dhPub
        + "\",\n  \"registerSignature\": \"" + regSig + "\",\n  \"authSignature\": \"" + authSig + "\"\n}");
  }
}
