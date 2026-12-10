package com.resolveflow;

import com.resolveflow.config.ResolveFlowProperties;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/** ResolveFlow Java 业务控制面应用入口。 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(ResolveFlowProperties.class)
@MapperScan("com.resolveflow.mapper")
public class ResolveFlowApplication {

    public static void main(String[] args) {
        SpringApplication.run(ResolveFlowApplication.class, args);
    }
}
