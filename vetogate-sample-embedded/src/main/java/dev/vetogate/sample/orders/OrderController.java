package dev.vetogate.sample.orders;

import java.math.BigDecimal;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Host endpoint reading from the host's own {@code orders} table. */
@RestController
@RequestMapping("/orders")
public class OrderController {

    private final JdbcClient jdbc;

    public OrderController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/{id}")
    public ResponseEntity<Order> getOrder(@PathVariable("id") long id) {
        return jdbc.sql("select id, customer, total from orders where id = :id")
                .param("id", id)
                .query((rs, rowNum) -> new Order(
                        rs.getLong("id"),
                        rs.getString("customer"),
                        rs.getBigDecimal("total")))
                .optional()
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record Order(long id, String customer, BigDecimal total) {
    }
}
