package com.campuslab.booking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 预约跟练项目的启动入口。后续的 Controller、Service 和 Mapper 会逐步放到子包中。
 */
@SpringBootApplication
@EnableScheduling
//告诉SpringBoot从这里配置应用
public class BookingPracticeApplication {

    public static void main(String[] args) {
        // 把启动类和命令行参数交给 Spring Boot，由它初始化应用并启动内嵌的 Tomcat。
        SpringApplication.run(BookingPracticeApplication.class, args);
    }
}
