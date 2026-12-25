package com.saasplatform.common.config;


import com.saasplatform.common.filter.ApiKeyAuthenticationFilter;
import com.saasplatform.common.filter.CorrelationIdFilter;
import com.saasplatform.common.filter.JwtAuthenticationFilter;
import com.saasplatform.common.filter.UsageTrackingFilter;
import com.saasplatform.ratelimit.filter.RateLimitFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final RateLimitFilter rateLimitFilter;
    private final ApiKeyAuthenticationFilter apiKeyFilter;
    private final UsageTrackingFilter usageTrackingFilter;
    private final CorrelationIdFilter correlationIdFilter;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http)
            throws Exception {

        http
                .csrf(csrf -> csrf.disable())
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )

                .headers(headers -> headers

                        .frameOptions(frame ->
                                frame.deny()
                        )

                        .contentTypeOptions(Customizer.withDefaults())

                        .httpStrictTransportSecurity(hsts -> hsts
                                .includeSubDomains(true)
                                .maxAgeInSeconds(31536000)
                        )
                )

                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/v1/auth/**",
                                "/api/v1/tenants",
                                "/swagger-ui/**",
                                "/v3/api-docs/**",
                                "/actuator/health"
                        ).permitAll()
                        .requestMatchers("/actuator/**").hasRole("SUPER_ADMIN")
                        .anyRequest().authenticated()
                )


                // Custom filter order. Each filter is anchored to the previous one so the order
                // is explicit. Rate limiting and usage tracking need the tenant, so they must
                // run AFTER the authentication filters that populate TenantContext.
                // Intended order: correlation -> api key -> jwt -> rate limit -> usage
                .addFilterBefore(apiKeyFilter,
                        UsernamePasswordAuthenticationFilter.class)

                .addFilterBefore(correlationIdFilter, ApiKeyAuthenticationFilter.class)

                .addFilterAfter(jwtAuthenticationFilter, ApiKeyAuthenticationFilter.class)

                .addFilterAfter(rateLimitFilter, JwtAuthenticationFilter.class)

                .addFilterAfter(usageTrackingFilter, RateLimitFilter.class);

        return http.build();
    }

    @Bean
    public UserDetailsService userDetailsService() {
        // Return empty — we use JWT + API keys, not UserDetailsService
        return username -> {
            throw new UsernameNotFoundException("Use JWT authentication");
        };
    }

    @Bean
    public BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }
}