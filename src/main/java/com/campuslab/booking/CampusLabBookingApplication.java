package com.campuslab.booking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 校园实验室设备预约系统启动入口。 */
@SpringBootApplication
@EnableScheduling
public class CampusLabBookingApplication {

    public static void main(String[] args) {
        SpringApplication.run(CampusLabBookingApplication.class, args);
    }
}
