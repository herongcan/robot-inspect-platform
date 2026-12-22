package com.robot.inspect.platform;

import com.robot.inspect.common.security.JwtAccessTokens;
import com.robot.inspect.common.security.PasswordPolicy;
import com.robot.inspect.user.application.SecurityAudit;
import com.robot.inspect.user.application.UserAuthService;
import com.robot.inspect.user.application.UserRepository;
import com.robot.inspect.user.mysql.MySqlUserRepository;
import com.robot.inspect.user.mysql.UserMapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.util.HexFormat;

@Configuration(proxyBeanMethods = false)
@MapperScan(basePackageClasses = UserMapper.class, annotationClass = org.apache.ibatis.annotations.Mapper.class)
class UserModule {
    @Bean
    MySqlUserRepository users(UserMapper mapper) {
        return new MySqlUserRepository(mapper);
    }

    @Bean
    PasswordPolicy passwords() {
        return new PasswordPolicy();
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    JwtAccessTokens tokens(Environment env, UserRepository users, Clock clock) {
        String hex = env.getRequiredProperty("ROBOT_JWT_SECRET");
        if (!hex.matches("[a-fA-F0-9]{64}")) {
            throw new IllegalStateException("ROBOT_JWT_SECRET must encode 32 random bytes as hex");
        }
        return new JwtAccessTokens(HexFormat.of().parseHex(hex), "robot-platform", "robot-api", clock, users);
    }

    @Bean
    UserAuthService authService(UserRepository users, SecurityAudit audit, PasswordPolicy passwords,
                                JwtAccessTokens tokens, PlatformTransactionManager transactions, Clock clock) {
        return new UserAuthService(users, audit, passwords, tokens, transactions, clock);
    }

    @Bean
    ApplicationRunner bootstrapAdmin(UserAuthService auth, Environment env) {
        return args -> auth.initializeAdmin(env.getProperty("ROBOT_ADMIN_USERNAME"),
                                            env.getProperty("ROBOT_ADMIN_PASSWORD"));
    }
}
