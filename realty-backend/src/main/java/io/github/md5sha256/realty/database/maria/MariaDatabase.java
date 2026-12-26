package io.github.md5sha256.realty.database.maria;

import io.github.md5sha256.realty.DatabaseSettings;
import io.github.md5sha256.realty.database.Database;
import io.github.md5sha256.realty.database.SqlSessionWrapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaActivityMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaAgentHistoryMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaContractMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdContractAgentInviteMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdContractAuctionMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdContractBidMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdContractBidPaymentMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdContractMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdContractOfferMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdContractOfferPaymentMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdContractSanctionedAuctioneerMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaFreeholdHistoryMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaLeaseholdContractMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaLeaseholdHistoryMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaLeaseholdModificationMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaLevyChoiceMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaPartyMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaPendingRefundMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaPlotAccessMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaPlotAccessMemberMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaRealtyRegionMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaRealtySchematicMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaRealtySignMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaRealtyWorldMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaRegionFeeMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaRegionTagMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaSaleFeeMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaSearchMapper;
import io.github.md5sha256.realty.database.maria.mapper.MariaStatisticsMapper;
import org.apache.ibatis.datasource.pooled.PooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.ibatis.type.JdbcType;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.logging.Logger;
import javax.sql.DataSource;

public class MariaDatabase implements Database {

    private final DatabaseSettings settings;
    private final PooledDataSource dataSource;
    private final SqlSessionFactory sessionFactory;
    private final Logger logger;

    public MariaDatabase(@NotNull DatabaseSettings settings, @NotNull Logger logger) {
        this.settings = settings;
        this.dataSource = new SessionPool(settings);
        this.dataSource.setPoolPingEnabled(true);
        this.dataSource.setPoolPingQuery("SELECT 1");
        this.dataSource.setPoolPingConnectionsNotUsedFor(600000);
        this.sessionFactory = buildSessionFactory(this.dataSource);
        this.logger = logger;
    }

    /**
     * Deadline queries compare SQL NOW() with JVM LocalDateTime values. Named zones require
     * optional MariaDB time-zone tables. Set a numeric offset once per physical connection
     * and refresh it on checkout after a daylight-saving transition.
     */
    private static final class SessionPool extends PooledDataSource {
        private static final DateTimeFormatter OFFSET = DateTimeFormatter.ofPattern("xxx");
        private final Map<Connection, String> offsets = Collections.synchronizedMap(new WeakHashMap<>());
        private final boolean explicitZone;

        SessionPool(DatabaseSettings settings) {
            super("org.mariadb.jdbc.Driver", jdbcUrl(settings), settings.username(), settings.password());
            explicitZone = overridesSessionZone(settings.url());
        }

        private static final boolean TRACE_SERVER_SQL = Boolean.getBoolean("hibernia.traceServerSql");

        @Override
        public Connection getConnection() throws SQLException {
            if (TRACE_SERVER_SQL && "Server thread".equals(Thread.currentThread().getName())) {
                System.getLogger("Hibernia.SQL").log(System.Logger.Level.WARNING,
                        "Server thread database checkout", new Throwable("Checkout call site"));
            }
            Connection connection = super.getConnection();
            if (explicitZone) return connection;
            try {
                Connection physical = PooledDataSource.unwrapConnection(connection);
                String offset = OffsetDateTime.now().format(OFFSET);
                if (!offset.equals(offsets.get(physical))) {
                    try (var statement = connection.prepareStatement("SET SESSION time_zone = ?")) {
                        statement.setString(1, offset);
                        statement.execute();
                    }
                    offsets.put(physical, offset);
                }
                return connection;
            } catch (SQLException | RuntimeException failure) {
                connection.close();
                throw failure;
            }
        }
    }

    static boolean overridesSessionZone(String url) {
        int query = url.indexOf('?');
        if (query < 0) return false;
        for (String option : url.substring(query + 1).split("&")) {
            String[] pair = option.split("=", 2);
            if (pair.length != 2) continue;
            if ("forceConnectionTimeZoneToSession".equalsIgnoreCase(pair[0])) return true;
            if ("connectionTimeZone".equalsIgnoreCase(pair[0]) && !"LOCAL".equalsIgnoreCase(pair[1])) return true;
        }
        return false;
    }

