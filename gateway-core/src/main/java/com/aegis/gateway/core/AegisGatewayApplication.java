package com.aegis.gateway.core;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.r2dbc.repository.config.EnableR2dbcRepositories;

@SpringBootApplication(scanBasePackages = "com.aegis.gateway")
@EnableR2dbcRepositories(basePackages = "com.aegis.gateway")
public class AegisGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(AegisGatewayApplication.class, args);
    }
}
