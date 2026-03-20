package de.thm.mni.ip;

import de.thm.mni.ip.util.config.CorsConfig;
import de.thm.mni.ip.util.EnvironmentVariableReader;
import de.thm.mni.ip.util.config.DatabaseConfig;
import de.thm.mni.ip.util.config.ServerConfig;
import de.thm.mni.ip.util.security.RSAKeyPair;
import de.thm.mni.ip.util.security.RSAKeyReader;
import io.vertx.core.http.HttpMethod;
import org.flywaydb.core.Flyway;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The entry point for the Identity Provider (IdP) application.
 */
public class Start {
    private static final Logger LOGGER = LogManager.getLogger(Start.class);

    public static void main(String[] args) {
        var host = EnvironmentVariableReader.get("HOST", "localhost");
        var port = EnvironmentVariableReader.getAsInt("PORT", 8080);

        // Load rsa keys
        var publicKeyFileName = EnvironmentVariableReader.get("RSA_PUBLIC_KEY_PATH", "./keys/public-key.pem");
        var privateKeyPathFileName = EnvironmentVariableReader.get("RSA_PRIVATE_KEY_PATH", "./keys/private-key.pem");

        RSAKeyPair rsaKeyPair = null;
        try {
            rsaKeyPair = new RSAKeyPair(
                    RSAKeyReader.readPublicKey(Path.of(publicKeyFileName)),
                    RSAKeyReader.readPrivateKey(Path.of(privateKeyPathFileName))
            );
        } catch (Exception e) {
            LOGGER.error("Failed to load RSA keys: " + e.getMessage(), e);
            System.exit(9);
        }

        // Load configuration
        var corsOrigins = Arrays.stream(EnvironmentVariableReader
                        .get("CORS_ORIGIN", String.format("http://%s:%d", host, port))
                        .split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .collect(Collectors.toSet());

        var corsConfig = new CorsConfig(
                corsOrigins,
                Set.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE),
                Set.of("Content-Type", "Authorization")
        );

        // SQL Database configuration
        var databaseConfig = new DatabaseConfig(
                EnvironmentVariableReader.get("DB_JDBC_STRING", "jdbc:h2:mem:idp;DB_CLOSE_DELAY=-1"),
                EnvironmentVariableReader.get("DB_USER", "sa"),
                EnvironmentVariableReader.get("DB_PASSWORD", "sa")
        );

        runDatabaseMigrations(databaseConfig);

        var serverConfig = new ServerConfig(
                host,
                port,
                corsConfig,
                rsaKeyPair,
                databaseConfig
        );

        var server = IdentityProviderServer.start(
                serverConfig,
                () -> LOGGER.info("Server started on " + serverConfig.host() + ":" + serverConfig.port()),
                throwable -> {
                    LOGGER.error(throwable.getMessage(), throwable);
                    System.exit(1);
                }
        );

        // add shutdown hook
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(
                    () -> LOGGER.info("Server stopped"),
                    throwable -> LOGGER.error("Failed to stop server: " + throwable.getMessage())
            );
        }));
    }

    private static void runDatabaseMigrations(DatabaseConfig databaseConfig) {
        try {
            var flyway = Flyway.configure()
                    .dataSource(
                            databaseConfig.jdbcUrl(),
                            databaseConfig.username(),
                            databaseConfig.password()
                    )
                    .baselineOnMigrate(true)
                    .locations("classpath:db/migration")
                    .load();

            flyway.migrate();
            LOGGER.info("Database migrations applied successfully");
        } catch (Exception e) {
            LOGGER.error("Failed to run database migrations", e);
            System.exit(8);
        }
    }
}
