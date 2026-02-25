package de.thm.mni.ip.user.service;

import de.thm.mni.ip.support.InMemoryUserDB;
import de.thm.mni.ip.user.util.DuplicateRfidException;
import de.thm.mni.ip.util.security.PasswordEncoder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UserServiceTest {

  private InMemoryUserDB userDB;
  private UserService userService;

  @BeforeEach
  void setUp() {
    userDB = new InMemoryUserDB();
    userService = new UserService(userDB);
  }

  @Test
  void createHashesPasswordAndPersistsUser() {
    var userId = UUID.randomUUID();
    var result = userService.create(userId, "alice", "Secret123!", "04 9C 64 D2");

    assertTrue(result.succeeded());
    var stored = userDB.findByUsername("alice").result().orElseThrow();
    assertEquals(userId, stored.getId());
    assertEquals("alice", stored.getUsername());
    assertEquals("04 9C 64 D2", stored.getRfidTag());
    assertNotEquals("Secret123!", stored.getPasswordHash());
    assertTrue(PasswordEncoder.matches("Secret123!", stored.getPasswordHash()));
  }

  @Test
  void createNormalizesCompactRfidTag() {
    var userId = UUID.randomUUID();

    var result = userService.create(userId, "alice2", "Secret123!", "049c64d2");

    assertTrue(result.succeeded());
    var stored = userDB.findByUsername("alice2").result().orElseThrow();
    assertEquals("04 9C 64 D2", stored.getRfidTag());
  }

  @Test
  void createFailsForBlankUsername() {
    var result = userService.create(UUID.randomUUID(), "   ", "Secret123!", null);

    assertTrue(result.failed());
    assertInstanceOf(IllegalArgumentException.class, result.cause());
  }

  @Test
  void createFailsForBlankPassword() {
    var result = userService.create(UUID.randomUUID(), "alice", "   ", null);

    assertTrue(result.failed());
    assertInstanceOf(IllegalArgumentException.class, result.cause());
  }

  @Test
  void setRfidNormalizesTagAndStoresIt() {
    var userId = UUID.randomUUID();
    userService.create(userId, "alice", "Secret123!", null);

    var result = userService.setRfid(userId, "04 9c 64 d2");

    assertTrue(result.succeeded());
    var stored = userDB.find(userId).result().orElseThrow();
    assertEquals("04 9C 64 D2", stored.getRfidTag());
  }

  @Test
  void setRfidAcceptsDashSeparatedTagAndNormalizesIt() {
    var userId = UUID.randomUUID();
    userService.create(userId, "alice3", "Secret123!", null);

    var result = userService.setRfid(userId, "04-9c-64-d2");

    assertTrue(result.succeeded());
    var stored = userDB.find(userId).result().orElseThrow();
    assertEquals("04 9C 64 D2", stored.getRfidTag());
  }

  @Test
  void setRfidFailsForOddNumberOfHexCharacters() {
    var userId = UUID.randomUUID();
    userService.create(userId, "alice4", "Secret123!", null);

    var result = userService.setRfid(userId, "123");

    assertTrue(result.failed());
    assertInstanceOf(IllegalArgumentException.class, result.cause());
  }

  @Test
  void setRfidFailsWhenTagAlreadyAssignedToAnotherUser() {
    var firstUserId = UUID.randomUUID();
    var secondUserId = UUID.randomUUID();
    userService.create(firstUserId, "alice", "Secret123!", null);
    userService.create(secondUserId, "bob", "Secret123!", null);
    userService.setRfid(firstUserId, "AA BB CC DD");

    var result = userService.setRfid(secondUserId, "AA BB CC DD");

    assertTrue(result.failed());
    assertInstanceOf(DuplicateRfidException.class, result.cause());
  }

  @Test
  void clearRfidRemovesAssignedTag() {
    var userId = UUID.randomUUID();
    userService.create(userId, "alice", "Secret123!", "AA BB CC DD");

    var result = userService.clearRfid(userId);

    assertTrue(result.succeeded());
    var stored = userDB.find(userId).result().orElseThrow();
    assertNull(stored.getRfidTag());
  }
}
