package edu.sjsu.cmpe172.scheduler;

import edu.sjsu.cmpe172.scheduler.repository.UserRepository;
import edu.sjsu.cmpe172.scheduler.security.UserPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Honors: Redis is only a cache. With nothing listening on the Redis port the app still starts,
 * lists slots from PostgreSQL, books (and evicts without failing), and /health stays UP with
 * "cache": DOWN. No Redis container here on purpose (PostgreSQL only).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
@TestPropertySource(properties = {
        "notification.enabled=false",
        "spring.cache.type=redis",
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=1"   // nothing listens here
})
class RedisDownIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private UserRepository users;

    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void resetDatabase() {   // same reset as IntegrationTestBase (matters under the localdb profile)
        jdbc.sql("""
                TRUNCATE appointments, availability_slots, services, providers, users, spring_ai_chat_memory
                RESTART IDENTITY CASCADE
                """).update();
        new ResourceDatabasePopulator(new ClassPathResource("seed.sql")).execute(dataSource);
    }

    @Test
    void appWorksWithoutRedis() throws Exception {
        mvc.perform(get("/api/slots"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(9));

        long slotId = jdbc.sql("SELECT id FROM availability_slots WHERE status = 'OPEN' ORDER BY start_time LIMIT 1")
                .query(Long.class).single();
        long serviceId = jdbc.sql("SELECT service_id FROM availability_slots WHERE id = :id")
                .param("id", slotId).query(Long.class).single();
        mvc.perform(post("/api/customer/appointments")
                        .with(user(new UserPrincipal(users.findByUsername("sam.dev").orElseThrow())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slotId\": %d, \"serviceId\": %d}".formatted(slotId, serviceId)))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/slots"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(8));

        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.cache.status").value("DOWN"))
                .andExpect(jsonPath("$.cache.fallback").value("PostgreSQL"));
    }
}
