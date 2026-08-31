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

/**
 * JWT 认证过滤器 — 不依赖 Spring Security 的轻量鉴权方案
 *
 * 处理流程：
 *   1. 白名单路径（登录/注册/直播间列表/健康检查/WS）直接放行
 *   2. GET 拍品详情类接口允许匿名浏览，带 token 则解析用户身份
 *   3. Swagger 文档路径放行
 *   4. 其余接口强制校验 JWT，解析出 userId/role 写入 request attribute
 *   5. /api/admin/** 额外要求主播角色（MERCHANT），否则 403
 */
@Component
@RequiredArgsConstructor
public class JwtAuthFilter implements Filter {

    /** 完全免登录的路径前缀白名单 */
    private static final String[] WHITELIST = {
            "/api/auth/login",
            "/api/auth/register",
            "/api/rooms",
            "/api/room/",
            "/api/health",
            "/ws"
    };

    /** 仅 GET 方法免登录的路径前缀（匿名浏览，携带 token 则解析身份） */
    private static final String[] GET_ONLY_WHITELIST = {
            "/api/auction/"
    };

    private final JwtUtils jwtUtils;

    /**
     * 过滤器主入口，按优先级依次判断：白名单 -> 匿名可读接口 -> 文档 -> 强制认证 + 角色鉴权
     *
     * @throws IOException      写错误响应时可能抛出
     * @throws ServletException 过滤器链异常
     */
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

    /**
     * 校验并解析 token：成功后将 userId、role 写入 request attribute，
     * 供 Controller 直接读取；失败则写 401 并返回 false
     *
     * @param request  当前请求
     * @param response 当前响应（鉴权失败时写错误体）
     * @param token    JWT 字符串
     * @return true=认证成功
     */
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

    /**
     * 判断路径是否命中任一前缀白名单
     *
     * @param path     请求 URI
     * @param prefixes 前缀列表
     * @return true=命中
     */
    private boolean matches(String path, String[] prefixes) {
        for (String prefix : prefixes) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 直接写出 JSON 格式的错误响应（过滤器阶段未经全局异常处理器）
     *
     * @param response 当前响应
     * @param status   HTTP 状态码
     * @param message  错误消息
     */
    private void writeError(HttpServletResponse response, int status, String message)
            throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        response.setStatus(status);
        response.getWriter().write("{\"code\":" + status + ",\"message\":\"" + message + "\"}");
    }

    /**
     * 从 Authorization 请求头提取 Bearer token
     *
     * @param request 当前请求
     * @return token 字符串，未携带返回 null
     */
    private String extractToken(HttpServletRequest request) {
        String bearer = request.getHeader("Authorization");
        if (StringUtils.hasText(bearer) && bearer.startsWith("Bearer ")) {
            return bearer.substring(7);
        }
        return null;
    }
}
