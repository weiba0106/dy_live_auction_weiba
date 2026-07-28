package com.dy.liveauction.api.auth;

import com.dy.liveauction.common.enums.UserRole;
import com.dy.liveauction.service.auth.JwtUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

@Component
@RequiredArgsConstructor
public class JwtAuthFilter implements Filter {

    private static final String[] WHITELIST = {
            "/api/auth/login",
            "/api/auth/register",
            "/api/rooms",
            "/api/room/",
            "/api/health",
            "/ws"
    };

    private static final String[] GET_ONLY_WHITELIST = {
            "/api/auction/"
    };

    private final JwtUtils jwtUtils;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse res = (HttpServletResponse) response;
        String path = req.getRequestURI();

        if (matches(path, WHITELIST)) {
            chain.doFilter(request, response);
            return;
        }

        if ("GET".equalsIgnoreCase(req.getMethod()) && matches(path, GET_ONLY_WHITELIST)) {
            String optionalToken = extractToken(req);
            if (optionalToken == null) {
                chain.doFilter(request, response);
            } else if (authenticate(req, res, optionalToken)) {
                chain.doFilter(request, response);
            }
            return;
        }

        if (path.contains("swagger") || path.contains("doc.html") || path.contains("v3/api-docs")) {
            chain.doFilter(request, response);
            return;
        }

        String token = extractToken(req);
        if (token == null) {
            writeError(res, 401, "not authenticated");
            return;
        }
        if (!authenticate(req, res, token)) {
            return;
        }
        if (path.startsWith("/api/admin/")
                && !Integer.valueOf(UserRole.MERCHANT.getCode()).equals(req.getAttribute("role"))) {
            writeError(res, 403, "forbidden");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean authenticate(
            HttpServletRequest request, HttpServletResponse response, String token)
            throws IOException {
        if (!jwtUtils.validateToken(token)) {
            writeError(response, 401, "token invalid");
            return false;
        }
        try {
            var claims = jwtUtils.parseToken(token);
            request.setAttribute("userId", Long.valueOf(claims.getSubject()));
            request.setAttribute("role", claims.get("role", Integer.class));
            return true;
        } catch (Exception e) {
            writeError(response, 401, "token invalid");
            return false;
        }
    }

    private boolean matches(String path, String[] prefixes) {
        for (String prefix : prefixes) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private void writeError(HttpServletResponse response, int status, String message)
            throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        response.setStatus(status);
        response.getWriter().write("{\"code\":" + status + ",\"message\":\"" + message + "\"}");
    }

    private String extractToken(HttpServletRequest request) {
        String bearer = request.getHeader("Authorization");
        if (StringUtils.hasText(bearer) && bearer.startsWith("Bearer ")) {
            return bearer.substring(7);
        }
        return null;
    }
}
