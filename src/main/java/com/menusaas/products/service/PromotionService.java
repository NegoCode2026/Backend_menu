package com.menusaas.products.service;

import com.menusaas.products.entity.Product;
import com.menusaas.products.repository.ProductRepository;
import com.menusaas.restaurants.service.RestaurantService;
import com.menusaas.shared.api.BadRequestException;
import com.menusaas.shared.api.ResourceNotFoundException;
import com.menusaas.shared.security.SecurityUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PromotionService {
    private final ProductRepository products;
    private final RestaurantService restaurants;

    public record Line(@NotNull Long productId, @Min(1) @Max(99) int quantity) {}
    public record Request(@NotBlank @Size(max = 160) String name, @NotNull Product.PromotionType type,
                          @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal price,
                          @NotEmpty @Size(max = 30) List<@NotNull @Valid Line> items) {}
    public record Offer(Long id, String name, Product.PromotionType type, String contents,
                        BigDecimal price, boolean active) {
        static Offer from(Product p) {
            return new Offer(p.getId(), p.getName(), p.getPromotionType(), p.getDescription(), p.getPrice(), p.isAvailable());
        }
    }

    public record Option(Long id, String name, BigDecimal price) {}

    @Transactional(readOnly = true)
    public List<Option> optionsMine() {
        return products.findPublicMenuProductsByRestaurantId(SecurityUtils.currentRestaurantId()).stream()
                .filter(p -> p.getPromotionType() == null)
                .map(p -> new Option(p.getId(), p.getName(), p.getPrice())).toList();
    }

    @Transactional(readOnly = true)
    public List<Offer> listMine() {
        return products.findByRestaurantIdAndPromotionTypeIsNotNullOrderByIdDesc(SecurityUtils.currentRestaurantId())
                .stream().map(Offer::from).toList();
    }

    @Transactional
    public Offer create(Request request) {
        Long tenant = SecurityUtils.currentRestaurantId();
        restaurants.findByIdForUpdateOrThrow(tenant);
        var components = new LinkedHashMap<Long, Integer>();
        var labels = new ArrayList<String>();
        BigDecimal regular = BigDecimal.ZERO;
        BigDecimal cost = BigDecimal.ZERO;
        String image = null;
        int units = 0;
        for (Line line : request.items()) {
            Product source = products.findByIdAndRestaurantId(line.productId(), tenant)
                    .orElseThrow(() -> new BadRequestException("Selecciona un producto de tu restaurante"));
            source.requireRegularProduct();
            if (!products.isVisibleByRestaurantId(tenant, source.getId())) {
                throw new BadRequestException("El producto " + source.getName() + " no está publicado en el menú");
            }
            if (components.put(source.getId(), line.quantity()) != null) {
                throw new BadRequestException("Ajusta la cantidad en una sola línea por producto");
            }
            units += line.quantity();
            BigDecimal count = BigDecimal.valueOf(line.quantity());
            regular = regular.add(source.getPrice().multiply(count));
            cost = cost.add(source.getCostPrice().multiply(count));
            labels.add(line.quantity() + " × " + source.getName());
            if (image == null) image = source.getImageUrl();
        }
        if ((request.type() == Product.PromotionType.OFFER) != (units == 1)) {
            throw new BadRequestException("Una promoción incluye una unidad y un combo incluye dos o más");
        }
        if (request.price().compareTo(regular) >= 0) {
            throw new BadRequestException("El precio promocional debe ser menor que el precio habitual");
        }
        var promotion = Product.builder().restaurantId(tenant).name(request.name().trim())
                .promotionType(request.type()).components(components).description(String.join(" + ", labels))
                .price(request.price()).costPrice(cost).imageUrl(image).available(true).build();
        return Offer.from(products.save(promotion));
    }

    @Transactional
    public Offer publish(Long id, boolean active) {
        Long tenant = SecurityUtils.currentRestaurantId();
        restaurants.findByIdForUpdateOrThrow(tenant);
        Product p = products.findByIdAndRestaurantId(id, tenant)
                .filter(item -> item.getPromotionType() != null)
                .orElseThrow(() -> new ResourceNotFoundException("Promoción no encontrada"));
        p.setAvailable(active);
        return Offer.from(p);
    }
}
