package com.yang.armops;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitAllStrategy;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {
    @Bean
    @ServiceConnection
    MariaDBContainer<?> mariadb() {
        return new MariaDBContainer<>(DockerImageName.parse("mariadb:11.4"));
    }

    /** Same image as docker compose (the official minio/minio images are gone). */
    @Bean
    GenericContainer<?> minio() {
        return new GenericContainer<>(DockerImageName.parse("bitnamilegacy/minio:2025.7.23"))
                .withEnv("MINIO_ROOT_USER", "armops-test")
                .withEnv("MINIO_ROOT_PASSWORD", "armops-test-secret")
                .withExposedPorts(9000)
                // The Bitnami entrypoint starts MinIO in the background for setup, stops it and
                // starts it again: the health check already passes during the first start, and
                // requests in the restart window get "connection reset". Wait for the final start.
                .waitingFor(new WaitAllStrategy()
                        .withStrategy(Wait.forLogMessage(".*API: http.*\\n", 1))
                        .withStrategy(Wait.forHttp("/minio/health/live").forPort(9000)));
    }

    @Bean
    DynamicPropertyRegistrar minioProperties(GenericContainer<?> minio) {
        return registry -> {
            registry.add("app.storage.endpoint", () -> "http://" + minio.getHost() + ":" + minio.getMappedPort(9000));
            registry.add("app.storage.access-key", () -> "armops-test");
            registry.add("app.storage.secret-key", () -> "armops-test-secret");
        };
    }
}
