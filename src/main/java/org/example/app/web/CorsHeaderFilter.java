package org.example.app.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * CORS for the React app (another port in development). It runs before the login filter so that also the 401/403 answers
 * carry the headers, and it allows cookies (credentials) only for the listed origins.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class CorsHeaderFilter extends OncePerRequestFilter {
    private final List<String> origins;

    public CorsHeaderFilter(@Value("${econsent.cors.allowed-origins:http://localhost:5173}") String origins) {
        this.origins = Arrays.stream(origins.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String origin = req.getHeader("Origin");
        if (origin != null) {
            res.addHeader("Vary", "Origin");
            if (origins.contains(origin)) {
                res.setHeader("Access-Control-Allow-Origin", origin);
                res.setHeader("Access-Control-Allow-Credentials", "true");
                res.setHeader("Access-Control-Expose-Headers", "Content-Disposition");
                if ("OPTIONS".equalsIgnoreCase(req.getMethod()) && req.getHeader("Access-Control-Request-Method") != null) {
                    res.setHeader("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
                    res.setHeader("Access-Control-Allow-Headers", "Content-Type, X-CSRF-Token, Authorization");
                    res.setHeader("Access-Control-Max-Age", "1800");
                    res.setStatus(HttpServletResponse.SC_NO_CONTENT);
                    return;
                }
            } else if ("OPTIONS".equalsIgnoreCase(req.getMethod())) {
                res.setStatus(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
        }
        chain.doFilter(req, res);
    }
}
