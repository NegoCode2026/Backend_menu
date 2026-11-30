package com.menusaas.products.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "products")
public class Product implements com.menusaas.shared.tenancy.TenantOwned {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    public enum PromotionType { OFFER, COMBO }

    @Enumerated(EnumType.STRING)
    @Column(name = "promotion_type", length = 8)
    private PromotionType promotionType;

    @ElementCollection
    @CollectionTable(name = "promotion_components", joinColumns = @JoinColumn(name = "promotion_id"))
    @MapKeyColumn(name = "product_id")
    @Column(name = "quantity", nullable = false)
    @Builder.Default
    private java.util.Map<Long, Integer> components = new java.util.LinkedHashMap<>();

    public void requireRegularProduct() {
        if (promotionType != null) {
            throw new com.menusaas.shared.api.BadRequestException("Gestiona esta oferta desde Promociones");
        }
    }

    @Version
    private long version;

    @Column(name = "restaurant_id", nullable = false)
    private Long restaurantId;

    @Column(name = "category_id")
    private Long categoryId;

    @Column(nullable = false, length = 160)
    private String name;

    @Column(columnDefinition = "text")
    private String description;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal price;

    /** Costo unitario: base para utilidades (precio - costo). */
    @Column(name = "cost_price", nullable = false, precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal costPrice = BigDecimal.ZERO;

    /** Existencias. Solo se descuentan si trackStock es true. */
    @Column(name = "stock_quantity", nullable = false)
    @Builder.Default
    private int stockQuantity = 0;

    /** Alerta cuando stock <= umbral. */
    @Column(name = "low_stock_threshold", nullable = false)
    @Builder.Default
    private int lowStockThreshold = 5;

    /** Si es false, el producto se vende sin control de existencias. */
    @Column(name = "track_stock", nullable = false)
    @Builder.Default
    private boolean trackStock = false;

    @Column(name = "image_url", length = 500)
    private String imageUrl;

    @Column(nullable = false)
    private boolean available = true;

    @Column(nullable = false)
    private int position = 0;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}