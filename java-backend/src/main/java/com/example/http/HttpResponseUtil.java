package com.example.http;

import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import org.slf4j.Logger;

public final class HttpResponseUtil {
    private HttpResponseUtil() {
    }

    // Parse the request body as JSON and send a 400 response on invalid input
    public static JsonObject parseBody(RoutingContext ctx, Logger logger) {
        try {
            return ctx.body().asJsonObject();
        } catch (RuntimeException ex) {
            logger.warn("Ungueltiger Request-Body: {}", ex.getMessage());
            respondError(ctx, 400, "Ungueltiger JSON-Body.");
            return null;
        }
    }

    // Send a JSON response with the given status code
    public static void respondJson(RoutingContext ctx, int statusCode, JsonObject payload) {
        ctx.response()
                .setStatusCode(statusCode)
                .putHeader("Content-Type", "application/json")
                .end(payload.encode());
    }

    // Send a JSON error response
    public static void respondError(RoutingContext ctx, int statusCode, String message) {
        respondJson(ctx, statusCode, new JsonObject().put("error", message));
    }
}
