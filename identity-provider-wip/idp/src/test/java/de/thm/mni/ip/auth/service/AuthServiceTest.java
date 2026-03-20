package de.thm.mni.ip.auth.service;

import de.thm.mni.ip.auth.util.InvalidCredentialsException;
import de.thm.mni.ip.support.InMemoryUserDB;
import de.thm.mni.ip.user.model.User;
import de.thm.mni.ip.util.security.PasswordEncoder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.NoSuchElementException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {

  private AuthService authService;
  private UUID existingUserId;
  private UUID rfidUserId;

  @BeforeEach
  void setUp() {
    var userDB = new InMemoryUserDB();
    existingUserId = UUID.randomUUID();
    userDB.create(new User(
      existingUserId,
      "alice",
      PasswordEncoder.encode("Secret123!"),
      null
    ));
    rfidUserId = UUID.randomUUID();
    userDB.create(new User(
      rfidUserId,
      "bob",
      PasswordEncoder.encode("Secret456!"),
      "04 9C 64 D2"
    ));
    authService = new AuthService(userDB);
  }

  @Test
  void authenticateWithValidCredentials() {
    var result = authService.authenticate("alice", "Secret123!");

    assertTrue(result.succeeded());
    assertEquals(existingUserId, result.result().getId());
  }

  @Test
  void authenticateFailsForWrongPassword() {
    var result = authService.authenticate("alice", "wrong-password");

    assertTrue(result.failed());
    assertInstanceOf(InvalidCredentialsException.class, result.cause());
  }

  @Test
  void authenticateFailsForUnknownUser() {
    var result = authService.authenticate("unknown-user", "Secret123!");

    assertTrue(result.failed());
    assertInstanceOf(NoSuchElementException.class, result.cause());
  }

  @Test
  void authenticateByRfidWithCanonicalFormat() {
    var result = authService.authenticateByRfid("04 9C 64 D2");

    assertTrue(result.succeeded());
    assertEquals(rfidUserId, result.result().getId());
  }

  @Test
  void authenticateByRfidNormalizesInput() {
    var result = authService.authenticateByRfid("04:9c-64 d2");

    assertTrue(result.succeeded());
    assertEquals(rfidUserId, result.result().getId());
  }

  @Test
  void authenticateByRfidFailsForUnknownTag() {
    var result = authService.authenticateByRfid("AA BB CC DD");

    assertTrue(result.failed());
    assertInstanceOf(NoSuchElementException.class, result.cause());
  }

  @Test
  void authenticateByRfidFailsForInvalidFormat() {
    var result = authService.authenticateByRfid("04 9C 64 D");

    assertTrue(result.failed());
    assertInstanceOf(IllegalArgumentException.class, result.cause());
  }
}
