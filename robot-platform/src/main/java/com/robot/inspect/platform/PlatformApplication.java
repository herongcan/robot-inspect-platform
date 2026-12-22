package com.robot.inspect.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import com.robot.inspect.user.rest.UserWebConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.web.ApiErrorWriter;
import com.robot.inspect.common.web.RequestTraceFilter;

@Import(UserWebConfiguration.class)
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class PlatformApplication {
    public static void main(String[] args) {
        SpringApplication.run(PlatformApplication.class, args);
    }

    @Bean
    RequestTraceFilter requestTraceFilter() {
        return new RequestTraceFilter();
    }

    @Bean
    ApiErrorWriter apiErrorWriter(ObjectMapper mapper) {
        return new ApiErrorWriter(mapper);
    }
}
