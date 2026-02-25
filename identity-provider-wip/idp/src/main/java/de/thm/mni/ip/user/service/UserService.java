package de.thm.mni.ip.user.service;

import de.thm.mni.ip.user.db.UserDB;
import de.thm.mni.ip.user.model.User;
import de.thm.mni.ip.user.util.DuplicateRfidException;
import de.thm.mni.ip.util.security.PasswordEncoder;
import io.vertx.core.Future;

import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Service for managing users.
 * Provides methods to create, retrieve, update, and delete users.
 */
public class UserService {

  private static final Pattern RFID_PATTERN = Pattern.compile("^([0-9A-Fa-f]{2}([ :]))*[0-9A-Fa-f]{2}$");

  private final UserDB userDB;

  /**
   * Constructs a UserService with the specified UserDB.
   *
   * @param userDB The UserDB to access user data.
   * @throws IllegalArgumentException if userDB is null.
   */
  public UserService(UserDB userDB) {
    this.userDB = userDB;
  }

  /**
   * Creates a new user with a hashed password.
   *
   * @param id The user id.
   * @param username The username.
   * @param rawPassword The plain text password to hash.
   * @param rfidTag Optional RFID tag.
   */
  public Future<Void> create(UUID id, String username, String rawPassword, String rfidTag) {
    if (id == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }
    if (username == null || username.isBlank()) {
      return Future.failedFuture(new IllegalArgumentException("Username cannot be null or blank"));
    }
    if (rawPassword == null || rawPassword.isBlank()) {
      return Future.failedFuture(new IllegalArgumentException("Password cannot be null or blank"));
    }

    return userDB.create(new User(
      id,
      username,
      PasswordEncoder.encode(rawPassword),
      rfidTag
    ));
  }

  /**
   * Retrieves a user by their ID.
   *
   * @param id The ID of the user to retrieve.
   * @return An Optional containing the user if found, or empty if not found.
   * @throws IllegalArgumentException if the ID is null.
   */
  public Future<Optional<User>> getById(UUID id) {
    if (id == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }
    return userDB.find(id);
  }

  /**
   * Retrieves all users.
   *
   * @return A list of all users.
   */
  public Future<List<User>> getAll() {
    return userDB.getAll();
  }

  /**
   * Updates an existing user.
   *
   * @param user The user to update.
   * @throws IllegalArgumentException if the user is null.
   */
  public Future<Void> update(User user) {
    if (user == null) {
      return Future.failedFuture(new IllegalArgumentException("User cannot be null"));
    }
    return userDB.update(user);
  }

  /**
   * Deletes a user by their ID.
   *
   * @param userId The ID of the user to delete.
   * @throws IllegalArgumentException if the userId is null.
   */
  public Future<Void> deleteById(UUID userId) {
    if (userId == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }
    return userDB.delete(userId);
  }

  public Future<Void> setRfid(UUID userId, String rfidTag) {
    if (userId == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }

    final String normalizedRfidTag;
    try {
      normalizedRfidTag = normalizeRfidTag(rfidTag);
    } catch (IllegalArgumentException ex) {
      return Future.failedFuture(ex);
    }

    return userDB.find(userId)
      .compose(foundUser -> {
        if (foundUser.isEmpty()) {
          return Future.failedFuture(new NoSuchElementException("User not found"));
        }

        return userDB.findByRfidTag(normalizedRfidTag)
          .compose(foundByRfid -> {
            if (foundByRfid.isPresent() && !foundByRfid.get().getId().equals(userId)) {
              return Future.failedFuture(new DuplicateRfidException("RFID already exists"));
            }
            return userDB.updateRfidTag(userId, normalizedRfidTag);
          });
      });
  }

  public Future<Void> clearRfid(UUID userId) {
    if (userId == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }

    return userDB.find(userId)
      .compose(foundUser -> {
        if (foundUser.isEmpty()) {
          return Future.failedFuture(new NoSuchElementException("User not found"));
        }
        return userDB.updateRfidTag(userId, null);
      });
  }

  private String normalizeRfidTag(String rfidTag) {
    if (rfidTag == null || rfidTag.isBlank()) {
      throw new IllegalArgumentException("RFID cannot be null or blank");
    }

    var normalized = rfidTag.trim()
      .replaceAll("\\s+", " ")
      .toUpperCase(Locale.ROOT);

    if (normalized.length() > 64) {
      throw new IllegalArgumentException("RFID is too long");
    }
    if (!RFID_PATTERN.matcher(normalized).matches()) {
      throw new IllegalArgumentException("RFID format is invalid");
    }

    return normalized;
  }
}