    private static String jdbcUrl(@NotNull DatabaseSettings settings) {
        String url = "jdbc:" + settings.url();
        boolean hasTimeZone = url.contains("connectionTimeZone=");
        boolean hasCollation = url.contains("connectionCollation=");
        if (hasTimeZone && hasCollation) {
            return url;
        }
        StringBuilder out = new StringBuilder(url);
        char separator = url.contains("?") ? '&' : '?';
        if (!hasTimeZone) {
            out.append(separator).append("connectionTimeZone=LOCAL");
            separator = '&';
        }
        if (!hasCollation) {
            out.append(separator).append("connectionCollation=utf8mb4_unicode_ci");
        }
        return out.toString();
    }

    @Override
    public void close() {
        this.dataSource.forceCloseAll();
    }

    @NotNull
    private static SqlSessionFactory buildSessionFactory(@NotNull DataSource dataSource) {
        Environment environment = new Environment("production", new JdbcTransactionFactory(), dataSource);
        Configuration configuration = new Configuration(environment);
        configuration.getTypeHandlerRegistry().register(UUID.class, JdbcType.OTHER, UUIDAsBin16Handler.class);
        configuration.addMapper(MariaContractMapper.class);
        configuration.addMapper(MariaPartyMapper.class);
        configuration.addMapper(MariaLeaseholdContractMapper.class);
        configuration.addMapper(MariaLeaseholdModificationMapper.class);
        configuration.addMapper(MariaRealtyRegionMapper.class);
        configuration.addMapper(MariaFreeholdHistoryMapper.class);
        configuration.addMapper(MariaLeaseholdHistoryMapper.class);
        configuration.addMapper(MariaFreeholdContractAuctionMapper.class);
        configuration.addMapper(MariaFreeholdContractBidMapper.class);
        configuration.addMapper(MariaFreeholdContractMapper.class);
        configuration.addMapper(MariaFreeholdContractOfferMapper.class);
        configuration.addMapper(MariaFreeholdContractBidPaymentMapper.class);
        configuration.addMapper(MariaFreeholdContractOfferPaymentMapper.class);
        configuration.addMapper(MariaFreeholdContractSanctionedAuctioneerMapper.class);
        configuration.addMapper(MariaFreeholdContractAgentInviteMapper.class);
        configuration.addMapper(MariaAgentHistoryMapper.class);
        configuration.addMapper(MariaRealtySignMapper.class);
        configuration.addMapper(MariaRegionTagMapper.class);
        configuration.addMapper(MariaSearchMapper.class);
        configuration.addMapper(MariaActivityMapper.class);
        configuration.addMapper(MariaStatisticsMapper.class);
        configuration.addMapper(MariaRealtyWorldMapper.class);
        configuration.addMapper(MariaRealtySchematicMapper.class);
        configuration.addMapper(MariaRegionFeeMapper.class);
        configuration.addMapper(MariaLevyChoiceMapper.class);
        configuration.addMapper(MariaSaleFeeMapper.class);
        configuration.addMapper(MariaPendingRefundMapper.class);
        configuration.addMapper(MariaPlotAccessMapper.class);
        configuration.addMapper(MariaPlotAccessMemberMapper.class);
        return new SqlSessionFactoryBuilder().build(configuration);
    }

    @Override
    public void initializeSchema(@NotNull Path schemaFilesDirectory) throws IOException, SQLException {
        MariaSchemaMigrator.migrate(jdbcUrl(this.settings), this.settings.username(), this.settings.password(),
                schemaFilesDirectory, MariaSchemaMigrator.defaultMigrations(), this.logger);
    }

    @Override
    public @NotNull SqlSessionWrapper openSession() {
        return new MariaSqlSession(this.sessionFactory.openSession());
    }

    @Override
    public @NotNull SqlSessionWrapper openSession(boolean autoCommit) {
        return new MariaSqlSession(this.sessionFactory.openSession(autoCommit));
    }

    @Override
    public @NotNull SqlSessionWrapper openSession(@NotNull ExecutorType executorType, boolean autoCommit) {
        return new MariaSqlSession(this.sessionFactory.openSession(executorType, autoCommit));
    }
}
