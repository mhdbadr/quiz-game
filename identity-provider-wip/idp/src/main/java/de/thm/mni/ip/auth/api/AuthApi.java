package de.thm.mni.ip.auth.api;

import de.thm.mni.ip.auth.api.dto.LoginRequest;
import de.thm.mni.ip.auth.api.dto.RfidLoginRequest;
import de.thm.mni.ip.auth.api.dto.SetRfidRequest;
import de.thm.mni.ip.auth.api.dto.TokenResponse;
import de.thm.mni.ip.auth.service.AuthService;
import de.thm.mni.ip.auth.util.TokenHandler;
import de.thm.mni.ip.user.api.dto.UserResponse;
import de.thm.mni.ip.user.service.UserService;
import de.thm.mni.ip.user.util.DuplicateRfidException;
import io.vertx.core.json.Json;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * AuthApi provides endpoints for user authentication and token verification.
 * It handles login requests and verifies user tokens.
 */
public class AuthApi {

  private static final Logger LOGGER = LogManager.getLogger(AuthApi.class);

  private final AuthService authService;
  private final UserService userService;
  private final TokenHandler tokenHandler;

  private final String TOKEN_TYPE_BEARER = "Bearer";// 15 minutes

  /**
   * Constructs an AuthApi instance with the provided AuthService and TokenHandler.
   *
   * @param authService the service for handling authentication logic
   * @param userService the service for handling user related operations
   * @param tokenHandler the handler for creating and verifying tokens
   */
  public AuthApi(
    AuthService authService,
    UserService userService,
    TokenHandler tokenHandler
  ) {
    if (authService == null) {
      throw new IllegalArgumentException("AuthService cannot be null");
    }
    if (userService == null) {
      throw new IllegalArgumentException("UserService cannot be null");
    }
    if (tokenHandler == null) {
      throw new IllegalArgumentException("TokenHandler cannot be null");
    }

    this.authService = authService;
    this.userService = userService;
    this.tokenHandler = tokenHandler;
  }

  /**
   * Appends the authentication routes to the provided router.
   *
   * @param router the router to which the routes will be added
   * @param apiBasePath the base path for the API endpoints
   */
  public void appendRouting(Router router, String apiBasePath) {
    router.post(apiBasePath + "/auth/token").handler(this::handleLogin);
    router.post(apiBasePath + "/auth/rfid").handler(this::handleRfidLogin);
    router.get(apiBasePath + "/auth/me").handler(this::handleVerify);
    router.put(apiBasePath + "/auth/me/rfid").handler(this::handleSetRfid);
    router.delete(apiBasePath + "/auth/me/rfid").handler(this::handleClearRfid);
  }

  private void handleVerify(RoutingContext rc) {
    var userId = resolveAuthorizedUserId(rc);
    if (userId == null) {
      return;
    }

    try {
      authService.getById(userId)
        .map(userOptional -> {
          if (userOptional.isEmpty()) {
            throw new NoSuchElementException("User not found");
          }
          return userOptional.get();
        })
        .map(user -> {
          return new UserResponse(
            user.getId(),
            user.getUsername(),
            user.getRfidTag()
          );
        })
        .onSuccess(userResponse -> {
            rc.response()
              .setStatusCode(200)
              .putHeader("Content-Type", "application/json")
              .end(Json.encode(userResponse));
        })
        .onFailure(throwable -> {
          LOGGER.error("Failed to verify token: {}", throwable.getMessage());
          unauthorized(rc);
        });
    } catch (Exception e) {
      LOGGER.error("Token verification failed: {}", e.getMessage());
      unauthorized(rc);
    }
  }

  private void handleLogin(RoutingContext rc) {
    var loginData = rc.body().asPojo(LoginRequest.class);
    if (loginData == null || loginData.username() == null || loginData.password() == null) {
      unauthorized(rc);
      return;
    }

    try {
      authService.authenticate(
        loginData.username(),
        loginData.password()
      )
      .map(tokenHandler::create)
        .onSuccess(token -> {
          rc.response()
            .setStatusCode(200)
            .putHeader("Content-Type", "application/json")
            .end(Json.encode(new TokenResponse(
              token,
              TOKEN_TYPE_BEARER
            )));
        })
        .onFailure(failure -> {
          LOGGER.error("Authentication failed: {}", failure.getMessage());
            unauthorized(rc);
        });
    } catch (IllegalArgumentException ex) {
      LOGGER.error("Invalid login request: {}", ex.getMessage());
      unauthorized(rc);
    }
  }

