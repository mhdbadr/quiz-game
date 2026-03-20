package com.example.highscore;

import com.example.http.HttpController;
import com.example.http.HttpResponseUtil;
import io.vertx.core.Vertx;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class HighscoreController implements HttpController {
    // Logger for error handling and debugging
    private static final Logger logger = LoggerFactory.getLogger(HighscoreController.class);
    // Service instance to interact with the database
    private final HighscoreService highscoreService;

    public HighscoreController(Vertx vertx) { this.highscoreService = new HighscoreService(); }

    @Override
    public void registerRoutes(Router router) {
        // Register route for fetching top highscores for one round length.
        router.get("/api/highscores").handler(this::handleTopHighscores);
    }

    // Return the top 20 highscores for one required round length.
    private void handleTopHighscores(RoutingContext ctx) {
        // request specific round length.
        String roundLength = normalizeRoundLength(ctx.request().getParam("roundLength"));
        if (roundLength == null) {
            HttpResponseUtil.respondError(ctx, 400, "roundLength fehlt oder ist ungueltig.");
            return;
        }

        // Fetch highscores from the service.
        highscoreService.fetchHighscores(roundLength, result -> {
            if (result.failed()) {
                logger.error("Highscores konnten nicht geladen werden.", result.cause());
                HttpResponseUtil.respondError(ctx, 500, "Highscores konnten nicht geladen werden.");
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Normalize UI values like 5/10/20 to the enum values stored in the DB.
    private String normalizeRoundLength(String roundLength) {
        if (roundLength == null || roundLength.isBlank()) {
            return null;
        }

        return switch (roundLength.trim().toUpperCase()) {
            case "Q5", "5" -> "Q5";
            case "Q10", "10" -> "Q10";
            case "Q20", "20" -> "Q20";
            default -> null;
        };
    }
}
