package com.dy.liveauction.service.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import java.security.Key;
import java.util.Date;

/**
 * JWT 工具 — HS256 令牌签发与解析
 *
 * 令牌结构：subject=用户ID，claim 携带 username 与 role（1=主播 2=普通用户）；
 * 有效期 7 天，密钥进程内随机生成（重启后旧令牌失效）
 */
@Component
public class JwtUtils {

    private final Key key = Keys.secretKeyFor(SignatureAlgorithm.HS256);
    private final long expiration = 7 * 24 * 60 * 60 * 1000L;

    /**
     * 签发令牌
     *
     * @param userId   用户ID（写入 subject）
     * @param username 用户名
     * @param role     角色（1=主播 2=用户）
     * @return JWT 字符串
     */
    public String generateToken(Long userId, String username, int role) {
        Date now = new Date();
        return Jwts.builder()
                .setSubject(String.valueOf(userId))
                .claim("username", username)
                .claim("role", role)
                .setIssuedAt(now)
                .setExpiration(new Date(now.getTime() + expiration))
                .signWith(key)
                .compact();
    }

    /**
     * 解析令牌，签名/过期非法时抛 JwtException
     *
     * @param token JWT 字符串
     * @return 声明载荷
     */
    public Claims parseToken(String token) {
        return Jwts.parserBuilder()
                .setSigningKey(key)
                .build()
                .parseClaimsJws(token)
                .getBody();
    }

    /**
     * 校验令牌合法性（不抛异常版本）
     *
     * @param token JWT 字符串
     * @return true=合法
     */
    public boolean validateToken(String token) {
        try {
            parseToken(token);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 从令牌提取用户ID（subject）
     *
     * @param token JWT 字符串
     * @return 用户ID
     */
    public Long getUserId(String token) {
        return Long.valueOf(parseToken(token).getSubject());
    }
}
