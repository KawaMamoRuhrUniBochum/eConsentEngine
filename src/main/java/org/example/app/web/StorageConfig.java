package org.example.app.web;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.example.app.auth.InMemoryAuditStore;
import org.example.app.auth.InMemoryAuthSessionStore;
import org.example.app.auth.InMemoryUserStore;
import org.example.app.auth.JdbcAuditStore;
import org.example.app.auth.JdbcAuthSessionStore;
import org.example.app.auth.JdbcUserStore;
import org.example.app.delivery.InMemoryDeliveryStore;
import org.example.app.delivery.JdbcDeliveryStore;
import org.example.app.store.InMemoryConsentStore;
import org.example.app.store.InMemoryFormVersionStore;
import org.example.app.store.InMemoryPdfStore;
import org.example.app.store.InMemoryPolicyCatalogStore;
import org.example.app.store.InMemorySessionStore;
import org.example.app.store.InMemoryWithdrawalTemplateStore;
import org.example.app.store.jdbc.Db;
import org.example.app.store.jdbc.JdbcConsentStore;
import org.example.app.store.jdbc.JdbcFormVersionStore;
import org.example.app.store.jdbc.JdbcPdfStore;
import org.example.app.store.jdbc.JdbcPolicyCatalogStore;
import org.example.app.store.jdbc.JdbcSessionStore;
import org.example.app.store.jdbc.JdbcWithdrawalTemplateStore;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Locale;

/**
 * Chooses where the data lives: {@code econsent.storage=memory} (default, data is lost on restart) or {@code postgres}.
 * With PostgreSQL the Flyway migrations in {@code db/migration} run at start, so the schema is created and updated by the
 * application. A wrong setting or an unreachable database stops the start with a message that names the problem.
 */
@Configuration
public class StorageConfig {
    private static final Logger logger = LoggerFactory.getLogger(StorageConfig.class);

    @Bean(destroyMethod = "close")
    Stores stores(@Value("${econsent.storage:memory}") String storage,
                  @Value("${econsent.db.url:}") String url,
                  @Value("${econsent.db.username:}") String username,
                  @Value("${econsent.db.password:}") String password,
                  @Value("${econsent.db.pool-size:10}") int poolSize,
                  @Value("${econsent.db.migrate:true}") boolean migrate) {
        String kind = storage == null ? "memory" : storage.trim().toLowerCase(Locale.ROOT);
        return switch (kind) {
            case "memory" -> {
                logger.info("Storage: memory. All data is lost when the application stops (econsent.storage=postgres keeps it).");
                yield new Stores("memory", new InMemoryFormVersionStore(), new InMemorySessionStore(), new InMemoryConsentStore(),
                        new InMemoryPdfStore(), new InMemoryPolicyCatalogStore(), new InMemoryDeliveryStore(),
                        new InMemoryUserStore(), new InMemoryAuthSessionStore(), new InMemoryAuditStore(), new InMemoryWithdrawalTemplateStore(), null);
            }
            case "postgres" -> postgres(url, username, password, poolSize, migrate);
            default -> throw new IllegalStateException("econsent.storage must be memory or postgres, got: " + storage);
        };
    }

    private static Stores postgres(String url, String username, String password, int poolSize, boolean migrate) {
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("econsent.storage=postgres needs econsent.db.url, for example jdbc:postgresql://localhost:5432/econsent");
        }
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setUsername(username);
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(Math.max(2, poolSize));
        cfg.setPoolName("econsent");
        cfg.setConnectionTimeout(10_000);
        HikariDataSource ds;
        try {
            ds = new HikariDataSource(cfg);
        } catch (RuntimeException e) {
            throw new IllegalStateException("The database cannot be reached (econsent.db.url=" + url + "): " + e.getMessage(), e);
        }
        try {
            if (migrate) {
                var result = Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
                logger.info("Database schema is at version {} ({} migrations applied now)", result.targetSchemaVersion, result.migrationsExecuted);
            }
        } catch (RuntimeException e) {
            ds.close();
            throw new IllegalStateException("The database migration failed: " + e.getMessage(), e);
        }
        logger.info("Storage: PostgreSQL {}", url);
        Db db = new Db(ds);
        return new Stores("postgres", new JdbcFormVersionStore(db), new JdbcSessionStore(db), new JdbcConsentStore(db),
                new JdbcPdfStore(db), new JdbcPolicyCatalogStore(db), new JdbcDeliveryStore(db),
                new JdbcUserStore(db), new JdbcAuthSessionStore(db), new JdbcAuditStore(db), new JdbcWithdrawalTemplateStore(db), ds);
    }
}
