package com.project.payment_service.config;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "app.liquibase.enabled", havingValue = "true", matchIfMissing = true)
public class MongoLiquibaseConfig {

    private static final String CHANGELOG = "db/changelog/db.changelog-master.yaml";

    @Bean
    public InitializingBean mongoLiquibase(@Value("${spring.mongodb.uri}") String mongoUri) {
        return () -> {
            ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor();
            Database database = DatabaseFactory.getInstance()
                    .openDatabase(mongoUri, null, null, null, resources);
            try (Liquibase liquibase = new Liquibase(CHANGELOG, resources, database)) {
                liquibase.update(new Contexts());
            }
        };
    }
}