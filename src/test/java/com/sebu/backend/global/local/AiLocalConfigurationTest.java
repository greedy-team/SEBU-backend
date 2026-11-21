package com.sebu.backend.global.local;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiLocalConfigurationTest {
    private MockEnvironment localEnvironment() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("ai-local");
        environment.setProperty("spring.datasource.url", AiLocalConfiguration.LOCAL_JDBC_URL);
        return environment;
    }

    @Test
    void permitsDedicatedLocalDatabase() {
        AiLocalConfiguration.aiLocalDestinationGuard(localEnvironment())
                .postProcessBeanFactory(new DefaultListableBeanFactory());
    }

    @Test
    void rejectsRemoteDatasourceBeforeBeansInitialize() {
        var environment = localEnvironment().withProperty("spring.datasource.url", "jdbc:mysql://example.org/sebu");
        assertThatThrownBy(() -> AiLocalConfiguration.aiLocalDestinationGuard(environment)
                .postProcessBeanFactory(new DefaultListableBeanFactory())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsSeparateRemoteFlywayConnection() {
        var environment = localEnvironment().withProperty("spring.flyway.url", "jdbc:mysql://example.org/sebu");
        assertThatThrownBy(() -> AiLocalConfiguration.aiLocalDestinationGuard(environment)
                .postProcessBeanFactory(new DefaultListableBeanFactory())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsMixedDeploymentProfile() {
        var environment = localEnvironment();
        environment.setActiveProfiles("ai-local", "prod");
        assertThatThrownBy(() -> AiLocalConfiguration.aiLocalDestinationGuard(environment)
                .postProcessBeanFactory(new DefaultListableBeanFactory())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void flywayAndJdbcUseTheSameFixedPoolDespiteInheritedHikariSettings() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class))
                .withUserConfiguration(AiLocalConfiguration.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("ai-local"))
                .withPropertyValues("V2_DB_PASSWORD=local-test", "spring.datasource.hikari.jdbc-url=jdbc:h2:mem:unused",
                        "spring.datasource.hikari.username=inherited")
                .withBean(FlywayMigrationStrategy.class, () -> flyway -> {})
                .run(context -> {
                    assertThat(context).hasSingleBean(HikariDataSource.class);
                    var pool = context.getBean(HikariDataSource.class);
                    assertThat(pool.getJdbcUrl()).isEqualTo(AiLocalConfiguration.LOCAL_JDBC_URL);
                    assertThat(pool.getUsername()).isEqualTo("sebu_ai_local");
                    assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isSameAs(pool);
                });
    }

    @Test
    void blocksSchoolAuthenticationAndRecoveryBeforeChain() throws Exception {
        var filter = new AiLocalConfiguration().aiLocalAuthenticationBlocker().getFilter();
        for (String path : new String[]{"/api/v1/auth/sejong/login", "/api/v1/auth/recovery"}) {
            var request = new MockHttpServletRequest("POST", path);
            request.setServletPath(path);
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getContentAsString()).contains("LOCAL_AUTH_DISABLED");
            assertThat(chain.getRequest()).isNull();
        }
    }

    @Test
    void permitsPublicLaboratoryRequests() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/laboratories");
        request.setServletPath("/api/v1/laboratories");
        var chain = new MockFilterChain();
        new AiLocalConfiguration().aiLocalAuthenticationBlocker().getFilter()
                .doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isSameAs(request);
    }
}
