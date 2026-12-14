ALTER TABLE audit_log ADD COLUMN restaurant_id BIGINT REFERENCES restaurants(id) ON DELETE SET NULL;
CREATE INDEX idx_site_activity ON audit_log (restaurant_id, id DESC) WHERE restaurant_id IS NOT NULL;
CREATE INDEX idx_delivered_site_period ON orders (restaurant_id, COALESCE(delivered_at, created_at))
    WHERE status = 'DELIVERED';
