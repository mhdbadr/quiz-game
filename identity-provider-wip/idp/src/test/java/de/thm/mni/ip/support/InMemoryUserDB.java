package de.thm.mni.ip.support;

import de.thm.mni.ip.user.db.UserDB;
import de.thm.mni.ip.user.model.User;
import io.vertx.core.Future;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * In-memory UserDB for unit tests.
 */
public class InMemoryUserDB implements UserDB {
  private final Map<UUID, User> usersById = new HashMap<>();
  private final Map<String, UUID> idByUsername = new HashMap<>();
  private final Map<String, UUID> idByRfid = new HashMap<>();

  @Override
  public Future<Void> create(User user) {
    if (user == null) {
      return Future.failedFuture(new IllegalArgumentException("User cannot be null"));
    }

    var existingByUsername = idByUsername.get(user.getUsername());
    if (existingByUsername != null && !existingByUsername.equals(user.getId())) {
      return Future.failedFuture(new IllegalStateException("Username already exists"));
    }

    if (user.getRfidTag() != null) {
      var existingByRfid = idByRfid.get(user.getRfidTag());
      if (existingByRfid != null && !existingByRfid.equals(user.getId())) {
        return Future.failedFuture(new IllegalStateException("RFID already exists"));
      }
      idByRfid.put(user.getRfidTag(), user.getId());
    }

    usersById.put(user.getId(), user);
    idByUsername.put(user.getUsername(), user.getId());
    return Future.succeededFuture();
  }

  @Override
  public Future<Optional<User>> find(UUID id) {
    if (id == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }
    return Future.succeededFuture(Optional.ofNullable(usersById.get(id)));
  }

  @Override
  public Future<List<User>> getAll() {
    return Future.succeededFuture(new ArrayList<>(usersById.values()));
  }

  @Override
  public Future<Void> update(User user) {
    if (user == null) {
      return Future.failedFuture(new IllegalArgumentException("User cannot be null"));
    }
    if (!usersById.containsKey(user.getId())) {
      return Future.failedFuture(new NoSuchElementException("User not found"));
    }

    var previous = usersById.get(user.getId());
    if (!previous.getUsername().equals(user.getUsername())) {
      var existingByUsername = idByUsername.get(user.getUsername());
      if (existingByUsername != null && !existingByUsername.equals(user.getId())) {
        return Future.failedFuture(new IllegalStateException("Username already exists"));
      }
      idByUsername.remove(previous.getUsername());
      idByUsername.put(user.getUsername(), user.getId());
    }

    if (previous.getRfidTag() != null && !previous.getRfidTag().equals(user.getRfidTag())) {
      idByRfid.remove(previous.getRfidTag());
    }
    if (user.getRfidTag() != null) {
      var existingByRfid = idByRfid.get(user.getRfidTag());
      if (existingByRfid != null && !existingByRfid.equals(user.getId())) {
        return Future.failedFuture(new IllegalStateException("RFID already exists"));
      }
      idByRfid.put(user.getRfidTag(), user.getId());
    }

    usersById.put(user.getId(), user);
    return Future.succeededFuture();
  }

  @Override
  public Future<Void> delete(UUID userId) {
    if (userId == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }
    var removed = usersById.remove(userId);
    if (removed == null) {
      return Future.failedFuture(new NoSuchElementException("User not found"));
    }

    idByUsername.remove(removed.getUsername());
    if (removed.getRfidTag() != null) {
      idByRfid.remove(removed.getRfidTag());
    }
    return Future.succeededFuture();
  }

  @Override
  public Future<Optional<User>> findByUsername(String username) {
    if (username == null) {
      return Future.failedFuture(new IllegalArgumentException("Username cannot be null"));
    }
    var userId = idByUsername.get(username);
    if (userId == null) {
      return Future.succeededFuture(Optional.empty());
    }
    return Future.succeededFuture(Optional.ofNullable(usersById.get(userId)));
  }

  @Override
  public Future<Optional<User>> findByRfidTag(String rfidTag) {
    if (rfidTag == null) {
      return Future.failedFuture(new IllegalArgumentException("RFID tag cannot be null"));
    }
    var userId = idByRfid.get(rfidTag);
    if (userId == null) {
      return Future.succeededFuture(Optional.empty());
    }
    return Future.succeededFuture(Optional.ofNullable(usersById.get(userId)));
  }

  @Override
  public Future<Void> updateRfidTag(UUID userId, String rfidTag) {
    if (userId == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }

    var existing = usersById.get(userId);
    if (existing == null) {
      return Future.failedFuture(new NoSuchElementException("User not found"));
    }

    if (rfidTag != null) {
      var existingByRfid = idByRfid.get(rfidTag);
      if (existingByRfid != null && !existingByRfid.equals(userId)) {
        return Future.failedFuture(new IllegalStateException("RFID already exists"));
      }
    }

    if (existing.getRfidTag() != null) {
      idByRfid.remove(existing.getRfidTag());
    }
    if (rfidTag != null) {
      idByRfid.put(rfidTag, userId);
    }

    usersById.put(
      userId,
      new User(
        existing.getId(),
        existing.getUsername(),
        existing.getPasswordHash(),
        rfidTag
      )
    );

    return Future.succeededFuture();
  }
}
