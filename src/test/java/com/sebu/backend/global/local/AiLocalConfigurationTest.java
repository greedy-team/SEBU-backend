package com.sebu.backend.global.local;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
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
        environment.setProperty("spring.datasource.url", "jdbc:mysql://127.0.0.1:13306/sebu_ai_local?useSSL=false");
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
