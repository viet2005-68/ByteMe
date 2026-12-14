package org.example.config;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.dto.CheckoutKey;
import org.example.service.AsyncCheckoutService;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.retry.MessageBatchRecoverer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "byteme.orders.rabbit-checkout.enabled", havingValue = "true")
class RabbitCheckoutMessaging {
    private static final String QUEUE = "byteme.checkout";
    private static final String DEAD = "byteme.checkout.dead";

    @Bean
    Declarables checkoutQueues() {
        return new Declarables(
                QueueBuilder.durable(QUEUE).deadLetterExchange("").deadLetterRoutingKey(DEAD).build(),
                QueueBuilder.durable(DEAD).build());
    }

    @Bean
    SimpleRabbitListenerContainerFactory checkoutBatchListenerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer, ConnectionFactory connectionFactory,
            @Value("${byteme.orders.rabbit-checkout.max-batch:32}") int maxBatch) {
        if (maxBatch < 1) throw new IllegalArgumentException("Checkout batch size must be positive");
        var factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        factory.setConsumerBatchEnabled(true);
        factory.setBatchSize(maxBatch);
        factory.setPrefetchCount(maxBatch);
        factory.setReceiveTimeout(20L);
        factory.setBatchReceiveTimeout(50L);
        factory.setAdviceChain(RetryInterceptorBuilder.stateless()
                .maxAttempts(4)
                .backOffOptions(500, 2, 5_000)
                .recoverer((MessageBatchRecoverer) (messages, failure) -> {
                    throw new AmqpRejectAndDontRequeueException("Checkout batch retries exhausted", failure);
                }).build());
        return factory;
    }

    @Bean
    CheckoutMessagingWorker checkoutMessagingWorker(
            AsyncCheckoutService checkout, ConfirmedRabbitPublisher publisher, MeterRegistry metrics,
            @Value("${byteme.orders.rabbit-checkout.publish-window:32}") int publishWindow) {
        if (publishWindow < 1 || publishWindow > 128) {
            throw new IllegalArgumentException("Checkout publish window must be between 1 and 128");
        }
        return new CheckoutMessagingWorker(checkout, publisher,
                metrics.summary("byteme.orders.rabbit-checkout.committed-batch-size"), publishWindow);
    }

    @RequiredArgsConstructor
    static class CheckoutMessagingWorker {
        private final AsyncCheckoutService checkout;
        private final ConfirmedRabbitPublisher publisher;
        private final DistributionSummary committedBatchSize;
        private final int publishWindow;

        @Scheduled(fixedDelayString = "${byteme.orders.rabbit-checkout.relay-delay-ms:50}")
        public void dispatch() {
            List<CheckoutKey> pending = checkout.unpublished();
            for (int start = 0; start < pending.size(); start += publishWindow) {
                List<CheckoutKey> window = pending.subList(start, Math.min(start + publishWindow, pending.size()));
                var confirmed = publisher.publishWindow(QUEUE, window, CheckoutKey::message);
                if (!confirmed.isEmpty()) checkout.published(confirmed);
                // Back off until the next poll on a partial failure or broker outage.
                if (confirmed.size() < window.size()) return;
            }
        }

        @RabbitListener(id = "rabbitCheckout", queues = QUEUE, containerFactory = "checkoutBatchListenerFactory",
                concurrency = "${byteme.orders.rabbit-checkout.workers:4}")
        public void process(List<Message> messages) {
            var firstPerCustomer = new LinkedHashMap<Long, CheckoutKey>();
            var additional = new ArrayList<CheckoutKey>();
            for (Message message : messages) {
                CheckoutKey key = CheckoutKey.parse(new String(message.getBody(), StandardCharsets.UTF_8));
                CheckoutKey previous = firstPerCustomer.putIfAbsent(key.customerId(), key);
                if (previous != null && !previous.equals(key)) additional.add(key);
            }

            List<CheckoutKey> batch = List.copyOf(firstPerCustomer.values());
            try {
                commit(batch);
            } catch (BusinessException failure) {
                // The batch transaction rolled back. Isolate the failing order.
                batch.forEach(this::processSingle);
            }
            additional.forEach(this::processSingle);
        }

        private void commit(List<CheckoutKey> batch) {
            int created = checkout.processBatch(batch);
            if (created > 0) committedBatchSize.record(created);
        }

        private void processSingle(CheckoutKey key) {
            try {
                commit(List.of(key));
            } catch (BusinessException failure) {
                checkout.fail(key, failure.code());
            }
        }

        @RabbitListener(id = "rabbitCheckoutDead", queues = DEAD, concurrency = "1")
        public void exhausted(String payload) {
            checkout.fail(CheckoutKey.parse(payload), "CHECKOUT_PROCESSING_FAILED");
        }
    }
}
