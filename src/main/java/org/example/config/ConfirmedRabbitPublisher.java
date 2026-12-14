package org.example.config;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

@Component
@RequiredArgsConstructor
class ConfirmedRabbitPublisher {

    private static final Logger log = LoggerFactory.getLogger(ConfirmedRabbitPublisher.class);

    private final RabbitTemplate rabbit;

    private static CorrelationData send(RabbitOperations channel, String exchange,
                                        String routingKey, String id, String payload) {
        // Separate correlation IDs even when redelivering the same logical message.
        CorrelationData correlation = new CorrelationData();
        channel.convertAndSend(exchange, routingKey, payload, message -> {
            message.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            message.getMessageProperties().setMessageId(id);
            return message;
        }, correlation);
        return correlation;
    }

    // One channel per window. No JDBC connection is held while waiting for broker confirms.
    <T> List<T> publishWindow(String queue, List<T> entries, Function<T, String> encode) {
        try {
            return rabbit.invoke(channel -> {
                var sent = new ArrayList<CorrelationData>(entries.size());
                for (T entry : entries) {
                    String message = encode.apply(entry);
                    sent.add(send(channel, "", queue, message, message));
                }
                return confirmed(entries, sent);
            });
        } catch (AmqpException failure) {
            // Sends before the failure may have arrived. Replays use the same checkout key.
            log.warn("RabbitMQ send failed for {}, leaving window for retry: {}", queue, failure.getMessage());
            return List.of();
        }
    }

    private static <T> List<T> confirmed(List<T> entries, List<CorrelationData> sent) {
        var futures = sent.stream().map(CorrelationData::getFuture).toArray(CompletableFuture[]::new);
        try {
            CompletableFuture.allOf(futures).get(3, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (ExecutionException | TimeoutException failure) {
            log.warn("Incomplete RabbitMQ confirms, retaining unconfirmed messages: {}", failure.toString());
        }
        List<T> acknowledged = new ArrayList<>();
        for (int i = 0; i < sent.size(); i++) {
            var delivery = sent.get(i);
            var future = delivery.getFuture();
            if (future.isDone() && !future.isCompletedExceptionally()
                    && future.join().isAck() && delivery.getReturned() == null) {
                acknowledged.add(entries.get(i));
            }
        }
        if (acknowledged.size() != sent.size()) {
            log.warn("RabbitMQ confirmed and routed {} of {} messages", acknowledged.size(), sent.size());
        }
        return acknowledged;
    }

    boolean publish(String exchange, String routingKey, String id, String payload) {
        try {
            var correlation = send(rabbit, exchange, routingKey, id, payload);
            var confirmation = correlation.getFuture().get(3, TimeUnit.SECONDS);
            if (confirmation.isAck() && correlation.getReturned() == null) return true;
            log.warn("RabbitMQ did not confirm or route message {} to {}. Keeping its outbox entry.", id, routingKey);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (AmqpException | ExecutionException | TimeoutException failure) {
            log.warn("RabbitMQ outbox will retry message {}: {}", id, failure.getMessage());
        }
        return false;
    }
}
