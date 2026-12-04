package net.rdlultra.identity.internal;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;

/**
 * Session-cookie authentication for the web app (BFF style, no tokens in JavaScript).
 * Deny-by-default: everything requires authentication except the explicit public surface;
 * fine-grained authorization is enforced with {@code @PreAuthorize(hasPermission…)}.
 */
@Configuration
class SecurityConfig {

    /**
     * Prometheus scrape access: static bearer token from {@code app.ops.metrics-token} (METRICS_TOKEN), compared in
     * constant time. Without a configured token the endpoint is closed. Session users never reach it.
     */
    static org.springframework.security.authorization.AuthorizationManager<
            org.springframework.security.web.access.intercept.RequestAuthorizationContext> metricsToken(String token) {
        return (auth, ctx) -> {
            String header = ctx.getRequest().getHeader("Authorization");
            boolean ok = token != null && !token.isBlank() && header != null && header.startsWith("Bearer ")
                    && java.security.MessageDigest.isEqual(header.substring(7).strip().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    token.strip().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return new org.springframework.security.authorization.AuthorizationDecision(ok);
        };
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, UserAccountRepository users,
                                    @org.springframework.beans.factory.annotation.Value("${app.ops.metrics-token:}") String metricsToken)
            throws Exception {
        http
                .addFilterAfter(new SessionValidityFilter(users),
                        org.springframework.security.web.context.SecurityContextHolderFilter.class)
                .csrf(csrf -> csrf.spa())
                .sessionManagement(s -> s
                        .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                        .sessionFixation(f -> f.changeSessionId()))
                .securityContext(c -> c.securityContextRepository(securityContextRepository()))
                .requestCache(c -> c.disable()) // API only: no saved requests in the session
                .formLogin(f -> f.disable())
                .httpBasic(b -> b.disable())
                .logout(l -> l.disable())
                .headers(h -> h
                        .contentTypeOptions(c -> {
                        })
                        .frameOptions(f -> f.deny())
                        .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/v1/auth/login", "/api/v1/auth/mfa/verify", "/api/v1/auth/csrf",
                                "/api/v1/auth/password/forgot", "/api/v1/auth/password/reset",
                                "/api/v1/auth/invitation/accept", "/api/v1/auth/me").permitAll()
                        .requestMatchers("/api/v1/setup/**", "/api/v1/public/**").permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/actuator/prometheus").access(metricsToken(metricsToken))
                        .requestMatchers("/api/openapi/**", "/api/docs/**", "/swagger-ui/**").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(res, 401, "unauthenticated"))
                        .accessDeniedHandler((req, res, ex) -> writeProblem(res, 403, "forbidden")));
        return http.build();
    }

    /** Disables Boot's generated in-memory user (authentication is handled by AuthController only). */
    @Bean
    org.springframework.security.core.userdetails.UserDetailsService noUserDetailsService() {
        return username -> {
            throw new org.springframework.security.core.userdetails.UsernameNotFoundException(username);
        };
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    /** Session cookie: HttpOnly, SameSite=Lax, Secure in production; never readable by JavaScript. */
    @Bean
    org.springframework.session.web.http.CookieSerializer cookieSerializer(
            @org.springframework.beans.factory.annotation.Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
        var s = new org.springframework.session.web.http.DefaultCookieSerializer();
        s.setCookieName("ULTRA_SESSION");
        s.setCookiePath("/");
        s.setUseHttpOnlyCookie(true);
        s.setSameSite("Lax");
        s.setUseSecureCookie(secure);
        return s;
    }

    /**
     * Security review (unverified item "Valkey session serialization"): sessions are stored as JSON with Spring
     * Security's Jackson modules and an allow-list type validator instead of JDK serialization, so a write to Valkey
     * can never become a Java deserialization gadget. Only our principal type is added to the allow-list.
     */
    @Bean("springSessionDefaultRedisSerializer")
    org.springframework.data.redis.serializer.RedisSerializer<Object> springSessionDefaultRedisSerializer() {
        var ptv = tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator.builder()
                .allowIfSubType(net.rdlultra.shared.security.UltraPrincipal.class);
        tools.jackson.databind.json.JsonMapper mapper = tools.jackson.databind.json.JsonMapper.builder()
                .addModules(org.springframework.security.jackson.SecurityJacksonModules.getModules(
                        getClass().getClassLoader(), ptv))
                .build();
        return new org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer(mapper);
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    private static void writeProblem(HttpServletResponse res, int status, String code) throws java.io.IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getWriter().write("{\"status\":" + status + ",\"code\":\"" + code + "\",\"title\":\"" + code + "\"}");
    }
}
