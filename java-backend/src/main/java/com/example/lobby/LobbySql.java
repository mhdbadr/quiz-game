package com.example.lobby;

// This class only stores the SQL strings used by LobbyDbService.
public final class LobbySql {
    private LobbySql() {
    }

    // Find all Lobby sessions
    public static final String FIND_LOBBY_SQL = """
            SELECT id
            FROM game_sessions
            WHERE state = 'LOBBY'
            ORDER BY id DESC
            LIMIT 1
            """;

    // If no lobby session exists yet, a new one with default config is created.
    public static final String CREATE_LOBBY_SQL = """
            INSERT INTO game_sessions (round_length, state)
            VALUES ('Q5', 'LOBBY')
            """;

    // Load the current lobby config.
    public static final String LOAD_CONFIG_SQL = """
            SELECT round_length, allow_easy, allow_medium, allow_hard
            FROM game_sessions
            WHERE id = ?
            LIMIT 1
            """;

    // Load the category names for the current lobby
    public static final String LOAD_CATEGORIES_SQL = """
            SELECT c.name
            FROM game_session_categories gsc
            JOIN categories c ON c.id = gsc.category_id
            WHERE gsc.game_session_id = ?
            ORDER BY c.id ASC
            """;

    // This query builds the player list for the lobby screen.
    // Important:
    // - only players joined to the current lobby are shown
    // - players without a currently assigned controller are marked as disconnected
    // - the best highscore is shown as the score column
    public static final String LOAD_PLAYERS_SQL = """
            SELECT gsp.user_id AS user_id,
                   COALESCE(u.display_name, u.username) AS username,
                   CASE
                       WHEN ctrl.status IS NOT NULL AND ctrl.status <> 'OFFLINE'
                       THEN gsp.is_ready
                       ELSE 0
                   END AS is_ready,
                   ctrl.controller_id AS controller_id,
                   CASE
                       WHEN ctrl.status IS NULL OR ctrl.status = 'OFFLINE' THEN 1
                       ELSE 0
                   END AS disconnected,
                   COALESCE(score.best_points, 0) AS score
            FROM game_session_players gsp
            JOIN users u ON u.id = gsp.user_id
            LEFT JOIN controllers ctrl
                ON ctrl.id = (
                    SELECT c2.id
                    FROM controllers c2
                    WHERE c2.assigned_user_id = u.id
                    ORDER BY c2.updated_at DESC, c2.id DESC
                    LIMIT 1
                )
            LEFT JOIN (
                SELECT user_id, MAX(total_points) AS best_points
                FROM highscores
                GROUP BY user_id
            ) score ON score.user_id = u.id
            WHERE gsp.game_session_id = ?
            ORDER BY
                CASE WHEN ctrl.status IS NULL OR ctrl.status = 'OFFLINE' THEN 1 ELSE 0 END,
                username ASC
            """;

    public static final String FIND_USER_SQL = """
            SELECT id
            FROM users
            WHERE username = ?
            LIMIT 1
            """;

    public static final String FIND_USER_BY_IDP_SQL = """
            SELECT id
            FROM users
            WHERE idp_user_id = ?
            LIMIT 1
            """;

    public static final String FIND_USER_WITH_IDP_BY_USERNAME_SQL = """
            SELECT id, idp_user_id
            FROM users
            WHERE username = ?
            LIMIT 1
            """;

    public static final String LINK_USER_TO_IDP_SQL = """
            UPDATE users
            SET idp_user_id = ?
            WHERE id = ?
            """;

    public static final String CREATE_USER_SQL = """
            INSERT INTO users (username, password_hash, display_name)
            VALUES (?, ?, ?)
            """;

    public static final String CREATE_USER_FROM_IDP_SQL = """
            INSERT INTO users (username, password_hash, display_name, idp_user_id)
            VALUES (?, ?, ?, ?)
            """;

    public static final String JOIN_LOBBY_SQL = """
            INSERT IGNORE INTO game_session_players (game_session_id, user_id, is_ready)
            VALUES (?, ?, 0)
            """;

    public static final String LEAVE_ACTIVE_SESSIONS_SQL = """
            DELETE gsp
            FROM game_session_players gsp
            JOIN game_sessions gs ON gs.id = gsp.game_session_id
            WHERE gsp.user_id = ?
              AND gs.state IN ('LOBBY', 'COUNTDOWN', 'QUESTION', 'EVALUATION')
            """;