  private void handleRfidLogin(RoutingContext rc) {
    RfidLoginRequest loginData;
    try {
      loginData = rc.body().asPojo(RfidLoginRequest.class);
    } catch (Exception ex) {
      badRequest(rc, "Invalid request body");
      return;
    }

    if (loginData == null || loginData.rfidTag() == null) {
      badRequest(rc, "rfidTag is required");
      return;
    }

    authService.authenticateByRfid(loginData.rfidTag())
      .map(tokenHandler::create)
      .onSuccess(token -> {
        rc.response()
          .setStatusCode(200)
          .putHeader("Content-Type", "application/json")
          .end(Json.encode(new TokenResponse(
            token,
            TOKEN_TYPE_BEARER
          )));
      })
      .onFailure(failure -> {
        if (failure instanceof IllegalArgumentException) {
          badRequest(rc, failure.getMessage());
          return;
        }
        unauthorized(rc);
      });
  }

  private void handleSetRfid(RoutingContext rc) {
    var userId = resolveAuthorizedUserId(rc);
    if (userId == null) {
      return;
    }

    SetRfidRequest request;
    try {
      request = rc.body().asPojo(SetRfidRequest.class);
    } catch (Exception ex) {
      badRequest(rc, "Invalid request body");
      return;
    }

    if (request == null || request.rfidTag() == null) {
      badRequest(rc, "rfidTag is required");
      return;
    }

    authService.setRfid(userId, request.rfidTag())
      .onSuccess(v -> rc.response().setStatusCode(204).end())
      .onFailure(throwable -> {
        if (throwable instanceof IllegalArgumentException) {
          badRequest(rc, throwable.getMessage());
          return;
        }
        if (throwable instanceof NoSuchElementException) {
          notFound(rc, "User not found");
          return;
        }
        if (throwable instanceof DuplicateRfidException) {
          conflict(rc, "RFID already assigned");
          return;
        }

        var message = throwable.getMessage() == null ? "" : throwable.getMessage().toLowerCase();
        if (message.contains("duplicate") || message.contains("unique")) {
          conflict(rc, "RFID already assigned");
          return;
        }

        LOGGER.error("Failed to set RFID: {}", throwable.getMessage());
        internalServerError(rc);
      });
  }

  private void handleClearRfid(RoutingContext rc) {
    var userId = resolveAuthorizedUserId(rc);
    if (userId == null) {
      return;
    }

    authService.clearRfid(userId)
      .onSuccess(v -> rc.response().setStatusCode(204).end())
      .onFailure(throwable -> {
        if (throwable instanceof IllegalArgumentException) {
          badRequest(rc, throwable.getMessage());
          return;
        }
        if (throwable instanceof NoSuchElementException) {
          notFound(rc, "User not found");
          return;
        }
        LOGGER.error("Failed to clear RFID: {}", throwable.getMessage());
        internalServerError(rc);
      });
  }

  private UUID resolveAuthorizedUserId(RoutingContext rc) {
    var authorization = rc.request().getHeader("Authorization");
    if (authorization == null || !authorization.startsWith(TOKEN_TYPE_BEARER + " ")) {
      unauthorized(rc);
      return null;
    }

    var token = authorization.substring(TOKEN_TYPE_BEARER.length()).trim();

    try {
      return tokenHandler.verify(token);
    } catch (Exception e) {
      LOGGER.error("Token verification failed: {}", e.getMessage());
      unauthorized(rc);
      return null;
    }
  }

  private void badRequest(RoutingContext rc, String message) {
    rc.response()
      .setStatusCode(400)
      .end(message);
  }

  private void notFound(RoutingContext rc, String message) {
    rc.response()
      .setStatusCode(404)
      .end(message);
  }

  private void conflict(RoutingContext rc, String message) {
    rc.response()
      .setStatusCode(409)
      .end(message);
  }

  private void internalServerError(RoutingContext rc) {
    rc.response()
      .setStatusCode(500)
      .end("Internal Server Error");
  }

  private void unauthorized(RoutingContext rc) {
    rc.response()
      .setStatusCode(401)
      .end("Unauthorized");
  }
}
