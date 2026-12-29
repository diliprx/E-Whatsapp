package com.freshmart;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class FreshmartApplication {
    public static void main(String[] args) {
        // All instants are UTC internally; the business day (Asia/Kolkata) is applied at the reporting edge.
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        SpringApplication.run(FreshmartApplication.class, args);
    }
}
