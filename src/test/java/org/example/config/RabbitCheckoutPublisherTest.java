package org.example.config;

import io.micrometer.core.instrument.DistributionSummary;
import org.example.service.AsyncCheckoutService;
import org.example.dto.CheckoutKey;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RabbitCheckoutPublisherTest {
    private final AsyncCheckoutService checkout = mock(AsyncCheckoutService.class);
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final List<CorrelationData> sent = new ArrayList<>();
    private final List<CheckoutKey> keys = List.of(new CheckoutKey(1, UUID.randomUUID()), new CheckoutKey(2, UUID.randomUUID()),
            new CheckoutKey(3, UUID.randomUUID()), new CheckoutKey(4, UUID.randomUUID()));

    private void dispatch(int window, Consumer<CorrelationData> broker) {
        when(checkout.unpublished()).thenReturn(keys);
        doAnswer(call -> call.getArgument(0, RabbitOperations.OperationsCallback.class).doInRabbit(rabbit))
                .when(rabbit).invoke(any(RabbitOperations.OperationsCallback.class));
        doAnswer(call -> {
            assertThat((String) call.getArgument(2)).isEqualTo(keys.get(sent.size()).message());
            CorrelationData data = call.getArgument(4);
            sent.add(data);
            broker.accept(data);
            return null;
        }).when(rabbit).convertAndSend(eq(""), eq("byteme.checkout"), anyString(),
                any(MessagePostProcessor.class), any(CorrelationData.class));

        new RabbitCheckoutMessaging.CheckoutMessagingWorker(checkout, new ConfirmedRabbitPublisher(rabbit),
                mock(DistributionSummary.class), window).dispatch();
    }

    private static void confirm(CorrelationData message, boolean ack) {
        message.getFuture().complete(new CorrelationData.Confirm(ack, null));
    }

    @Test
    void sendsBeforeWaitingAndMarksOnlyRoutedAcks() {
        dispatch(4, data -> {
            if (sent.size() == 4) {
                confirm(data, true);
                sent.get(2).setReturned(mock(ReturnedMessage.class));
                confirm(sent.get(2), true);
                confirm(sent.get(1), false);
                confirm(sent.getFirst(), true);
            }
        });
        verify(checkout).published(List.of(keys.getFirst(), keys.getLast()));
    }

    @Test
    void limitsOutstandingConfirmsAndFlushesLastPartialWindow() {
        dispatch(3, data -> {
            if (sent.size() == 4) verify(checkout).published(keys.subList(0, 3));
            confirm(data, true);
        });
        verify(checkout).published(List.of(keys.getLast()));
        assertThat(sent).hasSize(4);
    }

    @Test
    void stopsOnPublishFailureAndLeavesRequestsForRetry() {
        dispatch(2, data -> { throw new AmqpException("connection lost"); });
        assertThat(sent).hasSize(1);
        verify(checkout, never()).published(anyList());
    }

    @Test
    void exceptionalConfirmRetainsOnlyTheFailedMessageWithinTheWindow() {
        dispatch(2, data -> {
            if (sent.size() == 1) confirm(data, true);
            else data.getFuture().completeExceptionally(new AmqpException("channel closed"));
        });
        verify(checkout).published(List.of(keys.getFirst()));
        assertThat(sent).hasSize(2);
    }

    @Test
    void timeoutLeavesUnconfirmedMessagePendingEvenIfTheAckArrivesLater() {
        dispatch(2, data -> {
            if (sent.size() == 1) confirm(data, true);
        });
        confirm(sent.getLast(), true);
        verify(checkout).published(List.of(keys.getFirst()));
        assertThat(sent).hasSize(2);
    }
}
