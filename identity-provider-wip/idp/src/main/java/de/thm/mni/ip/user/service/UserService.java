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

  private static final Pattern RFID_ALLOWED_CHARS = Pattern.compile("^[0-9A-Fa-f:\\-\\s]+$");
  // DB column users.rfid_uid has VARCHAR(64). Canonical format stores pairs separated by spaces.
  private static final int MAX_RFID_HEX_LENGTH = 42; // 21 bytes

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

    final String normalizedRfidTag;
    try {
      normalizedRfidTag = normalizeOptionalRfidTag(rfidTag);
    } catch (IllegalArgumentException ex) {
      return Future.failedFuture(ex);
    }

    return userDB.create(new User(
      id,
      username,
      PasswordEncoder.encode(rawPassword),
      normalizedRfidTag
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

    return userDB.findByRfidTag(normalizedRfidTag)
      .compose(foundByRfid -> {
        if (foundByRfid.isPresent() && !foundByRfid.get().getId().equals(userId)) {
          return Future.failedFuture(new DuplicateRfidException("RFID already exists"));
        }
        return userDB.updateRfidTag(userId, normalizedRfidTag);
      })
      .recover(throwable -> {
        if (throwable instanceof NoSuchElementException) {
          return Future.failedFuture(new NoSuchElementException("User not found"));
        }
        return Future.failedFuture(throwable);
      });
  }

  public Future<Void> clearRfid(UUID userId) {
    if (userId == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }

    return userDB.updateRfidTag(userId, null)
      .recover(throwable -> {
        if (throwable instanceof NoSuchElementException) {
          return Future.failedFuture(new NoSuchElementException("User not found"));
        }
        return Future.failedFuture(throwable);
      });
  }

  private String normalizeRfidTag(String rfidTag) {
    if (rfidTag == null || rfidTag.isBlank()) {
      throw new IllegalArgumentException("RFID cannot be null or blank");
    }

    var raw = rfidTag.trim();
    if (!RFID_ALLOWED_CHARS.matcher(raw).matches()) {
      throw new IllegalArgumentException("RFID format is invalid");
    }

    var compactHex = raw
      .replaceAll("[\\s:-]+", "")
      .toUpperCase(Locale.ROOT);

    if (compactHex.isEmpty() || compactHex.length() % 2 != 0) {
      throw new IllegalArgumentException("RFID format is invalid");
    }

    if (compactHex.length() > MAX_RFID_HEX_LENGTH) {
      throw new IllegalArgumentException("RFID is too long");
    }
    if (!compactHex.matches("^[0-9A-F]+$")) {
      throw new IllegalArgumentException("RFID format is invalid");
    }

    var canonical = new StringBuilder(compactHex.length() + (compactHex.length() / 2) - 1);
    for (int i = 0; i < compactHex.length(); i += 2) {
      if (i > 0) {
        canonical.append(' ');
      }
      canonical.append(compactHex, i, i + 2);
    }
    return canonical.toString();
  }

  private String normalizeOptionalRfidTag(String rfidTag) {
    if (rfidTag == null || rfidTag.isBlank()) {
      return null;
    }
    return normalizeRfidTag(rfidTag);
  }
}
