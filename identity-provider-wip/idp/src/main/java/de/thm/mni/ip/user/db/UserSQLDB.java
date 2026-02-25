package de.thm.mni.ip.user.db;

import de.thm.mni.ip.user.model.User;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;

import java.util.*;

/**
 * SQL implementation of UserDB backed by the configured JDBC pool.
 */
public class UserSQLDB implements UserDB {

  // jdbc connection pool for database operations
  private final Pool pool;

  /**
   * Constructor for UserSQLDB.
   *
   * @param pool the connection pool to use for database operations
   * @throws NullPointerException if the pool is null
   */
  public UserSQLDB(Pool pool) {
    Objects.requireNonNull(pool);
    this.pool = pool;
  }

  public Future<Void> create(User user) {
    if (user == null) {
      return Future.failedFuture("User must not be null");
    }

    return pool.preparedQuery("INSERT INTO users (id, username, password_hash, rfid_uid) VALUES (?, ?, ?, ?)")
            .execute(Tuple.of(
                    user.getId(),
                    user.getUsername(),
                    user.getPasswordHash(),
                    user.getRfidTag())
            )
            .map(rowSet -> {
              if (rowSet.rowCount() == 0) {
                throw new RuntimeException("Failed to create user in the database");
              }
              return null; // Void return type
            });
  }

  @Override
  public Future<List<User>> getAll() {
    return pool
            .preparedQuery("SELECT id, username, password_hash, rfid_uid FROM users")
            .execute()
            .map(rowSet -> {
              List<User> users = new ArrayList<>();
              for (Row row : rowSet) {
                users.add(mapRowToUser(row));
              }
              return users;
            });
  }

  @Override
  public Future<Optional<User>> find(UUID id) {
    if (id == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }

    return pool.preparedQuery("SELECT id, username, password_hash, rfid_uid FROM users WHERE id = ?")
            .execute(Tuple.of(id))
            .map(rowSet -> {
              var iterator = rowSet.iterator();
              if (!iterator.hasNext()) {
                return Optional.empty();
              }
              Row row = iterator.next();
              User user = mapRowToUser(row);
              return Optional.of(user);
            });
  }

  @Override
  public Future<Void> update(User user) {
    if (user == null) {
      return Future.failedFuture("User must not be null");
    }

    return pool
            .preparedQuery(
                    "UPDATE users " +
                            "SET username = ?, password_hash = ?, rfid_uid = ? " +
                            "WHERE id = ?"
            )
            .execute(Tuple.of(
                    user.getUsername(),
                    user.getPasswordHash(),
                    user.getRfidTag(),
                    user.getId()
            ))
            .compose(rowSet -> {
              if (rowSet.rowCount() == 0) {
                return Future.failedFuture(
                        new NoSuchElementException("No user with id " + user.getId())
                );
              }
              return Future.succeededFuture();
            });
  }


  @Override
  public Future<Void> delete(UUID id) {
    if (id == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }

    return pool
            .preparedQuery("DELETE FROM users WHERE id = ?")
            .execute(Tuple.of(id))
            .compose(rowSet -> {
              if (rowSet.rowCount() == 0) {
                return Future.failedFuture(
                        new NoSuchElementException("No user with id " + id)
                );
              }
              return Future.succeededFuture();
            });
  }

  @Override
  public Future<Optional<User>> findByUsername(String username) {
    if (username == null) {
      return Future.failedFuture(new IllegalArgumentException("Username cannot be null"));
    }

    return pool.preparedQuery("SELECT id, username, password_hash, rfid_uid FROM users WHERE username = ?")
      .execute(Tuple.of(username))
      .map(rowSet -> {
        var iterator = rowSet.iterator();
        if (!iterator.hasNext()) {
          return Optional.empty();
        }
        return Optional.of(mapRowToUser(iterator.next()));
      });
  }

  @Override
  public Future<Optional<User>> findByRfidTag(String rfidTag) {
    if (rfidTag == null) {
      return Future.failedFuture(new IllegalArgumentException("RFID tag cannot be null"));
    }

    return pool.preparedQuery("SELECT id, username, password_hash, rfid_uid FROM users WHERE rfid_uid = ?")
      .execute(Tuple.of(rfidTag))
      .map(rowSet -> {
        var iterator = rowSet.iterator();
        if (!iterator.hasNext()) {
          return Optional.empty();
        }
        return Optional.of(mapRowToUser(iterator.next()));
      });
  }

  @Override
  public Future<Void> updateRfidTag(UUID userId, String rfidTag) {
    if (userId == null) {
      return Future.failedFuture(new IllegalArgumentException("ID cannot be null"));
    }

    return pool.preparedQuery("UPDATE users SET rfid_uid = ? WHERE id = ?")
      .execute(Tuple.of(rfidTag, userId))
      .compose(rowSet -> {
        if (rowSet.rowCount() == 0) {
          return Future.failedFuture(new NoSuchElementException("No user with id " + userId));
        }
        return Future.succeededFuture();
      });
  }

  private User mapRowToUser(Row row) {
    UUID id = row.getUUID("id");
    String username = row.getString("username");
    String passwordHash = row.getString("password_hash");
    String rfidUid = row.getString("rfid_uid");

    return new User(id, username, passwordHash, rfidUid);
  }
}
