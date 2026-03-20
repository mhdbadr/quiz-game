package com.example.player;

import com.example.database.DatabaseClient;
import com.example.player.dto.BindControllerRequest;
import com.example.player.model.ConnectionStatus;
import com.example.player.model.ControllerInfo;
import com.example.player.model.ControllerType;
import com.example.player.model.PlayerBinding;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static com.example.player.PlayerSql.BIND_CONTROLLER_SQL;
import static com.example.player.PlayerSql.COUNT_BOUND_PLAYERS_SQL;
import static com.example.player.PlayerSql.CREATE_USER_FROM_IDP_SQL;
import static com.example.player.PlayerSql.FIND_BINDING_BY_CONTROLLER_SQL;
import static com.example.player.PlayerSql.FIND_BINDING_BY_IDP_USER_SQL;
import static com.example.player.PlayerSql.FIND_CONTROLLER_BY_ID_SQL;
import static com.example.player.PlayerSql.FIND_CONTROLLER_BY_LOCAL_USER_SQL;
import static com.example.player.PlayerSql.FIND_LOCAL_USER_BY_IDP_SQL;
import static com.example.player.PlayerSql.FIND_USER_WITH_IDP_BY_USERNAME_SQL;
import static com.example.player.PlayerSql.LINK_USER_TO_IDP_SQL;
import static com.example.player.PlayerSql.LOAD_ALL_BINDINGS_SQL;
import static com.example.player.PlayerSql.LOAD_AVAILABLE_CONTROLLERS_SQL;
import static com.example.player.PlayerSql.MARK_CONTROLLER_CONNECTED_SQL;
import static com.example.player.PlayerSql.MARK_CONTROLLER_OFFLINE_SQL;
import static com.example.player.PlayerSql.UNBIND_CONTROLLER_SQL;
import static com.example.player.PlayerSql.UPSERT_CONTROLLER_SQL;

public class PlayerRepository {

    // Store the current runtime state for MQTT and game flow.
    private static final ConcurrentMap<String, ControllerInfo> controllersById = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, PlayerBinding> bindingsByUserId = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, String> userIdByControllerId = new ConcurrentHashMap<>();

    private final JDBCPool db;
    private volatile boolean idpBridgeSchemaChecked;

    public PlayerRepository() {
        this.db = DatabaseClient.getInstance();
    }

    public void upsertController(String controllerId, ControllerType controllerType, Handler<AsyncResult<ControllerInfo>> handler) {
        db.preparedQuery(UPSERT_CONTROLLER_SQL)
            .execute(Tuple.of(controllerId, controllerType.name()), upsert -> {
                if (upsert.failed()) {
                    handler.handle(Future.failedFuture(upsert.cause()));
                    return;
                }

                getControllerById(controllerId, loaded -> {
                    if (loaded.failed()) {
                        handler.handle(Future.failedFuture(loaded.cause()));
                        return;
                    }

                    Optional<ControllerInfo> controller = loaded.result();
                    if (controller.isEmpty()) {
                        handler.handle(Future.failedFuture(new IllegalStateException("Controller not found after upsert")));
                        return;
                    }

                    rememberController(controller.get());
                    handler.handle(Future.succeededFuture(controller.get()));
                });
            });
    }

    public void getControllerById(String controllerId, Handler<AsyncResult<Optional<ControllerInfo>>> handler) {
        ensureIdpBridgeSchema(schema -> {
            if (schema.failed()) {
                handler.handle(Future.failedFuture(schema.cause()));
                return;
            }

            db.preparedQuery(FIND_CONTROLLER_BY_ID_SQL).execute(Tuple.of(controllerId), query -> {
                if (query.failed()) {
                    handler.handle(Future.failedFuture(query.cause()));
                    return;
                }

                var rows = query.result().iterator();
                if (!rows.hasNext()) {
                    handler.handle(Future.succeededFuture(Optional.empty()));
                    return;
                }

                ControllerInfo controller = mapController(rows.next());
                rememberController(controller);
                handler.handle(Future.succeededFuture(Optional.of(controller)));
            });
        });
    }

