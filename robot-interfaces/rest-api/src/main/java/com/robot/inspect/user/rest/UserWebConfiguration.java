package com.robot.inspect.user.rest;

import com.robot.inspect.common.security.JwtAccessTokens;
import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.web.ApiErrorWriter;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.user.application.SecurityAudit.Reason;
import com.robot.inspect.user.application.UserAuthService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@Import({AuthController.class, UserManagementController.class})
public class UserWebConfiguration {
    @Bean
    SecurityFilterChain userSecurityFilterChain(HttpSecurity http, JwtAccessTokens tokens,
                                                UserAuthService auth, ApiErrorWriter errors) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
        var publicEndpoints = new OrRequestMatcher(paths.matcher(HttpMethod.POST, "/api/v1/auth/login"),
                paths.matcher(HttpMethod.GET, "/actuator/health"));
        return http.csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new BearerAuthenticationFilter(tokens, auth, errors, publicEndpoints),
                        AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(publicEndpoints).permitAll()
                        .requestMatchers(paths.matcher(HttpMethod.GET, "/api/v1/ws"))
                        .hasAnyAuthority(Role.ADMIN.name(), Role.OPERATOR.name(), Role.VIEWER.name())
                        .requestMatchers(paths.matcher(HttpMethod.GET, "/api/v1/users"),
                                paths.matcher(HttpMethod.POST, "/api/v1/users"),
                                paths.matcher(HttpMethod.PUT, "/api/v1/users/{id}"),
                                paths.matcher(HttpMethod.POST, "/api/v1/users/{id}/enable"),
                                paths.matcher(HttpMethod.POST, "/api/v1/users/{id}/disable"),
                                paths.matcher(HttpMethod.POST, "/api/v1/users/{id}/assign-role"))
                        .hasAuthority(Role.ADMIN.name())
                        .requestMatchers(paths.matcher(HttpMethod.POST, "/api/v1/alarms/{id}/acknowledge"),
                                paths.matcher(HttpMethod.POST, "/api/v1/alarms/{id}/start-processing"),
                                paths.matcher(HttpMethod.POST, "/api/v1/alarms/{id}/resolve"),
                                paths.matcher(HttpMethod.POST, "/api/v1/alarms/{id}/close"))
                        .hasAnyAuthority(Role.ADMIN.name(), Role.OPERATOR.name())
                        .requestMatchers(paths.matcher(HttpMethod.GET, "/api/v1/alarm-rules"),
                                paths.matcher(HttpMethod.GET, "/api/v1/alarms"),
                                paths.matcher(HttpMethod.GET, "/api/v1/alarms/{id}"))
                        .hasAnyAuthority(Role.ADMIN.name(), Role.OPERATOR.name(), Role.VIEWER.name())
                        .requestMatchers(paths.matcher(HttpMethod.POST, "/api/v1/alarm-rules"),
                                paths.matcher(HttpMethod.PUT, "/api/v1/alarm-rules/{id}"))
                        .hasAuthority(Role.ADMIN.name())
                        .requestMatchers(paths.matcher(HttpMethod.GET, "/api/v1/maps"),
                                paths.matcher(HttpMethod.GET, "/api/v1/maps/**"),
                                paths.matcher(HttpMethod.GET, "/api/v1/points"),
                                paths.matcher(HttpMethod.GET, "/api/v1/points/**"),
                                paths.matcher(HttpMethod.GET, "/api/v1/routes"),
                                paths.matcher(HttpMethod.GET, "/api/v1/routes/**"),
                                paths.matcher(HttpMethod.GET, "/api/v1/plans"),
                                paths.matcher(HttpMethod.GET, "/api/v1/plans/**"),
                                paths.matcher(HttpMethod.GET, "/api/v1/patrol-records"),
                                paths.matcher(HttpMethod.GET, "/api/v1/patrol-records/{recordId}"),
                                paths.matcher(HttpMethod.GET, "/api/v1/tasks"),
                                paths.matcher(HttpMethod.GET, "/api/v1/tasks/**"),
                                paths.matcher(HttpMethod.GET, "/api/v1/commands"),
                                paths.matcher(HttpMethod.GET, "/api/v1/commands/{id}"))
                        .hasAnyAuthority(Role.ADMIN.name(), Role.OPERATOR.name(), Role.VIEWER.name())
                        .requestMatchers(paths.matcher(HttpMethod.POST, "/api/v1/plans/{id}/trigger"),
                                paths.matcher(HttpMethod.POST, "/api/v1/devices/{deviceId}/commands"),
                                paths.matcher(HttpMethod.POST, "/api/v1/tasks"),
                                paths.matcher(HttpMethod.POST, "/api/v1/tasks/{id}/dispatch"),
                                paths.matcher(HttpMethod.POST, "/api/v1/tasks/{id}/pause"),
                                paths.matcher(HttpMethod.POST, "/api/v1/tasks/{id}/resume"),
                                paths.matcher(HttpMethod.POST, "/api/v1/tasks/{id}/cancel"))
                        .hasAnyAuthority(Role.ADMIN.name(), Role.OPERATOR.name())
                        .requestMatchers(paths.matcher("/api/v1/plans"), paths.matcher("/api/v1/plans/**"),
                                paths.matcher("/api/v1/maps"), paths.matcher("/api/v1/maps/**"),
                                paths.matcher("/api/v1/points"), paths.matcher("/api/v1/points/**"),
                                paths.matcher("/api/v1/routes"), paths.matcher("/api/v1/routes/**"))
                        .hasAuthority(Role.ADMIN.name())
                        .requestMatchers(paths.matcher(HttpMethod.GET, "/api/v1/auth/me"),
                                paths.matcher(HttpMethod.GET, "/api/v1/devices"),
                                paths.matcher(HttpMethod.GET, "/api/v1/devices/{deviceId}"),
                                paths.matcher(HttpMethod.GET, "/api/v1/devices/{deviceId}/status"),
                                paths.matcher(HttpMethod.GET, "/api/v1/devices/{deviceId}/telemetry"),
                                paths.matcher(HttpMethod.GET, "/api/v1/devices/{deviceId}/telemetry/latest"),
                                paths.matcher(HttpMethod.GET, "/api/v1/devices/{deviceId}/telemetry/history"))
                        .hasAnyAuthority(Role.ADMIN.name(), Role.OPERATOR.name(), Role.VIEWER.name())
                        .requestMatchers(paths.matcher(HttpMethod.GET, "/actuator/prometheus"),
                                paths.matcher(HttpMethod.POST, "/api/v1/devices"),
                                paths.matcher(HttpMethod.PUT, "/api/v1/devices/{deviceId}"),
                                paths.matcher(HttpMethod.POST, "/api/v1/devices/{deviceId}/enable"),
                                paths.matcher(HttpMethod.POST, "/api/v1/devices/{deviceId}/disable"),
                                paths.matcher(HttpMethod.POST, "/api/v1/devices/{deviceId}/credential/rotate"),
                                paths.matcher(HttpMethod.POST, "/api/v1/devices/{deviceId}/credential/revoke"))
                        .hasAuthority(Role.ADMIN.name())
                        .anyRequest().denyAll())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, denied) -> {
                            auth.recordAccessFailure(null, Reason.UNAUTHENTICATED, RequestTraceFilter.currentId());
                            errors.write(response, 401);
                        })
                        .accessDeniedHandler((request, response, denied) -> {
                            var identity = SecurityContextHolder.getContext().getAuthentication();
                            String actor = identity != null && identity.getPrincipal() instanceof UserSecurity user
                                    ? user.userId() : null;
                            auth.recordAccessFailure(actor, Reason.FORBIDDEN, RequestTraceFilter.currentId());
                            errors.write(response, 403);
                        }))
                .build();
    }
}
