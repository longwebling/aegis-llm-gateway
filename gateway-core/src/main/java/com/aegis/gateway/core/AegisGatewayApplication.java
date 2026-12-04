package com.aegis.gateway.core;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.aegis.gateway")
public class AegisGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(AegisGatewayApplication.class, args);
    }
}
