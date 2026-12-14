package dev.fridman.siteaccess.load;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.persistence.EntityManagerFactory;

/**
 * Logs Hibernate prepared-statement deltas for one request. Enabled only for measurement runs.
 * Counts are exact when requests are serial; a concurrent request would be included in the delta.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "app.perf.statistics", havingValue = "true")
public class PerfSqlFilter extends OncePerRequestFilter {

    private final Statistics statistics;

    public PerfSqlFilter(EntityManagerFactory entityManagerFactory) {
        this.statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        this.statistics.setStatisticsEnabled(true);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (request.getQueryString() != null) {
            path = path + "?" + request.getQueryString();
        }
        long before = statistics.getPrepareStatementCount();
        log.info("PERF_SQL_BEGIN {} {}", request.getMethod(), path);
        try {
            chain.doFilter(request, response);
        } finally {
            long statements = statistics.getPrepareStatementCount() - before;
            log.info(
                    "PERF_SQL_END {} {} status={} statements={}",
                    request.getMethod(),
                    path,
                    response.getStatus(),
                    statements);
        }
    }
}
