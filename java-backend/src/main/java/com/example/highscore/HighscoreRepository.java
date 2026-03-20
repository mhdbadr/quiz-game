package com.example.highscore;

import com.example.database.DatabaseClient;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.sqlclient.Row;

public class HighscoreRepository {
    // Repository class to interact with the database for highscore-related operations.
    private final JDBCPool jdbcPool;

    public HighscoreRepository() {
        this.jdbcPool = DatabaseClient.getInstance();
    }

    // Load the top 20 highscores for one round length.
    public void fetchTopHighscores(String roundLength, Handler<AsyncResult<JsonArray>> handler) {
        // The controller already validates the parameter, so the query always filters by round length.
        String sql = """
                SELECT
                    COALESCE(u.display_name, u.username) AS username,
                    h.total_points AS score,
                    h.total_response_time_ms AS response_time_ms,
                    h.round_length AS round_length,
                    h.created_at AS created_at
                FROM highscores h
                JOIN users u ON u.id = h.user_id
                WHERE h.round_length = ?
                ORDER BY h.total_points DESC, h.total_response_time_ms ASC, h.created_at ASC
                LIMIT 20
                """;

        // Execute the query with a prepared statement to prevent SQL injection.
        jdbcPool.preparedQuery(sql).execute(io.vertx.sqlclient.Tuple.of(roundLength), queryRes -> {
            if (queryRes.failed()) {
                // Pass the DB error to the caller.
                handler.handle(Future.failedFuture(queryRes.cause()));
                return;
            }

            // Convert the query result to a JsonArray.
            JsonArray highscores = toHighscoreArray(queryRes.result());
            handler.handle(Future.succeededFuture(highscores));
        });
    }

    // Convert the database rows to a JsonArray.
    private JsonArray toHighscoreArray(io.vertx.sqlclient.RowSet<Row> rows) {
        JsonArray highscores = new JsonArray();
        int rank = 1;
        for (Row row : rows) {
            Number scoreValue = (Number) row.getValue("score");
            Number responseTimeValue = (Number) row.getValue("response_time_ms");

            highscores.add(new JsonObject()
                    .put("rank", rank++)
                    .put("username", row.getString("username"))
                    .put("score", scoreValue == null ? 0 : scoreValue.doubleValue())
                    .put("responseTimeMs", responseTimeValue == null ? 0 : responseTimeValue.longValue())
                    .put("roundLength", row.getString("round_length"))
                    .put("createdAt", row.getValue("created_at") == null ? null : row.getValue("created_at").toString()));
        }
        return highscores;
    }
}
