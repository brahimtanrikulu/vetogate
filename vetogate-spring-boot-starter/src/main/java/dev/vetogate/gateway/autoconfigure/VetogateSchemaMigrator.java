package dev.vetogate.gateway.autoconfigure;

import java.util.Objects;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

/**
 * Runs Vetogate's own Flyway migrations against the host {@link DataSource} using a dedicated
 * schema history table ({@value #HISTORY_TABLE}), leaving any host-managed Flyway migrations and
 * history untouched.
 */
@Component("vetogateSchemaMigrator")
public class VetogateSchemaMigrator {

    public static final String MIGRATIONS_LOCATION = "classpath:db/vetogate";

    public static final String HISTORY_TABLE = "vetogate_schema_history";

    private static final Logger log = LoggerFactory.getLogger(VetogateSchemaMigrator.class);

    public VetogateSchemaMigrator(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        MigrateResult result = Flyway.configure()
                .dataSource(dataSource)
                .locations(MIGRATIONS_LOCATION)
                .table(HISTORY_TABLE)
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .load()
                .migrate();
        log.info("Vetogate schema migration complete: table={} migrations_executed={} target_version={}",
                HISTORY_TABLE, result.migrationsExecuted, result.targetSchemaVersion);
    }
}
