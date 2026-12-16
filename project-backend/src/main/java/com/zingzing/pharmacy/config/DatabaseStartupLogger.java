package com.zingzing.pharmacy.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.Arrays;

/**
 * Logs which database engine and JDBC URL the application is really using, so a
 * misconfiguration is visible immediately instead of silently running on H2.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DatabaseStartupLogger implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DatabaseStartupLogger.class);

    private final DataSource dataSource;
    private final Environment environment;

    public DatabaseStartupLogger(DataSource dataSource, Environment environment) {
        this.dataSource = dataSource;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            String url = meta.getURL();
            log.info("Database engine: {} {} | JDBC URL: {} | database user: {} | catalog: {}",
                    meta.getDatabaseProductName(), meta.getDatabaseProductVersion(), url, meta.getUserName(),
                    connection.getCatalog());
            boolean h2Profile = Arrays.asList(environment.getActiveProfiles()).contains("h2");
            if (url != null && url.startsWith("jdbc:h2:") && !h2Profile) {
                log.warn("Running on an in-memory H2 database without the 'h2' profile: data will NOT be persisted.");
            } else if (h2Profile) {
                log.warn("'h2' profile active: using a throwaway in-memory database. Data is lost on shutdown.");
            }
        }
    }
}