    public static final String TOGGLE_READY_SQL = """
            UPDATE game_session_players
            SET is_ready = CASE WHEN is_ready = 1 THEN 0 ELSE 1 END
            WHERE game_session_id = ? AND user_id = ?
            """;

    public static final String SAVE_CONFIG_SQL = """
            UPDATE game_sessions
            SET round_length = ?, allow_easy = ?, allow_medium = ?, allow_hard = ?
            WHERE id = ?
            """;

    public static final String DELETE_CATEGORIES_SQL = """
            DELETE FROM game_session_categories
            WHERE game_session_id = ?
            """;

    public static final String ADD_CATEGORY_SQL = """
            INSERT IGNORE INTO game_session_categories (game_session_id, category_id)
            SELECT ?, id
            FROM categories
            WHERE name = ?
            """;

    // A player blocks the game start when:
    // - the player is part of the current lobby
    // - and the player is not disconnected
    // - and the player is not ready yet
    public static final String NOT_READY_SQL = """
            SELECT COUNT(*) AS count_value
            FROM game_session_players gsp
            LEFT JOIN users u ON u.id = gsp.user_id
            LEFT JOIN controllers ctrl
                ON ctrl.id = (
                    SELECT c2.id
                    FROM controllers c2
                    WHERE c2.assigned_user_id = u.id
                    ORDER BY c2.updated_at DESC, c2.id DESC
                    LIMIT 1
                )
            WHERE gsp.game_session_id = ?
              AND gsp.is_ready = 0
              AND ctrl.status IS NOT NULL
              AND ctrl.status <> 'OFFLINE'
            """;

    // Counts how many questions match the current lobby config
    // Only questions from the selected categories are counted
    // The selected difficulty flags decide which difficulty values are allowed
    public static final String MATCHING_QUESTIONS_SQL = """
            SELECT gs.round_length, COUNT(q.id) AS count_value
            FROM game_sessions gs
            LEFT JOIN game_session_categories gsc ON gsc.game_session_id = gs.id
            LEFT JOIN questions q ON q.category_id = gsc.category_id
                AND q.is_active = 1
                AND (
                    (gs.allow_easy = 1 AND q.difficulty = 'EASY') OR
                    (gs.allow_medium = 1 AND q.difficulty = 'MEDIUM') OR
                    (gs.allow_hard = 1 AND q.difficulty = 'HARD')
                )
            WHERE gs.id = ?
            GROUP BY gs.id, gs.round_length
            """;

    public static final String DELETE_SESSION_QUESTIONS_SQL = """
            DELETE FROM game_session_questions
            WHERE game_session_id = ?
            """;

    // When the game starts, the session gets a fixed random question set
    public static final String SAVE_SESSION_QUESTIONS_SQL = """
            INSERT INTO game_session_questions (game_session_id, question_index, question_id)
            SELECT ?, picked.question_index, picked.question_id
            FROM (
                SELECT q.id AS question_id,
                       ROW_NUMBER() OVER (ORDER BY RAND()) AS question_index
                FROM game_sessions gs
                JOIN game_session_categories gsc ON gsc.game_session_id = gs.id
                JOIN questions q ON q.category_id = gsc.category_id
                WHERE gs.id = ?
                  AND q.is_active = 1
                  AND (
                      (gs.allow_easy = 1 AND q.difficulty = 'EASY') OR
                      (gs.allow_medium = 1 AND q.difficulty = 'MEDIUM') OR
                      (gs.allow_hard = 1 AND q.difficulty = 'HARD')
                  )
                ORDER BY RAND()
                LIMIT ?
            ) picked
            """;

    public static final String START_GAME_SQL = """
            UPDATE game_sessions
            SET state = 'COUNTDOWN', started_at = NOW()
            WHERE id = ?
            """;

    public static final String ABORT_OLD_GAMES_SQL = """
            UPDATE game_sessions
            SET state = 'ABORTED', ended_at = NOW()
            WHERE id <> ?
              AND state IN ('COUNTDOWN', 'QUESTION', 'EVALUATION')
            """;

    // This is only used to tell the lobby page that a game already started.
    public static final String FIND_ACTIVE_GAME_SQL = """
            SELECT id
            FROM game_sessions
            WHERE state = 'COUNTDOWN'
            ORDER BY id DESC
            LIMIT 1
            """;
}
