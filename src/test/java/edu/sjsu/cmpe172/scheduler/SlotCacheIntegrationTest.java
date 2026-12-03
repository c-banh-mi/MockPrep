package edu.sjsu.cmpe172.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.sjsu.cmpe172.scheduler.config.CacheConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.transaction.TransactionAwareCacheDecorator;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Honors: GET /api/slots is cached in Redis and every booking, cancel and slot change evicts it,
 * so the listing is never stale after a write made through the app.
 *
 * <p>To prove a response came from the cache, some tests change the database directly with SQL
 * (bypassing the services, so nothing evicts): the cached listing does not see that change.
 */
class SlotCacheIntegrationTest extends IntegrationTestBase {

    @Autowired
    private ObjectMapper json;

    @Autowired
    private StringRedisTemplate redis;

    @Test
    void usesTransactionAwareRedisCache() {
        assertThat(cacheManager).isInstanceOf(RedisCacheManager.class);
        assertThat(cacheManager.getCacheNames()).contains(CacheConfig.OPEN_SLOTS);
        // Evictions inside @Transactional methods are deferred until after the commit.
        assertThat(cacheManager.getCache(CacheConfig.OPEN_SLOTS)).isInstanceOf(TransactionAwareCacheDecorator.class);
    }

    @Test
    void secondReadIsServedFromRedis() throws Exception {
        assertThat(slotIds()).hasSize(9);
        assertThat(redis.keys("mockprep:" + CacheConfig.OPEN_SLOTS + "::*")).hasSize(1);

        // Removed behind the app's back: the cached listing still has 9.
        jdbc.sql("UPDATE availability_slots SET status = 'REMOVED' WHERE status = 'OPEN'").update();
        assertThat(slotIds()).hasSize(9);
    }

    @Test
    void bookingEvictsSoTheBookedSlotDisappears() throws Exception {
        long slotId = openSlotId("alice.mentor", "Mock Coding Interview");
        assertThat(slotIds()).contains(slotId);                       // now cached

        long apptId = book("sam.dev", slotId);

        assertThat(slotIds()).doesNotContain(slotId).hasSize(8);
        assertThat(apptId).isPositive();
    }

    @Test
    void cancelEvictsSoTheSlotComesBack() throws Exception {
        long slotId = openSlotId("raj.mentor", "Mock System Design");
        long apptId = book("sam.dev", slotId);
        assertThat(slotIds()).doesNotContain(slotId);                 // cached without it

        mvc.perform(post("/api/customer/appointments/{id}/cancel", apptId).with(as("sam.dev")))
                .andExpect(status().isOk());

        assertThat(slotIds()).contains(slotId);
    }

    @Test
    void providerCreateAndRemoveEvict() throws Exception {
        assertThat(slotIds()).hasSize(9);
        long serviceId = serviceIdOfSlot(openSlotId("alice.mentor", "Mock Coding Interview"));
        String start = LocalDateTime.now().plusDays(3).withHour(15).withMinute(0).withSecond(0).withNano(0).toString();

        String body = mvc.perform(post("/api/provider/slots").with(as("alice.mentor"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"serviceId\": %d, \"startTime\": \"%s\"}".formatted(serviceId, start)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long newSlot = json.readTree(body).get("id").asLong();
        assertThat(slotIds()).contains(newSlot).hasSize(10);

        mvc.perform(delete("/api/provider/slots/{id}", newSlot).with(as("alice.mentor")))
                .andExpect(status().is2xxSuccessful());
        assertThat(slotIds()).doesNotContain(newSlot).hasSize(9);
    }

    @Test
    void failedBookingStillCannotDoubleBookEvenIfTheCacheIsStale() throws Exception {
        long slotId = openSlotId("alice.mentor", "Mock Coding Interview");
        assertThat(slotIds()).contains(slotId);
        // Booked behind the app's back: the cache still lists it as open...
        jdbc.sql("UPDATE availability_slots SET status = 'BOOKED' WHERE id = :id").param("id", slotId).update();
        assertThat(slotIds()).contains(slotId);

        // ...but booking reads PostgreSQL, not the cache, so it is refused.
        mvc.perform(post("/api/customer/appointments").with(as("jordan.dev"))
                        .contentType(MediaType.APPLICATION_JSON).content(bookingBody(slotId)))
                .andExpect(status().isConflict());
    }

    @Test
    void healthReportsRedisUp() throws Exception {
        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cache.type").value("redis"))
                .andExpect(jsonPath("$.cache.status").value("UP"));
    }

    private List<Long> slotIds() throws Exception {
        String body = mvc.perform(get("/api/slots").param("size", "50"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Long> ids = new ArrayList<>();
        for (JsonNode item : json.readTree(body).get("items")) {
            ids.add(item.get("id").asLong());
        }
        return ids;
    }

    private String bookingBody(long slotId) {
        return "{\"slotId\": %d, \"serviceId\": %d}".formatted(slotId, serviceIdOfSlot(slotId));
    }

    private long book(String username, long slotId) throws Exception {
        String body = mvc.perform(post("/api/customer/appointments").with(as(username))
                        .contentType(MediaType.APPLICATION_JSON).content(bookingBody(slotId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asLong();
    }
}
