package org.example.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.dto.FoodDto;
import org.example.dto.PageResult;
import org.example.service.FoodService.FoodMenuChanged;
import org.springframework.boot.autoconfigure.cache.CacheProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.AbstractCacheInvoker;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.cache.interceptor.LoggingCacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.BatchStrategies;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Configuration(proxyBeanMethods = false)
@EnableCaching
@EnableConfigurationProperties(CacheProperties.class)
class MenuCacheConfiguration implements CachingConfigurer {

    private static final String MENU_LISTS = "menuLists";
    private static final String MENU_PAGES = "menuPages";
    private static final String MENU_DETAILS = "menuDetails";

    private final CacheErrorHandler cacheErrors = new LoggingCacheErrorHandler(false);

    @Override
    public CacheErrorHandler errorHandler() {
        return cacheErrors;
    }

    @Bean
    @ConditionalOnProperty(prefix = "spring.cache", name = "type", havingValue = "redis")
    RedisCacheManager menuCacheManager(RedisConnectionFactory connections, ObjectMapper mapper, CacheProperties properties) {
        var redis = properties.getRedis();
        var defaults = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(redis.getTimeToLive())
                .prefixCacheNameWith(redis.getKeyPrefix())
                .disableCachingNullValues();
        var details = new Jackson2JsonRedisSerializer<>(mapper, FoodDto.class);
        var listType = mapper.getTypeFactory().constructCollectionType(List.class, FoodDto.class);
        var lists = new Jackson2JsonRedisSerializer<List<FoodDto>>(mapper, listType);
        var pageType = mapper.getTypeFactory().constructParametricType(PageResult.class, FoodDto.class);
        var pages = new Jackson2JsonRedisSerializer<PageResult<FoodDto>>(mapper, pageType);

        return RedisCacheManager.builder(RedisCacheWriter.nonLockingRedisCacheWriter(connections, BatchStrategies.scan(500)))
                .cacheDefaults(defaults)
                .withCacheConfiguration(MENU_DETAILS, defaults.serializeValuesWith(SerializationPair.fromSerializer(details)))
                .withCacheConfiguration(MENU_LISTS, defaults.serializeValuesWith(SerializationPair.fromSerializer(lists)))
                .withCacheConfiguration(MENU_PAGES, defaults.serializeValuesWith(SerializationPair.fromSerializer(pages)))
                .disableCreateOnMissingCache()
                .enableStatistics()
                .build();
    }

    @Bean
    MenuCacheInvalidation menuCacheInvalidation(CacheManager caches) {
        return new MenuCacheInvalidation(caches, cacheErrors);
    }

    static final class MenuCacheInvalidation extends AbstractCacheInvoker {

        private final CacheManager caches;

        MenuCacheInvalidation(CacheManager caches, CacheErrorHandler cacheErrors) {
            super(cacheErrors);
            this.caches = caches;
        }

        @TransactionalEventListener
        public void invalidate(FoodMenuChanged event) {
            Cache details = caches.getCache(MENU_DETAILS);
            if (details != null) doEvict(details, event.foodId(), true);

            Set<Object> listKeys = new LinkedHashSet<>(List.of("all", event.previousCategoryId(), event.currentCategoryId()));
            Cache lists = caches.getCache(MENU_LISTS);
            if (lists != null) listKeys.forEach(key -> doEvict(lists, key, true));

            // Rows can shift between pages in the affected lists.
            Cache pages = caches.getCache(MENU_PAGES);
            if (pages instanceof RedisCache redisPages) {
                listKeys.forEach(key -> clearPages(redisPages, key + ":*"));
            } else if (pages != null) {
                doClear(pages, true);
            }
        }

        private void clearPages(RedisCache pages, String keyPattern) {
            try {
                pages.clear(keyPattern);
            } catch (RuntimeException failure) {
                getErrorHandler().handleCacheClearError(failure, pages);
            }
        }
    }
}
