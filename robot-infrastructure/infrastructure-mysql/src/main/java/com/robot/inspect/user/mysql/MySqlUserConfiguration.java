package com.robot.inspect.user.mysql;

import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@MapperScan(basePackageClasses = UserMapper.class, annotationClass = Mapper.class)
public class MySqlUserConfiguration {
    @Bean
    MySqlUserRepository mySqlUserRepository(UserMapper mapper) {
        return new MySqlUserRepository(mapper);
    }
}
