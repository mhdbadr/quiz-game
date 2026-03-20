package de.thm.mni.ip.auth.util;

import com.auth0.jwt.JWT;
import de.thm.mni.ip.user.model.User;
import de.thm.mni.ip.util.security.PasswordEncoder;
import de.thm.mni.ip.util.security.RSAKeyPair;
import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class TokenHandlerTest {

  @Test
  void createAndVerifyTokenContainsExpectedClaims() throws Exception {
    var keyPairGenerator = KeyPairGenerator.getInstance("RSA");
    keyPairGenerator.initialize(2048);
    var generated = keyPairGenerator.generateKeyPair();

    var keyPair = new RSAKeyPair(
      (RSAPublicKey) generated.getPublic(),
      (RSAPrivateKey) generated.getPrivate()
    );

    var tokenHandler = new TokenHandler(keyPair);
    var user = new User(
      UUID.randomUUID(),
      "alice",
      PasswordEncoder.encode("Secret123!"),
      null
    );

    var token = tokenHandler.create(user);
    assertNotNull(token);
    assertEquals(user.getId(), tokenHandler.verify(token));
    assertEquals("alice", JWT.decode(token).getClaim("username").asString());
  }
}
