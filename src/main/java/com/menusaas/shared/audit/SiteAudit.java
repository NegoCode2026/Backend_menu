package com.menusaas.shared.audit;

import com.menusaas.shared.security.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class SiteAudit {
    private final JdbcTemplate jdbc;

    // The operation and its history must commit or roll back together.
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String action, String type, Long id, String detail) {
        var actor = SecurityUtils.currentUser();
        jdbc.update("""
                INSERT INTO audit_log (restaurant_id, actor_id, actor_email, action, entity_type, entity_id, detail)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, SecurityUtils.currentRestaurantId(), actor.getId(), actor.getEmail(), action, type, id, detail);
    }

    public record Entry(long id, Instant at, String actor, String action, String type, Long target, String detail) {}

    public List<Entry> recent(Long before) {
        return jdbc.query("""
                SELECT id, created_at, actor_email, action, entity_type, entity_id, detail
                FROM audit_log WHERE restaurant_id = ? AND id < ? ORDER BY id DESC LIMIT 51
                """, (rs, row) -> new Entry(rs.getLong("id"), rs.getTimestamp("created_at").toInstant(),
                rs.getString("actor_email"), rs.getString("action"), rs.getString("entity_type"),
                rs.getObject("entity_id", Long.class), rs.getString("detail")),
                SecurityUtils.currentRestaurantId(), before == null ? Long.MAX_VALUE : before);
    }
}
