package com.robot.inspect.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import com.robot.inspect.user.rest.UserWebConfiguration;
import com.robot.inspect.websocket.api.LiveConfiguration;
import com.robot.inspect.alarm.rest.AlarmWebConfiguration;
import com.robot.inspect.redis.device.RedisDeviceConfiguration;
import com.robot.inspect.patrol.rest.PatrolWebConfiguration;
import com.robot.inspect.command.rest.CommandWebConfiguration;
import com.robot.inspect.redis.dispatch.RedisDispatchConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.web.ApiErrorWriter;
import com.robot.inspect.common.web.RequestTraceFilter;

@Import({UserWebConfiguration.class, AlarmWebConfiguration.class, LiveConfiguration.class, RedisDeviceConfiguration.class, PatrolWebConfiguration.class, CommandWebConfiguration.class, RedisDispatchConfiguration.class, CommandModule.class})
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