    public void getAvailableControllers(Handler<AsyncResult<List<ControllerInfo>>> handler) {
        db.query(LOAD_AVAILABLE_CONTROLLERS_SQL).execute(query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            var controllers = new ArrayList<ControllerInfo>();
            for (Row row : query.result()) {
                ControllerInfo controller = mapController(row);
                rememberController(controller);
                controllers.add(controller);
            }
            handler.handle(Future.succeededFuture(controllers));
        });
    }

    public void getBindingByUserId(String idpUserId, Handler<AsyncResult<Optional<PlayerBinding>>> handler) {
        ensureIdpBridgeSchema(schema -> {
            if (schema.failed()) {
                handler.handle(Future.failedFuture(schema.cause()));
                return;
            }

            db.preparedQuery(FIND_BINDING_BY_IDP_USER_SQL).execute(Tuple.of(idpUserId), query -> {
                if (query.failed()) {
                    handler.handle(Future.failedFuture(query.cause()));
                    return;
                }

                var rows = query.result().iterator();
                if (!rows.hasNext()) {
                    handler.handle(Future.succeededFuture(Optional.empty()));
                    return;
                }

                PlayerBinding binding = mapBinding(rows.next());
                rememberBinding(binding);
                handler.handle(Future.succeededFuture(Optional.of(binding)));
            });
        });
    }

    public void getBindingByControllerId(String controllerId, Handler<AsyncResult<Optional<PlayerBinding>>> handler) {
        ensureIdpBridgeSchema(schema -> {
            if (schema.failed()) {
                handler.handle(Future.failedFuture(schema.cause()));
                return;
            }

            db.preparedQuery(FIND_BINDING_BY_CONTROLLER_SQL).execute(Tuple.of(controllerId), query -> {
                if (query.failed()) {
                    handler.handle(Future.failedFuture(query.cause()));
                    return;
                }

                var rows = query.result().iterator();
                if (!rows.hasNext()) {
                    handler.handle(Future.succeededFuture(Optional.empty()));
                    return;
                }

                PlayerBinding binding = mapBinding(rows.next());
                rememberBinding(binding);
                handler.handle(Future.succeededFuture(Optional.of(binding)));
            });
        });
    }

    public void getAllBindings(Handler<AsyncResult<List<PlayerBinding>>> handler) {
        ensureIdpBridgeSchema(schema -> {
            if (schema.failed()) {
                handler.handle(Future.failedFuture(schema.cause()));
                return;
            }

            db.query(LOAD_ALL_BINDINGS_SQL).execute(query -> {
                if (query.failed()) {
                    handler.handle(Future.failedFuture(query.cause()));
                    return;
                }

                var bindings = new ArrayList<PlayerBinding>();
                for (Row row : query.result()) {
                    PlayerBinding binding = mapBinding(row);
                    rememberBinding(binding);
                    bindings.add(binding);
                }

                handler.handle(Future.succeededFuture(bindings));
            });
        });
    }

    public void getBoundPlayerCount(Handler<AsyncResult<Integer>> handler) {
        db.query(COUNT_BOUND_PLAYERS_SQL).execute(query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            var rows = query.result().iterator();
            if (!rows.hasNext()) {
                handler.handle(Future.succeededFuture(0));
                return;
            }

            Row row = rows.next();
            Number count = (Number) row.getValue("count_value");
            handler.handle(Future.succeededFuture(count == null ? 0 : count.intValue()));
        });
    }

    public void bindController(BindControllerRequest request, ControllerInfo controller,
                               Handler<AsyncResult<PlayerBinding>> handler) {
        resolveOrCreateLocalUserId(request.getUserId(), request.getUsername(), userResolved -> {
            if (userResolved.failed()) {
                handler.handle(Future.failedFuture(userResolved.cause()));
                return;
            }

            Long localUserId = userResolved.result();
            db.preparedQuery(BIND_CONTROLLER_SQL)
                .execute(Tuple.of(localUserId, controller.getControllerId(), controller.getControllerType().name()), updated -> {
                    if (updated.failed()) {
                        handler.handle(Future.failedFuture(updated.cause()));
                        return;
                    }

                    if (updated.result().rowCount() < 1) {
                        handler.handle(Future.failedFuture(new IllegalStateException("Controller is already bound")));
                        return;
                    }

                    var binding = new PlayerBinding(
                        request.getUserId(),
                        request.getUsername(),
                        controller.getControllerId(),
                        controller.getControllerType(),
                        Instant.now()
                    );
                    binding.setConnected(true);
                    rememberBinding(binding);
                    handler.handle(Future.succeededFuture(binding));
                });
        });
    }

    public void unbindByUserId(String idpUserId, Handler<AsyncResult<Void>> handler) {
        findLocalUserIdByIdpUserId(idpUserId, userQuery -> {
            if (userQuery.failed()) {
                handler.handle(Future.failedFuture(userQuery.cause()));
                return;
            }

            Long localUserId = userQuery.result();
            if (localUserId == null) {
                handler.handle(Future.succeededFuture());
                return;
            }

            db.preparedQuery(UNBIND_CONTROLLER_SQL).execute(Tuple.of(localUserId), unbound -> {
                if (unbound.failed()) {
                    handler.handle(Future.failedFuture(unbound.cause()));
                    return;
                }

                removeBinding(idpUserId);
                handler.handle(Future.succeededFuture());
            });
        });
    }

    // Update the connection status in the current runtime state and persist it for MQTT heartbeat checks.
    public void updateControllerStatus(String controllerId, ConnectionStatus status, Handler<AsyncResult<Void>> handler) {
        String sql = status == ConnectionStatus.CONNECTED ? MARK_CONTROLLER_CONNECTED_SQL : MARK_CONTROLLER_OFFLINE_SQL;
        db.preparedQuery(sql).execute(Tuple.of(controllerId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            // Update the runtime state.
            ControllerInfo controller = controllersById.get(controllerId);
            if (controller != null) {
                if (status == ConnectionStatus.CONNECTED) {
                    controller.markConnected();
                } else {
                    controller.markDisconnected();
                }
            }

            // Update the runtime state for the bound player
            String userId = userIdByControllerId.get(controllerId);
            if (userId != null) {
                PlayerBinding binding = bindingsByUserId.get(userId);
                if (binding != null) {
                    binding.setConnected(status == ConnectionStatus.CONNECTED);
                    if (status != ConnectionStatus.CONNECTED) {
                        binding.setReady(false);
                    }
                }
            }

            handler.handle(Future.succeededFuture());
        });
    }

    // Update the ready flag in the current runtime state.
    public boolean updatePlayerReady(String userId, boolean ready) {
        PlayerBinding binding = bindingsByUserId.get(userId);
        if (binding == null) {
            return false;
        }

        binding.setReady(ready);
        return true;
    }

    // Return all known controllers for MQTT heartbeat checks.
    public List<ControllerInfo> getAllControllers() {
        var controllers = new ArrayList<>(controllersById.values());
        controllers.sort(Comparator.comparing(ControllerInfo::getControllerId));
        return controllers;
    }

    // Return one known binding by controller id.
    public Optional<PlayerBinding> getBindingByControllerId(String controllerId) {
        String userId = userIdByControllerId.get(controllerId);
        if (userId == null) {
            return Optional.empty();
        }

        return Optional.ofNullable(bindingsByUserId.get(userId));
    }

    // Return all known bindings in the current runtime state.
    public List<PlayerBinding> getAllBindings() {
        return new ArrayList<>(bindingsByUserId.values());
    }

    // Disconnect controllers that have not sent a heartbeat in time.
    public List<ControllerInfo> disconnectControllersWithoutHeartbeat(long timeoutMs) {
        Instant cutoff = Instant.now().minusMillis(timeoutMs);
        return disconnectControllersWithoutSignalSince(cutoff);
    }

    // Disconnect controllers that did not answer after a ping was sent.
    public List<ControllerInfo> disconnectControllersWithoutPongSince(Instant pingSentAt) {
        return disconnectControllersWithoutSignalSince(pingSentAt);
    }

    public void hasBindingForLocalUser(Long localUserId, Handler<AsyncResult<Boolean>> handler) {
        db.preparedQuery(FIND_CONTROLLER_BY_LOCAL_USER_SQL).execute(Tuple.of(localUserId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            handler.handle(Future.succeededFuture(query.result().iterator().hasNext()));
        });
    }

    private ControllerInfo mapController(Row row) {
        String controllerId = row.getString("controller_id");
        ControllerType controllerType = ControllerType.from(row.getString("controller_type"));
        String rawStatus = row.getString("status");

        var controller = new ControllerInfo(controllerId, controllerType);
        String boundUserId = row.getString("bound_user_id");
        if (boundUserId != null && !boundUserId.isBlank()) {
            controller.bindToUser(boundUserId);
        }

        if ("OFFLINE".equalsIgnoreCase(rawStatus)) {
            controller.markDisconnected();
        } else {
            controller.markConnected();
        }

        return controller;
    }

    private PlayerBinding mapBinding(Row row) {
        String userId = row.getString("public_user_id");
        String username = row.getString("username");
        String controllerId = row.getString("controller_id");
        ControllerType controllerType = ControllerType.from(row.getString("controller_type"));
        String rawStatus = row.getString("status");
        Instant joinedAt = toInstant(row.getValue("updated_at"));

        var binding = new PlayerBinding(userId, username, controllerId, controllerType, joinedAt);
        binding.setConnected(!"OFFLINE".equalsIgnoreCase(rawStatus));
        binding.setReady(false);
        return binding;
    }

    private Instant toInstant(Object temporal) {
        if (temporal == null) {
            return Instant.now();
        }
        if (temporal instanceof Instant instant) {
            return instant;
        }
        if (temporal instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (temporal instanceof LocalDateTime localDateTime) {
            return localDateTime.toInstant(ZoneOffset.UTC);
        }
        if (temporal instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return Instant.now();
    }

    private void resolveOrCreateLocalUserId(String idpUserId, String username, Handler<AsyncResult<Long>> handler) {
        ensureIdpBridgeSchema(schema -> {
            if (schema.failed()) {
                handler.handle(Future.failedFuture(schema.cause()));
                return;
            }

            findLocalUserIdByIdpUserId(idpUserId, foundByIdp -> {
                if (foundByIdp.failed()) {
                    handler.handle(Future.failedFuture(foundByIdp.cause()));
                    return;
                }

                if (foundByIdp.result() != null) {
                    handler.handle(Future.succeededFuture(foundByIdp.result()));
                    return;
                }

                findUserWithIdpByUsername(username, foundByUsername -> {
                    if (foundByUsername.failed()) {
                        handler.handle(Future.failedFuture(foundByUsername.cause()));
                        return;
                    }

                    Row existing = foundByUsername.result();
                    if (existing == null) {
                        db.preparedQuery(CREATE_USER_FROM_IDP_SQL)
                            .execute(Tuple.of(username, username, idpUserId), created -> {
                                if (created.failed()) {
                                    handler.handle(Future.failedFuture(created.cause()));
                                    return;
                                }

                                findLocalUserIdByIdpUserId(idpUserId, handler);
                            });
                        return;
                    }

                    Long localUserId = toLong(existing.getValue("id"));
                    String existingIdpUserId = existing.getString("idp_user_id");

                    if (existingIdpUserId == null || existingIdpUserId.isBlank()) {
                        db.preparedQuery(LINK_USER_TO_IDP_SQL).execute(Tuple.of(idpUserId, localUserId), linked -> {
                            if (linked.failed()) {
                                handler.handle(Future.failedFuture(linked.cause()));
                                return;
                            }

                            handler.handle(Future.succeededFuture(localUserId));
                        });
                        return;
                    }

                    if (idpUserId.equals(existingIdpUserId)) {
                        handler.handle(Future.succeededFuture(localUserId));
                        return;
                    }

                    handler.handle(Future.failedFuture(new IllegalStateException(
                        "Benutzername ist bereits mit einem anderen Account verknuepft."
                    )));
                });
            });
        });
    }

    private void findLocalUserIdByIdpUserId(String idpUserId, Handler<AsyncResult<Long>> handler) {
        ensureIdpBridgeSchema(schema -> {
            if (schema.failed()) {
                handler.handle(Future.failedFuture(schema.cause()));
                return;
            }

            db.preparedQuery(FIND_LOCAL_USER_BY_IDP_SQL).execute(Tuple.of(idpUserId), query -> {
                if (query.failed()) {
                    handler.handle(Future.failedFuture(query.cause()));
                    return;
                }

                var rows = query.result().iterator();
                if (!rows.hasNext()) {
                    handler.handle(Future.succeededFuture((Long) null));
                    return;
                }

                handler.handle(Future.succeededFuture(toLong(rows.next().getValue("id"))));
            });
        });
    }

    private void findUserWithIdpByUsername(String username, Handler<AsyncResult<Row>> handler) {
        db.preparedQuery(FIND_USER_WITH_IDP_BY_USERNAME_SQL).execute(Tuple.of(username), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            var rows = query.result().iterator();
            if (!rows.hasNext()) {
                handler.handle(Future.succeededFuture((Row) null));
                return;
            }

            handler.handle(Future.succeededFuture(rows.next()));
        });
    }

    private Long toLong(Object rawValue) {
        if (rawValue == null) {
            return null;
        }
        if (rawValue instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(rawValue));
    }

    private void ensureIdpBridgeSchema(Handler<AsyncResult<Void>> handler) {
        if (idpBridgeSchemaChecked) {
            handler.handle(Future.succeededFuture());
            return;
        }

        db.query("ALTER TABLE users ADD COLUMN idp_user_id CHAR(36) NULL").execute(addColumn -> {
            if (addColumn.failed() && !isIgnorableSchemaError(addColumn.cause(), "duplicate column")) {
                handler.handle(Future.failedFuture(addColumn.cause()));
                return;
            }

            db.query("ALTER TABLE users ADD UNIQUE KEY uq_users_idp_user_id (idp_user_id)").execute(addIndex -> {
                if (addIndex.failed() && !isIgnorableSchemaError(addIndex.cause(), "duplicate key name")) {
                    handler.handle(Future.failedFuture(addIndex.cause()));
                    return;
                }

                idpBridgeSchemaChecked = true;
                handler.handle(Future.succeededFuture());
            });
        });
    }

    private boolean isIgnorableSchemaError(Throwable cause, String pattern) {
        if (cause == null || cause.getMessage() == null) {
            return false;
        }

        return cause.getMessage().toLowerCase().contains(pattern);
    }

    // Update the runtime state with the loaded or modified controller info
    private void rememberController(ControllerInfo controller) {
        controllersById.compute(controller.getControllerId(), (id, existing) -> {
            ControllerInfo current = existing != null ? existing : controller;

            // If the controller already exists in the runtime state,
            // we want to keep the existing connection status and bound user info
            if (existing != null) {
                if (controller.getStatus() == ConnectionStatus.CONNECTED) {
                    current.markConnected();
                } else {
                    current.markDisconnected();
                }
            }

            if (controller.getBoundUserId() != null && !controller.getBoundUserId().isBlank()) {
                current.bindToUser(controller.getBoundUserId());
                userIdByControllerId.put(controller.getControllerId(), controller.getBoundUserId());
            }

            return current;
        });
    }

    // Update the runtime state with the loaded or modified binding info
    private void rememberBinding(PlayerBinding binding) {
        bindingsByUserId.put(binding.getUserId(), binding);
        userIdByControllerId.put(binding.getControllerId(), binding.getUserId());

        ControllerInfo controller = controllersById.get(binding.getControllerId());
        if (controller != null) {
            controller.bindToUser(binding.getUserId());
            if (binding.isConnected()) {
                controller.markConnected();
            } else {
                controller.markDisconnected();
            }
        }
    }

    // Remove the user binding from the runtime state and update the bound controller info
    private void removeBinding(String userId) {
        PlayerBinding binding = bindingsByUserId.remove(userId);
        if (binding == null) {
            return;
        }

        userIdByControllerId.remove(binding.getControllerId());
        ControllerInfo controller = controllersById.get(binding.getControllerId());
        if (controller != null) {
            controller.unbind();
        }
    }

    // Find controllers that are still marked as connected but did not send a heartbeat or pong signal
    private List<ControllerInfo> disconnectControllersWithoutSignalSince(Instant cutoff) {
        var disconnectedControllers = new ArrayList<ControllerInfo>();


        for (ControllerInfo controller : controllersById.values()) {
            if (controller.getStatus() != ConnectionStatus.CONNECTED) {
                continue;
            }

            if (controller.getLastHeartbeatAt().isAfter(cutoff)) {
                continue;
            }

            controller.markDisconnected(); // Disconnect the controller in the runtime state

            // Also update the bound player state if there is a binding for this controller
            PlayerBinding binding = getBindingByControllerId(controller.getControllerId()).orElse(null);
            if (binding != null) {
                binding.setConnected(false);
                binding.setReady(false);
            }

            disconnectedControllers.add(controller);
        }

        disconnectedControllers.sort(Comparator.comparing(ControllerInfo::getControllerId));
        return disconnectedControllers;
    }
}
