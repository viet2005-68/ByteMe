package org.example.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.example.common.PageQuery;
import org.example.dto.CreateOrderRequest;
import org.example.dto.FlashSaleDto;
import org.example.dto.FlashSaleOrderResult;
import org.example.dto.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class FlashSaleRepository {

    public record StoredRequest(long customerId, CreateOrderRequest fulfillment, FlashSaleOrderResult result) {}
    public record OutboxEntry(long sequenceId, UUID requestId) {}

    private static final String ACTIVE_SALES = """
            FROM flash_sales s JOIN foods f ON f.id = s.food_id
            WHERE f.status = 'ACTIVE' AND s.starts_at <= ? AND s.ends_at > ?
            """;
    private static final String LIST_ACTIVE_SALES = "SELECT s.* " + ACTIVE_SALES + "ORDER BY s.ends_at, s.id";
    private static final RowMapper<FlashSaleDto> SALE = (rs, row) -> new FlashSaleDto(
            UUID.fromString(rs.getString("id")), rs.getLong("food_id"), rs.getBigDecimal("sale_price"),
            rs.getInt("quota"), rs.getInt("remaining"), instant(rs, "starts_at"), instant(rs, "ends_at"));

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public void insertSale(FlashSaleDto sale) {
        jdbc.update("""
                INSERT INTO flash_sales(id, food_id, sale_price, quota, remaining, starts_at, ends_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, sale.id().toString(), sale.foodId(), sale.salePrice(), sale.quota(), sale.remaining(),
                utc(sale.startsAt()), utc(sale.endsAt()));
    }

    public List<FlashSaleDto> findActive(Instant now) {
        LocalDateTime time = utc(now);
        return jdbc.query(LIST_ACTIVE_SALES, SALE, time, time);
    }

    public PageResult<FlashSaleDto> findActive(Instant now, PageQuery pagination) {
        LocalDateTime time = utc(now);
        var content = jdbc.query(LIST_ACTIVE_SALES + " LIMIT ? OFFSET ?", SALE,
                time, time, pagination.size(), pagination.offset());
        long total = jdbc.queryForObject("SELECT COUNT(*) " + ACTIVE_SALES, Long.class, time, time);
        return new PageResult<>(content, total);
    }

    public Optional<FlashSaleDto> findSale(UUID id) {
        return jdbc.query("SELECT * FROM flash_sales WHERE id = ?", SALE, id.toString()).stream().findFirst();
    }

    public Optional<FlashSaleDto> lockSale(UUID id) {
        return jdbc.query("SELECT * FROM flash_sales WHERE id = ? FOR UPDATE", SALE, id.toString())
                .stream().findFirst();
    }

    public void decrementRemaining(UUID id) {
        jdbc.update("UPDATE flash_sales SET remaining = remaining - 1 WHERE id = ?", id.toString());
    }

    public void insertRequestIfAbsent(UUID id, UUID saleId, long customerId, String key,
            CreateOrderRequest fulfillment, Instant receivedAt) {
        jdbc.update("""
                INSERT INTO flash_sale_order_requests(id, sale_id, user_id, idempotency_key, fulfillment, received_at, status)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING')
                ON DUPLICATE KEY UPDATE id = id
                """, id.toString(), saleId.toString(), customerId, key, encode(fulfillment), utc(receivedAt));
    }

    public Optional<StoredRequest> findRequest(UUID saleId, long customerId, String key) {
        return jdbc.query("""
                SELECT * FROM flash_sale_order_requests WHERE sale_id = ? AND user_id = ? AND idempotency_key = ?
                """, this::request, saleId.toString(), customerId, key).stream().findFirst();
    }

    public Optional<FlashSaleOrderResult> findResult(UUID id, long customerId) {
        return jdbc.query("""
                SELECT id, sale_id, received_at, status, order_id, rejection_code
                FROM flash_sale_order_requests WHERE id = ? AND user_id = ?
                """, (rs, row) -> result(rs), id.toString(), customerId).stream().findFirst();
    }

    public Optional<StoredRequest> lockRequest(UUID id) {
        return jdbc.query("SELECT * FROM flash_sale_order_requests WHERE id = ? FOR UPDATE",
                this::request, id.toString()).stream().findFirst();
    }

    public void succeed(UUID requestId, long orderId) {
        jdbc.update("UPDATE flash_sale_order_requests SET status = 'SUCCEEDED', order_id = ? WHERE id = ?",
                orderId, requestId.toString());
    }

    public void reject(UUID requestId, String reason) {
        jdbc.update("UPDATE flash_sale_order_requests SET status = 'REJECTED', rejection_code = ? WHERE id = ?",
                reason, requestId.toString());
    }

    public void addToOutbox(UUID requestId) {
        jdbc.update("INSERT INTO flash_sale_outbox(request_id) VALUES (?)", requestId.toString());
    }

    public List<OutboxEntry> pendingMessages() {
        return jdbc.query("SELECT sequence_id, request_id FROM flash_sale_outbox ORDER BY sequence_id LIMIT 100",
                (rs, row) -> new OutboxEntry(rs.getLong("sequence_id"), UUID.fromString(rs.getString("request_id"))));
    }

    @Transactional
    public void removePublishedMessage(long sequenceId) {
        jdbc.update("DELETE FROM flash_sale_outbox WHERE sequence_id = ?", sequenceId);
    }

    private StoredRequest request(ResultSet rs, int row) throws SQLException {
        try {
            return new StoredRequest(rs.getLong("user_id"),
                    json.readValue(rs.getString("fulfillment"), CreateOrderRequest.class), result(rs));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Invalid fulfillment in a stored flash sale request.", error);
        }
    }

    private static FlashSaleOrderResult result(ResultSet rs) throws SQLException {
        return new FlashSaleOrderResult(UUID.fromString(rs.getString("id")), UUID.fromString(rs.getString("sale_id")),
                instant(rs, "received_at"), FlashSaleOrderResult.Status.valueOf(rs.getString("status")),
                rs.getObject("order_id", Long.class), rs.getString("rejection_code"));
    }

    private String encode(CreateOrderRequest fulfillment) {
        try {
            return json.writeValueAsString(fulfillment);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize flash sale fulfillment.", error);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
