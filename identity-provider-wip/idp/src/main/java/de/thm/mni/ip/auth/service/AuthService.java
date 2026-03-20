package de.thm.mni.ip.auth.service;

import de.thm.mni.ip.auth.util.InvalidCredentialsException;
import de.thm.mni.ip.user.db.UserDB;
import de.thm.mni.ip.user.model.User;
import de.thm.mni.ip.user.util.DuplicateRfidException;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.Locale;
import java.util.regex.Pattern;

import de.thm.mni.ip.util.security.PasswordEncoder;
import io.vertx.core.Future;

/**
 * Service for user authentication.
 * Provides methods to authenticate users and retrieve user information.
 */
public class AuthService {

  private static final Pattern RFID_ALLOWED_CHARS = Pattern.compile("^[0-9A-Fa-f:\\-\\s]+$");
  private static final int MAX_RFID_HEX_LENGTH = 42; // 21 bytes

  private final UserDB userDB;

  /**
   * Constructs an AuthService with the specified UserDB.
   *
   * @param userDB The UserDB to access user.
   *
   * @throws IllegalArgumentException if userDB is null.
   */
  public AuthService(UserDB userDB) {
    if (userDB == null) {
      throw new IllegalArgumentException("UserDB cannot be null");
    }
    this.userDB = userDB;
  }

  /**
   * Authenticate a user with username and password.
   *
   * @param username The username of the user.
   * @param password The password of the user.
   *
   * @return The authenticated user.
   *
   * @throws NoSuchElementException if the user is not found.
   * @throws InvalidCredentialsException if the password is invalid.
   */
  public Future<User> authenticate(String username, String password) {
    return userDB.findByUsername(username)
      .map(searchResult -> {
          if (searchResult.isEmpty()) {
            throw new NoSuchElementException("User not found");
          }

          var user = searchResult.get();

          if (PasswordEncoder.matches(password, user.getPasswordHash())) {
            return user;
          }

          throw new InvalidCredentialsException("Invalid password");
        }
      );
  }

  /**
   * Authenticate a user with an RFID tag.
   *
   * @param rfidTag The RFID tag.
   * @return The authenticated user.
   */
  public Future<User> authenticateByRfid(String rfidTag) {
    final String normalizedRfidTag;
    try {
      normalizedRfidTag = normalizeRfidTag(rfidTag);
    } catch (IllegalArgumentException ex) {
      return Future.failedFuture(ex);
    }

    return userDB.findByRfidTag(normalizedRfidTag)
      .map(searchResult -> {
        if (searchResult.isEmpty()) {
          throw new NoSuchElementException("RFID tag not found");
        }
        return searchResult.get();
      });
  }

  /**
   * Retrieves a user by their ID.
   *
   * @param id The UUID of the user.
   * @return An Optional containing the user if found, or empty if not found.
   *
   * @throws IllegalArgumentException if the ID is null.
   */
  public Future<Optional<User>> getById(UUID id) {
    if (id == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }
    return userDB.find(id);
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

        var user = foundUser.get();
        return userDB.findByRfidTag(normalizedRfidTag)
          .compose(foundByRfid -> {
            if (foundByRfid.isPresent() && !foundByRfid.get().getId().equals(userId)) {
              return Future.failedFuture(new DuplicateRfidException("RFID already exists"));
            }

            return userDB.update(new User(
              user.getId(),
              user.getUsername(),
              user.getPasswordHash(),
              normalizedRfidTag
            ));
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

        var user = foundUser.get();
        return userDB.update(new User(
          user.getId(),
          user.getUsername(),
          user.getPasswordHash(),
          null
        ));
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
}
