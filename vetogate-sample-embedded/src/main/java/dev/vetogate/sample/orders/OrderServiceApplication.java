package dev.vetogate.sample.orders;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Sample host application: an existing order service that gets an MCP security gateway
 * by adding a single dependency ({@code vetogate-spring-boot-starter}).
 */
@SpringBootApplication
public class OrderServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
