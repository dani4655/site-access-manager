package dev.fridman.siteaccess.outbox;

public interface OutboxMessagePublisher {

    void publish(OutboxEvent event);
}
