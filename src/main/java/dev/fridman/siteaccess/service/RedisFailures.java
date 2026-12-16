package dev.fridman.siteaccess.service;

/**
 * Redis outages surface as Spring Data Redis exceptions or as raw Lettuce exceptions.
 * Database failures stay database failures: a JDBC timeout must not be treated as a cache miss.
 */
public final class RedisFailures {

    private RedisFailures() {
    }

    public static boolean isRedis(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            String name = current.getClass().getName();
            if (name.startsWith("io.lettuce.core.")
                    || name.startsWith("org.springframework.data.redis.")
                    || name.startsWith("redis.clients.")) {
                return true;
            }
        }
        return false;
    }
}
