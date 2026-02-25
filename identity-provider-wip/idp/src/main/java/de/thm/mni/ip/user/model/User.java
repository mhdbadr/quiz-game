package de.thm.mni.ip.user.model;

import java.util.UUID;

/**
 * Represents a user in the system.
 * This class encapsulates user details such as ID, username, password hash and optional RFID tag.
 */
public class User {
  private UUID id;
  private String username;
  private String passwordHash;
  private String rfidTag;

  /**
   * Constructs a User with the specified details.
   *
   * @param id The unique identifier for the user. Must not be null.
   * @param username The username of the user. Must not be null or blank.
   * @param passwordHash The encoded password hash. Must not be null or blank.
   * @param rfidTag Optional RFID tag for card based login/use-cases.
   */
  public User(UUID id, String username, String passwordHash, String rfidTag) {
    if (id == null) {
      throw new IllegalArgumentException("ID cannot be null");
    }
    if (username == null || username.isBlank()) {
      throw new IllegalArgumentException("Username cannot be null or empty");
    }
    if (passwordHash == null || passwordHash.isBlank()) {
      throw new IllegalArgumentException("Password hash cannot be null or blank");
    }

    this.id = id;
    this.username = username;
    this.passwordHash = passwordHash;
    this.rfidTag = rfidTag != null && rfidTag.isBlank() ? null : rfidTag;
  }

  /**
   * Constructs a User with a randomly generated ID.
   *
   * @param username The username of the user. Must not be null or empty.
   * @param passwordHash The encoded password hash. Must not be null or blank.
   * @param rfidTag Optional RFID tag.
   */
  public User(String username, String passwordHash, String rfidTag) {
    this(UUID.randomUUID(), username, passwordHash, rfidTag);
  }

  public UUID getId() {
    return id;
  }

  public String getUsername() {
    return username;
  }

  public String getPasswordHash() {
    return passwordHash;
  }

  public String getRfidTag() {
    return rfidTag;
  }
}
