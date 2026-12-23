package com.example.CBS.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RedisLockService {

    private final StringRedisTemplate redisTemplate;

    /**
     * Atomically acquires a Redis SETNX lock with a TTL to prevent deadlocks.
     * Returns a unique lock token if acquired, or null if already locked.
     */
    public String tryLock(String key, Duration ttl) {
        String token = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, token, ttl);
        return Boolean.TRUE.equals(acquired) ? token : null;
    }

    /**
     * Releases the lock only if the caller still owns the token.
     */
    public void unlock(String key, String token) {
        if (token == null) {
            return;
        }
        String currentToken = redisTemplate.opsForValue().get(key);
        if (token.equals(currentToken)) {
            redisTemplate.delete(key);
        }
    }
}
