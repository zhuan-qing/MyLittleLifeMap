package com.hc.lifemap.place.controller;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.place.service.AuthService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录入口：{@code POST /api/login}。
 *
 * <p>单用户产品只有密码、没有账号：请求体就一个 {@code password}，
 * 成功返回 {@code {token, expiresIn}}，失败走统一错误码（10401 密码不对 / 50000 服务端没配好）。</p>
 *
 * <p>网关侧把这条路径放在白名单里（P3-T04），否则没凭证的人连登录接口都进不来。</p>
 */
@RestController
public class LoginController {

    private final AuthService authService;

    public LoginController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/api/login")
    public ApiResponse<AuthService.LoginToken> login(@RequestBody(required = false) LoginRequest request) {
        // 空 body 也要走到 10400 的业务码上，而不是让 Spring 抛 400 之外的东西
        return ApiResponse.ok(authService.login(request == null ? null : request.password()));
    }

    /** 请求体：只认 password 一个字段，多余字段一律忽略。 */
    public record LoginRequest(String password) {
    }
}
