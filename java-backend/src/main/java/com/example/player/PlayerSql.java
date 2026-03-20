package com.example.player;

public final class PlayerSql {

    private PlayerSql() {
    }

    public static final String UPSERT_CONTROLLER_SQL = """
            INSERT INTO controllers (controller_id, controller_type, status, last_seen_at)
            VALUES (?, ?, 'FREE', NOW())
            ON DUPLICATE KEY UPDATE
                controller_type = VALUES(controller_type),
                last_seen_at = NOW(),
                status = CASE
                    WHEN assigned_user_id IS NULL THEN 'FREE'
                    ELSE 'ASSIGNED'
                END
            """;

    public static final String FIND_CONTROLLER_BY_ID_SQL = """
            SELECT c.controller_id,
                   c.controller_type,
                   c.status,
                   c.last_seen_at,
                   u.idp_user_id AS bound_user_id
            FROM controllers c
            LEFT JOIN users u ON u.id = c.assigned_user_id
            WHERE c.controller_id = ?
            LIMIT 1
            """;

    public static final String LOAD_AVAILABLE_CONTROLLERS_SQL = """
            SELECT c.controller_id,
                   c.controller_type,
                   c.status,
                   c.last_seen_at,
                   CAST(NULL AS CHAR(36)) AS bound_user_id
            FROM controllers c
            WHERE c.status = 'FREE'
              AND c.assigned_user_id IS NULL
            ORDER BY c.controller_id ASC
            """;

    public static final String FIND_BINDING_BY_IDP_USER_SQL = """
            SELECT COALESCE(u.idp_user_id, CAST(u.id AS CHAR)) AS public_user_id,
                   COALESCE(u.display_name, u.username) AS username,
                   c.controller_id,
                   c.controller_type,
                   c.status,
                   c.updated_at
            FROM controllers c
            JOIN users u ON u.id = c.assigned_user_id
            WHERE u.idp_user_id = ?
            LIMIT 1
            """;

    public static final String FIND_BINDING_BY_CONTROLLER_SQL = """
            SELECT COALESCE(u.idp_user_id, CAST(u.id AS CHAR)) AS public_user_id,
                   COALESCE(u.display_name, u.username) AS username,
                   c.controller_id,
                   c.controller_type,
                   c.status,
                   c.updated_at
            FROM controllers c
            JOIN users u ON u.id = c.assigned_user_id
            WHERE c.controller_id = ?
              AND c.assigned_user_id IS NOT NULL
            LIMIT 1
            """;

    public static final String LOAD_ALL_BINDINGS_SQL = """
            SELECT COALESCE(u.idp_user_id, CAST(u.id AS CHAR)) AS public_user_id,
                   COALESCE(u.display_name, u.username) AS username,
                   c.controller_id,
                   c.controller_type,
                   c.status,
                   c.updated_at
            FROM controllers c
            JOIN users u ON u.id = c.assigned_user_id
            WHERE c.assigned_user_id IS NOT NULL
            ORDER BY c.updated_at ASC, c.controller_id ASC
            """;

    public static final String COUNT_BOUND_PLAYERS_SQL = """
            SELECT COUNT(*) AS count_value
            FROM controllers
            WHERE assigned_user_id IS NOT NULL
            """;

    public static final String FIND_CONTROLLER_BY_LOCAL_USER_SQL = """
            SELECT controller_id
            FROM controllers
            WHERE assigned_user_id = ?
            LIMIT 1
            """;

    public static final String BIND_CONTROLLER_SQL = """
            UPDATE controllers
            SET assigned_user_id = ?,
                status = 'ASSIGNED',
                last_seen_at = NOW()
            WHERE controller_id = ?
              AND controller_type = ?
              AND status = 'FREE'
              AND assigned_user_id IS NULL
            """;

    public static final String UNBIND_CONTROLLER_SQL = """
            UPDATE controllers
            SET assigned_user_id = NULL,
                status = CASE
                    WHEN status = 'OFFLINE' THEN 'OFFLINE'
                    ELSE 'FREE'
                END
            WHERE assigned_user_id = ?
            """;

    public static final String MARK_CONTROLLER_CONNECTED_SQL = """
            UPDATE controllers
            SET status = CASE
                    WHEN assigned_user_id IS NULL THEN 'FREE'
                    ELSE 'ASSIGNED'
                END,
                last_seen_at = NOW()
            WHERE controller_id = ?
            """;

    public static final String MARK_CONTROLLER_OFFLINE_SQL = """
            UPDATE controllers
            SET status = 'OFFLINE'
            WHERE controller_id = ?
            """;

    public static final String FIND_LOCAL_USER_BY_IDP_SQL = """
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

    public static final String CREATE_USER_FROM_IDP_SQL = """
            INSERT INTO users (username, password_hash, display_name, idp_user_id)
            VALUES (?, '', ?, ?)
            """;
}
