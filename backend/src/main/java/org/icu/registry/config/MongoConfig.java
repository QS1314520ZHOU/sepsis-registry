package org.icu.registry.config;

import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.ServerAddress;
import com.mongodb.connection.ClusterConnectionMode;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.concurrent.TimeUnit;

@Configuration
public class MongoConfig {
    private static final Logger log = LoggerFactory.getLogger(MongoConfig.class);

    @Bean(name = "smartcareMongoClient", destroyMethod = "close")
    public MongoClient smartcareMongoClient(
            @Value("${mongodb.smartcare.host}") String host,
            @Value("${mongodb.smartcare.port}") int port,
            @Value("${mongodb.smartcare.username}") String username,
            @Value("${mongodb.smartcare.password}") String password,
            @Value("${mongodb.smartcare.authentication-database}") String authSource) {
        return createClient("SmartCare", host, port, username, password, authSource);
    }

    @Bean(name = "datacenterMongoClient", destroyMethod = "close")
    public MongoClient datacenterMongoClient(
            @Value("${mongodb.datacenter.host}") String host,
            @Value("${mongodb.datacenter.port}") int port,
            @Value("${mongodb.datacenter.username}") String username,
            @Value("${mongodb.datacenter.password}") String password,
            @Value("${mongodb.datacenter.authentication-database}") String authSource) {
        return createClient("DataCenter", host, port, username, password, authSource);
    }

    @Bean(name = "registryMongoClient", destroyMethod = "close")
    public MongoClient registryMongoClient(
            @Value("${mongodb.registry.host}") String host,
            @Value("${mongodb.registry.port}") int port,
            @Value("${mongodb.registry.username}") String username,
            @Value("${mongodb.registry.password}") String password,
            @Value("${mongodb.registry.authentication-database}") String authSource) {
        return createClient("icu_sepsis_dgx", host, port, username, password, authSource);
    }

    @Bean
    public MongoTemplate smartcareTemplate(@Qualifier("smartcareMongoClient") MongoClient client,
            @Value("${mongodb.smartcare.database}") String database) {
        return new MongoTemplate(client, database);
    }

    @Bean
    public MongoTemplate datacenterTemplate(@Qualifier("datacenterMongoClient") MongoClient client,
            @Value("${mongodb.datacenter.database}") String database) {
        return new MongoTemplate(client, database);
    }

    @Bean
    public MongoTemplate registryTemplate(@Qualifier("registryMongoClient") MongoClient client,
            @Value("${mongodb.registry.database}") String database) {
        return new MongoTemplate(client, database);
    }

    @Bean
    public ApplicationRunner verifyMongoDatabaseAccess(
            @Qualifier("smartcareMongoClient") MongoClient smartcareClient,
            @Qualifier("datacenterMongoClient") MongoClient datacenterClient,
            @Qualifier("registryMongoClient") MongoClient registryClient,
            @Qualifier("registryTemplate") MongoTemplate registryTemplate,
            @Value("${mongodb.smartcare.database}") String smartcare,
            @Value("${mongodb.datacenter.database}") String datacenter,
            @Value("${mongodb.registry.database}") String registry) {
        return args -> {
            verify(smartcareClient, smartcare);
            verify(datacenterClient, datacenter);
            verify(registryClient, registry);
            ensureResearchIndexes(registryTemplate);
        };
    }

    private void ensureResearchIndexes(MongoTemplate registry) {
        registry.indexOps("cohort").ensureIndex(new Index().on("patientId", Sort.Direction.ASC).named("idx_cohort_patient_id"));
        registry.indexOps("cohort").ensureIndex(new Index().on("dept", Sort.Direction.ASC).on("enrolledAt", Sort.Direction.DESC).named("idx_cohort_dept_enrolled"));
        registry.indexOps("cohort").ensureIndex(new Index().on("cohortSource", Sort.Direction.ASC).named("idx_cohort_source"));
        for (String collection : List.of("episode", "lab_series", "abx_record", "bundle", "outcome")) {
            registry.indexOps(collection).ensureIndex(new Index().on("patientId", Sort.Direction.ASC).named("idx_" + collection + "_patient"));
        }
        registry.indexOps("lab_series").ensureIndex(new Index().on("patientId", Sort.Direction.ASC).on("eventTime", Sort.Direction.ASC).named("idx_lab_patient_time"));
        registry.indexOps("abx_record").ensureIndex(new Index().on("patientId", Sort.Direction.ASC).on("startTime", Sort.Direction.ASC).named("idx_abx_patient_time"));
        // 轨迹先导结果缓存：按时间倒序取最新
        try {
            registry.indexOps("trajectory_pilot_run").ensureIndex(
                    new Index().on("createdAt", Sort.Direction.DESC).named("idx_traj_created"));
        } catch (Exception e) {
            log.warn("index trajectory_pilot_run: {}", e.getMessage());
        }
        log.info("Research query indexes verified");
    }

    private MongoClient createClient(String label, String host, int port,
                                    String username, String password, String authSource) {
        boolean noAuth = username == null || username.isBlank();
        if (noAuth && (password != null && !password.isBlank())) {
            throw new IllegalStateException("MongoDB " + label + " 未填写账号但配置了密码；请两者都填写或都留空。");
        }
        if (!noAuth && (isPlaceholder(username) || isPlaceholder(password) || isPlaceholder(authSource))) {
            throw new IllegalStateException("请在 application.yml 中填写 " + label + " 的 MongoDB 认证库、账号和密码。");
        }
        MongoClientSettings.Builder builder = MongoClientSettings.builder()
                .applyToClusterSettings(cluster -> cluster
                        .hosts(List.of(new ServerAddress(host, port)))
                        .mode(ClusterConnectionMode.SINGLE)
                        .serverSelectionTimeout(5, TimeUnit.SECONDS))
                ;
        if (!noAuth) {
            MongoCredential credential = MongoCredential.createCredential(
                    username, authSource, password.toCharArray());
            builder.credential(credential);
        }
        MongoClientSettings settings = builder.build();
        return MongoClients.create(settings);
    }

    private boolean isPlaceholder(String value) {
        return value == null || value.isBlank() || value.startsWith("请填写");
    }

    private void verify(MongoClient client, String database) {
        try {
            client.getDatabase(database).listCollectionNames().first();
            log.info("MongoDB access verified: database={}", database);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "MongoDB connection/access check failed for database " + database, e);
        }
    }
}
