package com.jeff.inventorymanagement.config;

import java.time.Duration;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import com.jeff.inventorymanagement.dto.ProductResponse;

@Configuration
@EnableCaching
public class RedisCacheConfig {

    @Bean
    public RedisCacheManager cacheManager(
            RedisConnectionFactory connectionFactory,
            ObjectMapper objectMapper) {

        var serializer =
            new Jackson2JsonRedisSerializer<ProductResponse>(
                objectMapper,
                ProductResponse.class
            );

        var productCache = RedisCacheConfiguration.defaultCacheConfig()
            .entryTtl(Duration.ofMinutes(5))
            .disableCachingNullValues()
            .computePrefixWith(
                cacheName -> "inventory:v1:" + cacheName + "::"
            )
            .serializeValuesWith(
                RedisSerializationContext.SerializationPair
                    .fromSerializer(serializer)
            );

        return RedisCacheManager.builder(connectionFactory)
            .withInitialCacheConfigurations(
                Map.of("productsById", productCache)
            )
            .disableCreateOnMissingCache()
            .transactionAware()
            .build();
    }
}
