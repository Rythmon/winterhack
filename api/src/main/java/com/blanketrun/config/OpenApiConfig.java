package com.blanketrun.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI blanketRunOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Blanket Run API")
                        .version("0.1.0")
                        .description("Donation, shelter demand, and atomic volunteer claim API"))
                .servers(List.of(new Server().url("/")));
    }
}
