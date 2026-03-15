package com.example.highscore;

import io.vertx.core.AsyncResult;
import io.vertx.core.Handler;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

public class HighscoreService {
    // Service class to handle business logic related to highscores
    private final HighscoreRepository highscoreRepository;

    public HighscoreService() {
        this.highscoreRepository = new HighscoreRepository();
    }

    public void fetchHighscores(String roundLength, Handler<AsyncResult<JsonObject>> handler) {
        // Fetch the top highscores from the repository
        highscoreRepository.fetchTopHighscores(roundLength, repositoryRes -> {
            // pass the error to the handler if the repository call fails
            if (repositoryRes.failed()) {
                handler.handle(io.vertx.core.Future.failedFuture(repositoryRes.cause()));
                return;
            }

            // create a JsonObject to hold the highscores
            JsonArray highscores = repositoryRes.result();
            handler.handle(io.vertx.core.Future.succeededFuture(new JsonObject()
                    .put("highscores", highscores)
                    .put("count", highscores.size())
                    .put("roundLength", roundLength)));
        });
    }
}
