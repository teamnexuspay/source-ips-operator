package com.nexuspay.sourceips.endpoints;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects ambiguous mode selection before a request can reach a controller or downstream client.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class RequestModeFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if ("true".equalsIgnoreCase(req.getHeader("X-Test-Mode"))
                && "true".equalsIgnoreCase(req.getHeader("X-Demo-Mode"))) {
            res.setStatus(400);
            res.setContentType("application/json");
            res.getWriter().write("{\"statusCode\":\"RJCT\",\"reasonCode\":\"TE005\",\"name\":\"AMBIGUOUS_MODE\","
                    + "\"description\":\"X-Test-Mode and X-Demo-Mode cannot both be true\"}");
            return;
        }
        chain.doFilter(req, res);
    }
}
