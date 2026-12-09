package dev.runtimelab.api.config;

import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.boot.jackson.autoconfigure.JsonFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import tools.jackson.core.StreamReadFeature;

@Configuration(proxyBeanMethods = false)
class LocalRequestPolicy implements WebMvcConfigurer {
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "::1");
    private static final Set<String> TRUSTED_FETCH_SITES = Set.of("same-origin", "none");

    @Bean
    JsonFactoryBuilderCustomizer rejectDuplicateJsonKeys() {
        return builder -> builder.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (request.getMethod().equals("POST")) {
                    validateMutationOrigin(request);
                }
                return true;
            }
        }).addPathPatterns("/api/v1/**");
    }

    private static void validateMutationOrigin(HttpServletRequest request) {
        String host = request.getServerName();
        if (!LOCAL_HOSTS.contains(host)) {
            throw forbiddenOrigin();
        }
        String scheme = request.getScheme();
        int port = request.getServerPort();
        boolean defaultPort = scheme.equals("https") ? port == 443 : port == 80;
        String authority = host.equals("::1") ? "[::1]" : host;
        String sameOrigin = scheme + "://" + authority + (defaultPort ? "" : ":" + port);
        var origins = request.getHeaders("Origin");
        if (origins.hasMoreElements() && (!sameOrigin.equals(origins.nextElement()) || origins.hasMoreElements())) {
            throw forbiddenOrigin();
        }
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if (fetchSite != null && !TRUSTED_FETCH_SITES.contains(fetchSite)) {
            throw forbiddenOrigin();
        }
    }

    private static ResponseStatusException forbiddenOrigin() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Mutations require a trusted local origin.");
    }
}
