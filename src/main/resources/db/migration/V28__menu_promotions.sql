ALTER TABLE products ADD COLUMN promotion_type VARCHAR(8)
    CHECK (promotion_type IN ('OFFER', 'COMBO'));

CREATE TABLE promotion_components (
    promotion_id BIGINT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    product_id BIGINT NOT NULL REFERENCES products(id),
    quantity INTEGER NOT NULL CHECK (quantity BETWEEN 1 AND 99),
    PRIMARY KEY (promotion_id, product_id),
    CHECK (promotion_id <> product_id)
);
CREATE INDEX idx_promotion_source ON promotion_components(product_id);

-- Un único criterio de publicación para la carta QR y el cobro de una oferta.
CREATE VIEW visible_menu_products AS
SELECT p.* FROM products p
LEFT JOIN categories c ON c.id = p.category_id AND c.restaurant_id = p.restaurant_id
WHERE p.available AND (p.category_id IS NULL OR c.active)
  AND (p.promotion_type IS NULL OR NOT EXISTS (
    SELECT 1 FROM promotion_components line
    JOIN products child ON child.id = line.product_id
    LEFT JOIN categories cat ON cat.id = child.category_id AND cat.restaurant_id = child.restaurant_id
    WHERE line.promotion_id = p.id AND (
        child.restaurant_id <> p.restaurant_id OR NOT child.available
        OR (child.category_id IS NOT NULL AND cat.active IS NOT TRUE)
    )
  ));
