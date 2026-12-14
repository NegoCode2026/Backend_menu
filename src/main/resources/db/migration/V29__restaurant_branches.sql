ALTER TABLE restaurants ADD COLUMN parent_restaurant_id BIGINT REFERENCES restaurants(id)
    CHECK (parent_restaurant_id <> id);
CREATE INDEX idx_restaurants_parent ON restaurants(parent_restaurant_id)
    WHERE parent_restaurant_id IS NOT NULL;
