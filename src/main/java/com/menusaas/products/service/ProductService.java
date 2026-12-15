package com.menusaas.products.service;

import com.menusaas.shared.audit.SiteAudit;

import com.menusaas.categories.service.CategoryService;
import com.menusaas.inventory.entity.MovementReason;
import com.menusaas.inventory.service.InventoryService;
import com.menusaas.shared.security.SignedUrlService;
import com.menusaas.products.dto.ProductRequest;
import com.menusaas.products.dto.ProductResponse;
import com.menusaas.products.entity.Product;
import com.menusaas.products.repository.ProductRepository;
import com.menusaas.shared.api.ResourceNotFoundException;
import com.menusaas.shared.security.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
    private final CategoryService categoryService;
    private final SignedUrlService signedUrlService;
    private final InventoryService inventoryService;
    private final ProductRecipeService recipeService;
    private final SiteAudit audit;

    @Transactional(readOnly = true)
    public Page<ProductResponse> listMine(Long categoryId, Pageable pageable) {
        Long restaurantId = SecurityUtils.currentRestaurantId();
        Page<Product> products = categoryId != null
                ? productRepository.findByCategoryIdAndRestaurantIdOrderByPositionAsc(categoryId, restaurantId, pageable)
                : productRepository.findByRestaurantIdOrderByPositionAsc(restaurantId, pageable);
        return products.map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public Page<ProductResponse> catalogMine(Long categoryId, Pageable pageable) {
        return productRepository.catalogByRestaurantId(SecurityUtils.currentRestaurantId(), categoryId, pageable)
                .map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public ProductResponse getMine(Long id) {
        return toResponse(findScoped(id));
    }

    @Transactional
    public ProductResponse createMine(ProductRequest request) {
        Long restaurantId = SecurityUtils.currentRestaurantId();
        validateCategoryBelongsToTenant(request.categoryId(), restaurantId);

        Product product = Product.builder()
                .restaurantId(restaurantId)
                .categoryId(request.categoryId())
                .name(request.name().trim())
                .description(request.description())
                .price(request.price())
                .imageUrl(signedUrlService.toStoredValue(request.imageUrl()))
                .available(request.available() == null || request.available())
                .position(request.position() != null ? request.position() : 0)
                .costPrice(request.costPrice() != null ? request.costPrice() : java.math.BigDecimal.ZERO)
                .stockQuantity(request.stockQuantity() != null ? request.stockQuantity() : 0)
                .lowStockThreshold(request.lowStockThreshold() != null ? request.lowStockThreshold() : 5)
                .trackStock(request.trackStock() != null && request.trackStock())
                .build();
        return toResponse(productRepository.save(product));
    }

    @Transactional
    public ProductResponse updateMine(Long id, ProductRequest request) {
        Product product = findScoped(id);
        product.requireRegularProduct();
        validateCategoryBelongsToTenant(request.categoryId(), product.getRestaurantId());

        product.setCategoryId(request.categoryId());
        product.setName(request.name().trim());
        if (request.description() != null) product.setDescription(request.description());
        if (product.getPrice().compareTo(request.price()) != 0) {
            audit.record("Cambio de precio", "Producto", id,
                    product.getPrice() + " → " + request.price() + " COP");
        }
        product.setPrice(request.price());
        if (request.imageUrl() != null) product.setImageUrl(signedUrlService.toStoredValue(request.imageUrl()));
        if (request.available() != null) product.setAvailable(request.available());
        if (request.position() != null) product.setPosition(request.position());
        if (request.costPrice() != null) product.setCostPrice(request.costPrice());
        if (request.stockQuantity() != null) product.setStockQuantity(request.stockQuantity());
        if (request.lowStockThreshold() != null) product.setLowStockThreshold(request.lowStockThreshold());
        if (request.trackStock() != null) product.setTrackStock(request.trackStock());
        return toResponse(productRepository.save(product));
    }

    @Transactional
    public void deleteMine(Long id) {
        Product product = findScoped(id);
        product.requireRegularProduct();
        productRepository.delete(product);
    }

    // ------------------------------------------------------------------
    // Consultas explícitas por tenant (sin SecurityUtils).
    // Puerta de acceso para orders/publicmenu/categories: evita que otros
    // módulos toquen ProductRepository directamente.
    // ------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Product getByIdAndRestaurantIdOrThrow(Long id, Long restaurantId) {
        return productRepository.findByIdAndRestaurantId(id, restaurantId)
                .orElseThrow(() -> new ResourceNotFoundException("Producto no encontrado"));
    }

    @Transactional(readOnly = true)
    public java.util.List<Product> findPublicMenuProductsByRestaurantId(Long restaurantId) {
        return productRepository.findPublicMenuProductsByRestaurantId(restaurantId);
    }

    /** Ajuste manual a una existencia absoluta (reposición o conteo). */
    @Transactional
    public ProductResponse setStockMine(Long productId, int newQuantity, MovementReason reason) {
        Product product = findScoped(productId);
        product.requireRegularProduct();
        int delta = newQuantity - product.getStockQuantity();
        product.setStockQuantity(newQuantity);
        Product saved = productRepository.save(product);
        inventoryService.record(product.getRestaurantId(), productId, delta, reason, null);
        return toResponse(saved);
    }

    /** Alerta: productos que rastrean stock y están en o bajo el umbral. */
    @Transactional(readOnly = true)
    public java.util.List<ProductResponse> findLowStockMine() {        Long restaurantId = SecurityUtils.currentRestaurantId();
        return productRepository.findByRestaurantIdOrderByPositionAsc(
                        restaurantId, org.springframework.data.domain.Pageable.unpaged())
                .stream()
                .filter(p -> p.isTrackStock() && p.getStockQuantity() <= p.getLowStockThreshold())
                .map(this::toResponse)
                .toList();
    }

    // ------------------------------------------------------------------
    // Recetas: delegan en ProductRecipeService (misma API pública).
    // ------------------------------------------------------------------

    /** Reemplaza la receta del plato (lista vacía = quitar receta). */
    @Transactional
    public java.util.List<com.menusaas.inventory.entity.RecipeItem> setRecipeMine(
            Long productId, java.util.List<com.menusaas.inventory.dto.RecipeLineRequest> lines) {
        return recipeService.setRecipeMine(productId, lines);
    }

    /** ¿Se puede vender esta cantidad? (con o sin receta). */
    @Transactional(readOnly = true)
    public boolean canFulfill(Long productId, Long restaurantId, int quantity) {
        Product item = getByIdAndRestaurantIdOrThrow(productId, restaurantId);
        if (item.getPromotionType() == null) return recipeService.canFulfill(productId, restaurantId, quantity);
        return productRepository.isVisibleByRestaurantId(restaurantId, productId)
                && item.getComponents().entrySet().stream().allMatch(line ->
                        recipeService.canFulfill(line.getKey(), restaurantId, units(quantity, line.getValue())));

    }

    /** Descuento por pedido: con receta descuenta ingredientes, sin receta stock propio. */
    @Transactional
    public void deductForOrder(Long productId, Long restaurantId, int quantity, Long orderId) {
        Product item = getByIdAndRestaurantIdOrThrow(productId, restaurantId);
        if (item.getPromotionType() == null) {
            recipeService.deductForOrder(productId, restaurantId, quantity, orderId);
            return;
        }
        item.getComponents().forEach((id, count) ->
                recipeService.deductForOrder(id, restaurantId, units(quantity, count), orderId));
    }

    /** Devolución al cancelar: espejo de deductForOrder. */
    @Transactional
    public void restoreForOrder(Long productId, Long restaurantId, int quantity, Long orderId) {
        Product item = getByIdAndRestaurantIdOrThrow(productId, restaurantId);
        if (item.getPromotionType() == null) {
            recipeService.restoreForOrder(productId, restaurantId, quantity, orderId);
            return;
        }
        item.getComponents().forEach((id, count) ->
                recipeService.restoreForOrder(id, restaurantId, units(quantity, count), orderId));
    }

    /** Receta del plato con nombres (para el editor). */
    @Transactional(readOnly = true)
    public java.util.List<com.menusaas.inventory.dto.RecipeItemResponse> getRecipeMine(Long productId) {
        return recipeService.getRecipeMine(productId);
    }

    private int units(int ordered, int componentQuantity) {
        if ((long) ordered * componentQuantity > Integer.MAX_VALUE) {
            throw new com.menusaas.shared.api.BadRequestException("La cantidad solicitada es demasiado grande");
        }
        return ordered * componentQuantity;
    }

    private Product findScoped(Long id) {
        return productRepository.findByIdAndRestaurantId(id, SecurityUtils.currentRestaurantId())
                .orElseThrow(() -> new ResourceNotFoundException("Producto no encontrado"));
    }

    /**
     * Si trae categoría, debe pertenecer al mismo tenant (evita mover
     * productos entre restaurantes mediante categoryId). Null = sin categoría.
     * Se resuelve vía CategoryService para no tocar su repositorio.
     */
    private void validateCategoryBelongsToTenant(Long categoryId, Long restaurantId) {
        if (categoryId == null) {
            return;
        }
        categoryService.requireInRestaurant(categoryId, restaurantId);
    }

    private ProductResponse toResponse(Product p) {
        return ProductResponse.from(p, signedUrlService.toSignedUrlOrNull(p.getImageUrl()));
    }
}
