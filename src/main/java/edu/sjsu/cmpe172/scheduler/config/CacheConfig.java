package edu.sjsu.cmpe172.scheduler.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.cache.RedisCacheManagerBuilderCustomizer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;

/**
 * Honors: Redis-backed Spring Cache for the available-slots listing.
 *
 * <ul>
 *   <li>{@code SlotService.findOpenSlots} is {@code @Cacheable("openSlots")}. Booking, cancel and
 *       provider slot create/remove are {@code @CacheEvict(allEntries = true)}.</li>
 *   <li>The cache manager is transaction-aware: an eviction inside a {@code @Transactional} method
 *       happens only after the commit. Evicting before the commit would let a concurrent reader put
 *       the old (still committed) rows straight back into the cache.</li>
 *   <li>Redis is optional. If it is down, every cache call fails fast (500 ms timeout), is logged,
 *       and the listing is read from PostgreSQL as if there were no cache. PostgreSQL stays the
 *       source of truth: double-booking is prevented by the version-checked UPDATE, never by the cache.</li>
 * </ul>
 */
@Configuration
@EnableCaching
public class CacheConfig implements CachingConfigurer {

    public static final String OPEN_SLOTS = "openSlots";

    private static final Logger log = LoggerFactory.getLogger(CacheConfig.class);

    @Bean
    RedisCacheManagerBuilderCustomizer transactionAwareRedisCache() {
        return builder -> builder.transactionAware();
    }

    /** Cache problems (Redis down, an entry from an older build) never fail a request. */
    @Override
    public CacheErrorHandler errorHandler() {
        return new CacheErrorHandler() {
            @Override
            public void handleCacheGetError(RuntimeException e, Cache cache, Object key) {
                log.warn("Cache {} unavailable on get, reading PostgreSQL instead: {}", cache.getName(), e.toString());
            }

            @Override
            public void handleCachePutError(RuntimeException e, Cache cache, Object key, Object value) {
                log.warn("Cache {} unavailable on put: {}", cache.getName(), e.toString());
            }

            @Override
            public void handleCacheEvictError(RuntimeException e, Cache cache, Object key) {
                log.warn("Cache {} unavailable on evict: {}", cache.getName(), e.toString());
            }

            @Override
            public void handleCacheClearError(RuntimeException e, Cache cache) {
                // Entries left behind expire after spring.cache.redis.time-to-live.
                log.warn("Cache {} unavailable on clear (entries expire by TTL): {}", cache.getName(), e.toString());
            }
        };
    }

    /**
     * seed.sql may have added slots on startup, and entries may come from an older build, so start
     * from an empty cache.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void clearOnStartup(ApplicationReadyEvent event) {
        CacheManager caches = event.getApplicationContext().getBean(CacheManager.class);
        for (String name : caches.getCacheNames()) {
            try {
                Cache cache = caches.getCache(name);
                if (cache != null) {
                    cache.clear();
                }
            } catch (RuntimeException e) {
                log.warn("Could not clear cache {} on startup (is Redis running?): {}", name, e.toString());
            }
        }
    }
}
