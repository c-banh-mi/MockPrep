package edu.sjsu.cmpe172.scheduler;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.testcontainers.containers.GenericContainer;

/**
 * Starts a throwaway Redis for integration tests, so the slot cache (honors) runs exactly as in
 * Docker Compose. Skipped under the "localdb" profile, which uses an in-memory cache instead.
 */
@TestConfiguration(proxyBeanMethods = false)
@Profile("!localdb")
public class RedisTestcontainersConfig {

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    }
}
