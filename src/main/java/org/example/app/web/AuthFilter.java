package org.example.app.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.example.app.auth.CurrentUser;
import org.example.app.auth.RequestGate;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Thin glue: asks the {@link RequestGate}, answers 401/403 itself, otherwise lets the request through and writes the audit line. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthFilter extends OncePerRequestFilter {
    private final RequestGate gate;

    public AuthFilter(RequestGate gate) { this.gate = gate; }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        return "OPTIONS".equalsIgnoreCase(req.getMethod());     // preflight is answered by CorsHeaderFilter
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        String ip = req.getRemoteAddr();
        RequestGate.Result r = gate.check(req.getMethod(), path, cookie(req), req.getHeader(RequestGate.CSRF_HEADER), bearer(req), ip);
        if (!r.allowed()) {
            res.setStatus(r.status());
            res.setContentType("application/problem+json");
            res.setCharacterEncoding("UTF-8");
            String body = "{\"status\":" + r.status() + ",\"title\":\"" + r.code() + "\",\"detail\":\"" + escape(r.message()) + "\",\"code\":\"" + r.code() + "\"}";
            res.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            return;
        }
        CurrentUser.set(r.principal());
        req.setAttribute("econsent.principal", r.principal());
        int status = 500;
        try {
            chain.doFilter(req, res);
            status = res.getStatus();
        } finally {
            CurrentUser.clear();
            gate.completed(r, req.getMethod(), path, status, ip);
        }
    }

    static String bearer(HttpServletRequest req) {
        String h = req.getHeader("Authorization");
        return h != null && h.regionMatches(true, 0, "Bearer ", 0, 7) ? h.substring(7).trim() : null;
    }

    static String cookie(HttpServletRequest req) {
        Cookie[] cs = req.getCookies();
        if (cs == null) return null;
        for (Cookie c : cs) if (RequestGate.COOKIE.equals(c.getName())) return c.getValue();
        return null;
    }

    private static String escape(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\""); }
}
