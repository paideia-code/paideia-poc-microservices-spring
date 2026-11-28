package io.paideia.course.service.config;

import java.time.Duration;

import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;

import io.paideia.course.service.controller.dto.CourseResponseDTO;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

@Configuration
@Slf4j
public class CacheConfig {

    public static final String COURSE_BY_ID = "course-by-id";

    @Bean
    RedisCacheManagerBuilderCustomizer courseCaches(ObjectMapper objectMapper) {
        return builder -> builder.withCacheConfiguration(COURSE_BY_ID, RedisCacheConfiguration.defaultCacheConfig().prefixCacheNameWith("paideia:course:cache:v1:").entryTtl(Duration.ofMinutes(2))
                .disableCachingNullValues().serializeValuesWith(SerializationPair.fromSerializer(new JacksonJsonRedisSerializer<>(objectMapper, CourseResponseDTO.class))));
    }

    @Bean
    CachingConfigurer cachingConfigurer() {
        return new CachingConfigurer() {

            @Override
            public CacheErrorHandler errorHandler() {
                return new CacheErrorHandler() {

                    public void handleCacheGetError(RuntimeException e, Cache c, Object key) {
                        log.warn("event=cache.get.failed cache={} key={} cause={}", c.getName(), key, e.getMessage());
                    }

                    public void handleCachePutError(RuntimeException e, Cache c, Object key, Object value) {
                        log.warn("event=cache.put.failed cache={} key={} cause={}", c.getName(), key, e.getMessage());
                    }

                    public void handleCacheEvictError(RuntimeException e, Cache c, Object key) {
                        log.error("event=cache.evict.failed cache={} key={} cause={}", c.getName(), key, e.getMessage());
                    }

                    public void handleCacheClearError(RuntimeException e, Cache c) {
                        log.error("event=cache.clear.failed cache={} cause={}", c.getName(), e.getMessage());
                    }
                };
            }
        };
    }
}
