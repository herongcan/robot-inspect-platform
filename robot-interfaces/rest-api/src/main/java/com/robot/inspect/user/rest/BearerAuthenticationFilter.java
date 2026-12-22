package com.robot.inspect.user.rest;

import com.robot.inspect.common.security.JwtAccessTokens;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.web.ApiErrorWriter;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.user.application.SecurityAudit.Reason;
import com.robot.inspect.user.application.UserAuthService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

final class BearerAuthenticationFilter extends OncePerRequestFilter {
    private static final String PREFIX = "Bearer ";
    private final JwtAccessTokens tokens;
    private final UserAuthService auth;
    private final ApiErrorWriter errors;
    private final RequestMatcher publicEndpoints;

    BearerAuthenticationFilter(JwtAccessTokens tokens, UserAuthService auth, ApiErrorWriter errors,
                               RequestMatcher publicEndpoints) {
        this.tokens = tokens;
        this.auth = auth;
        this.errors = errors;
        this.publicEndpoints = publicEndpoints;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return publicEndpoints.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
        String header = headers.hasMoreElements() ? headers.nextElement() : null;
        UserSecurity user;
        try {
            if (header == null || headers.hasMoreElements() || !header.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
                throw new SecurityException("Bearer token required");
            }
            user = tokens.verify(header.substring(PREFIX.length()));
        } catch (SecurityException denied) {
            auth.recordAccessFailure(null, Reason.UNAUTHENTICATED, RequestTraceFilter.currentId());
            errors.write(response, 401);
            return;
        } catch (IllegalStateException unavailable) {
            auth.recordAccessFailure(null, Reason.UNAVAILABLE, RequestTraceFilter.currentId());
            errors.write(response, 500);
            return;
        }
        var authorities = user.roles().stream().map(role -> new SimpleGrantedAuthority(role.name())).toList();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, authorities));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
