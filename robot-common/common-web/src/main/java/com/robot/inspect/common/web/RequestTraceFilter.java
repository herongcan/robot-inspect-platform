package com.robot.inspect.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.UUID;

public final class RequestTraceFilter extends OncePerRequestFilter implements Ordered {
    private static final String MDC_KEY = "traceId";
    private static final String REQUEST_KEY = RequestTraceFilter.class.getName() + ".traceId";

    public static String currentId() {
        String value = MDC.get(MDC_KEY);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing request trace");
        }
        return value;
    }

    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE + 10; }
    @Override protected boolean shouldNotFilterAsyncDispatch() { return false; }
    @Override protected boolean shouldNotFilterErrorDispatch() { return false; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String previous = MDC.get(MDC_KEY);
        String id = (String) request.getAttribute(REQUEST_KEY);
        if (id == null) {
            id = UUID.randomUUID().toString();
            request.setAttribute(REQUEST_KEY, id);
        }
        MDC.put(MDC_KEY, id);
        try {
            response.setHeader("X-Trace-Id", id);
            chain.doFilter(request, response);
        } finally {
            if (previous == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, previous);
            }
        }
    }
}
