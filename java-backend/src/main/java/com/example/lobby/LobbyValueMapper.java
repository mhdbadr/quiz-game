package com.example.lobby;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.RowSet;

import java.util.Iterator;

// This class contains only small helper methods used by LobbyDbService.
public final class LobbyValueMapper {
    private LobbyValueMapper() {
    }

    // map a single player row to a JsonObject for the frontend.
    // This is used in the LOAD_PLAYERS_SQL query.
    public static JsonObject mapPlayer(Row row) {
        Number score = (Number) row.getValue("score");
        return new JsonObject()
                .put("userId", row.getLong("user_id"))
                .put("username", row.getString("username"))
                .put("ready", isTrue(row.getValue("is_ready")))
                .put("controllerId", row.getString("controller_id"))
                .put("disconnected", isTrue(row.getValue("disconnected")))
                .put("score", score == null ? 0 : score.doubleValue());
    }

    // checks if a JsonArray contains a string value, ignoring case.
    public static boolean hasText(JsonArray values, String expected) {
        for (Object value : values) {
            if (expected.equalsIgnoreCase(String.valueOf(value))) {
                return true;
            }
        }
        return false;
    }

    // checks if a value is "true"
    public static boolean isTrue(Object value) {
        if (value instanceof Boolean bool) return bool;
        if (value instanceof Number number) return number.intValue() == 1;
        return false;
    }

    // maps the question count to the corresponding round length string used in the database.
    public static String toRoundLength(Integer questionCount) {
        if (questionCount == null || questionCount == 5) return "Q5";
        if (questionCount == 10) return "Q10";
        if (questionCount == 20) return "Q20";
        return "Q5";
    }

    // maps the round length string from the database to the corresponding question count.
    public static int fromRoundLength(String roundLength) {
        if ("Q10".equalsIgnoreCase(roundLength)) return 10;
        if ("Q20".equalsIgnoreCase(roundLength)) return 20;
        return 5;
    }

    // helper methods to read integer values from the database
    public static int readInt(RowSet<Row> rows, String column) {
        Iterator<Row> iterator = rows.iterator();
        if (!iterator.hasNext()) {
            return 0;
        }
        return readInt(iterator.next(), column);
    }

    // helper method to read an integer value from a single row
    public static int readInt(Row row, String column) {
        Number value = (Number) row.getValue(column);
        return value == null ? 0 : value.intValue();
    }

    // helper method to read a long value from a single row
    public static long readLong(Row row, String column) {
        Number value = (Number) row.getValue(column);
        return value.longValue();
    }
}
