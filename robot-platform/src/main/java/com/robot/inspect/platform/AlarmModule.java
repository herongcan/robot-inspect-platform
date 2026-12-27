package com.robot.inspect.platform;

import com.robot.inspect.alarm.application.AlarmEngine;
import com.robot.inspect.alarm.application.AlarmEvaluationRepository;
import com.robot.inspect.alarm.application.AlarmHandling;
import com.robot.inspect.alarm.application.AlarmHandlingRepository;
import com.robot.inspect.alarm.application.AlarmManagementService;
import com.robot.inspect.alarm.application.AlarmRuleRepository;
import com.robot.inspect.alarm.mysql.MySqlAlarmConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import({MySqlAlarmConfiguration.class, com.robot.inspect.uplink.api.AlarmDelivery.class})
class AlarmModule {
    @Bean
    AlarmEngine alarmEngine(AlarmEvaluationRepository repository, ApplicationEventPublisher events) {
        return new AlarmEngine(repository, events);
    }

    @Bean
    AlarmHandling alarmHandling(AlarmHandlingRepository repository, ApplicationEventPublisher events) {
        return new AlarmHandling(repository, events);
    }

    @Bean
    AlarmManagementService alarmManagement(AlarmRuleRepository repository) {
        return new AlarmManagementService(repository);
    }
}
