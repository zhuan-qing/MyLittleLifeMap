package com.hc.lifemap.place.service;

import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.place.config.JwtProperties;
import com.hc.lifemap.place.exception.BizException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * 登录：校验密码（BCrypt）并签发 JWT（HS256）。
 *
 * <p>密码哈希存在 place_db 的 {@code app_setting}，所以登录实现在 place 侧，网关只验签。</p>
 *
 * <p>单用户产品没有账号表：不给用户名，密码对了就是"我自己"，{@code sub} 固定 {@code owner}。
 * 多一个用户名字段只会多一处写错、多一个可被枚举的入口。</p>
 *
 * <p>初始密码只在"库里还没有 password_hash"时读 {@code LIFEMAP_INIT_PASSWORD} 落库，
 * 之后改密码只要删掉那一行再重启（或直接写一条新的 BCrypt 串），不需要改代码、更不需要明文进库。</p>
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private static final String SUBJECT = "owner";
    private static final String KEY_PASSWORD_HASH = "password_hash";

    /** HS256 的硬性要求是 256 位密钥，短一位 jjwt 就抛 WeakKeyException。 */
    private static final int MIN_SECRET_BYTES = 32;

    private final JdbcTemplate jdbc;
    private final JwtProperties jwtProperties;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final String initPassword;

    public AuthService(JdbcTemplate jdbc, JwtProperties jwtProperties,
                       @Value("${LIFEMAP_INIT_PASSWORD:}") String initPassword) {
        this.jdbc = jdbc;
        this.jwtProperties = jwtProperties;
        this.initPassword = initPassword;
    }

    /** 启动自检 + 首次落库。缺配置只告警不拦启动，与 AmapProperties 的处理保持一致。 */
    @PostConstruct
    void initPassword() {
        if (jwtProperties.secretLengthInBytes() < MIN_SECRET_BYTES) {
            log.error("lifemap.jwt.secret 为空或短于 {} 字节（HS256 硬要求）：登录会返回 50000。"
                    + "在 .env 里补 LIFEMAP_JWT_SECRET=$(openssl rand -base64 48)", MIN_SECRET_BYTES);
        }
        if (loadPasswordHash() != null) {
            log.info("登录密码已初始化，跳过");
            return;
        }
        if (!StringUtils.hasText(initPassword)) {
            log.warn("app_setting 里没有 password_hash，也没给 LIFEMAP_INIT_PASSWORD：现在任何密码都登不进来");
            return;
        }
        if (initPassword.length() < 8) {
            log.warn("LIFEMAP_INIT_PASSWORD 短于 8 位，自用也别太随便");
        }
        // on conflict do nothing：两个实例同时启动时只有一个能写进去，不会互相覆盖
        jdbc.update("insert into app_setting(key, value) values (?, ?) on conflict (key) do nothing",
                KEY_PASSWORD_HASH, encoder.encode(initPassword));
        log.info("已按 LIFEMAP_INIT_PASSWORD 写入登录密码（库里只留 BCrypt 串）");
    }

    /**
     * 校验密码并签发凭证。
     *
     * <p>错误口径：空密码 10400、密码不对 10401、服务端没配好 50000。
     * 密码错不记密码本身、也不做"账号不存在/密码错"的区分——只有一个人，分不出第二个人。</p>
     */
    public LoginToken login(String rawPassword) {
        if (!StringUtils.hasText(rawPassword)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "密码不能为空");
        }
        String hash = loadPasswordHash();
        if (hash == null) {
            log.error("未初始化登录密码：app_setting 缺 password_hash，且启动时没有 LIFEMAP_INIT_PASSWORD");
            throw new BizException(ErrorCode.INTERNAL_ERROR, "服务端未初始化登录密码");
        }
        if (!encoder.matches(rawPassword, hash)) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "密码不正确");
        }
        return issueToken();
    }

    private LoginToken issueToken() {
        // 先验密码再取密钥：密钥没配是服务端的问题，别让它在校验密码之前就暴露出来
        SecretKey key = signingKey();
        Instant now = Instant.now();
        String token = Jwts.builder()
                .subject(SUBJECT)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(jwtProperties.ttl())))
                // 显式写 HS256：不写的话 jjwt 按密钥长度自己挑，32/48/64 字节分别得到
                // HS256/HS384/HS512——换个密钥算法就变了，网关那边只能跟着猜
                .signWith(key, Jwts.SIG.HS256)
                .compact();
        return new LoginToken(token, jwtProperties.ttl().toSeconds());
    }

    private SecretKey signingKey() {
        if (jwtProperties.secretLengthInBytes() < MIN_SECRET_BYTES) {
            throw new BizException(ErrorCode.INTERNAL_ERROR,
                    "服务端未配置 JWT 签名密钥（LIFEMAP_JWT_SECRET 至少 32 字节）");
        }
        return Keys.hmacShaKeyFor(jwtProperties.secret().getBytes(StandardCharsets.UTF_8));
    }

    private String loadPasswordHash() {
        List<String> values = jdbc.queryForList(
                "select value from app_setting where key = ?", String.class, KEY_PASSWORD_HASH);
        return values.isEmpty() ? null : values.get(0);
    }

    /** 给前端的两个字段：token 直接塞 {@code Authorization}，expiresIn 用来提前一天提醒续期。 */
    public record LoginToken(String token, long expiresIn) {
    }
}
