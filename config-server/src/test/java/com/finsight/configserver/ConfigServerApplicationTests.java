package com.finsight.configserver;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// Without this, starting the test clones the configuration repository from GitHub
@SpringBootTest(properties = "spring.cloud.config.server.git.clone-on-start=false")
class ConfigServerApplicationTests {

    @Test
    void contextLoads() {
    }

}
