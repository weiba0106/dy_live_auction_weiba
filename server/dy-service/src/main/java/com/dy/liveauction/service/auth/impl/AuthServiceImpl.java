package com.dy.liveauction.service.auth.impl;

import cn.hutool.crypto.SecureUtil;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.User;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auth.AuthService;
import com.dy.liveauction.service.auth.JwtUtils;
import com.dy.liveauction.service.auth.dto.LoginRequest;
import com.dy.liveauction.service.auth.dto.LoginResponse;
import com.dy.liveauction.service.auth.dto.RegisterRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 认证服务实现 — 登录/注册
 *
 * 安全设计：
 *   - 密码 SHA-256 哈希存储，不存明文
 *   - 登录/注册统一返回 JWT + 基本信息，前端存 localStorage 后续请求携带
 */
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserMapper userMapper;
    private final JwtUtils jwtUtils;

    /**
     * 登录
     *
     * 业务流程：
     *   1. 按用户名查用户，不存在抛用户不存在
     *   2. SHA-256 哈希比对密码，不匹配抛密码错误
     *   3. 签发 JWT 返回
     *
     * @param request 登录请求
     * @return 令牌与用户信息
     */
    @Override
    public LoginResponse login(LoginRequest request) {
        User user = userMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<User>()
                        .eq(User::getUsername, request.getUsername()));

        if (user == null) {
            throw new BizException(ErrorCode.USER_NOT_FOUND);
        }

        String hash = SecureUtil.sha256(request.getPassword());
        if (!hash.equals(user.getPasswordHash())) {
            throw new BizException(ErrorCode.PASSWORD_ERROR);
        }

        String token = jwtUtils.generateToken(user.getId(), user.getUsername(), user.getRole());
        return new LoginResponse(token, user.getId(), user.getNickname(), user.getRole());
    }

    /**
     * 注册（注册即登录，事务内完成）
     *
     * 业务流程：
     *   1. 用户名唯一性检查，重复抛 400
     *   2. 创建用户：密码哈希存储，昵称缺省用用户名，角色缺省普通用户
     *   3. 初始化默认余额 10 万（演示用）
     *   4. 签发 JWT 返回
     *
     * @param request 注册请求
     * @return 令牌与用户信息
     */
    @Override
    @Transactional
    public LoginResponse register(RegisterRequest request) {
        // 检查用户名是否已存在
        User exist = userMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<User>()
                        .eq(User::getUsername, request.getUsername()));
        if (exist != null) {
            throw new BizException(400, "用户名已被注册");
        }

        User user = new User();
        user.setUsername(request.getUsername());
        user.setPasswordHash(SecureUtil.sha256(request.getPassword()));
        user.setNickname(request.getNickname() != null ? request.getNickname() : request.getUsername());
        user.setAvatar("");
        user.setRole(request.getRole() != null ? request.getRole() : 2);
        user.setBalance(new java.math.BigDecimal("100000.00"));  // 默认余额 10万
        userMapper.insert(user);

        String token = jwtUtils.generateToken(user.getId(), user.getUsername(), user.getRole());
        return new LoginResponse(token, user.getId(), user.getNickname(), user.getRole());
    }
}
