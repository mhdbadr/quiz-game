package de.thm.mni.ip.user.service;

import de.thm.mni.ip.support.InMemoryUserDB;
import de.thm.mni.ip.util.security.PasswordEncoder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
}
