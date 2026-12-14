package com.menusaas.restaurants.repository;

import com.menusaas.restaurants.entity.Restaurant;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface RestaurantRepository extends JpaRepository<Restaurant, Long> {

    Optional<Restaurant> findBySlug(String slug);

    /**
     * Lock pesimista sobre la fila del restaurante: serializa la creación de
     * pedidos por tenant (evita duplicar el consecutivo de order_number).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Restaurant r where r.slug = :slug")
    Optional<Restaurant> findBySlugForUpdate(@Param("slug") String slug);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Restaurant r where r.id = :id")
    Optional<Restaurant> findByIdForUpdate(@Param("id") Long id);

    java.util.List<Restaurant> findByParentRestaurantIdOrderByName(Long parentRestaurantId);

    @Query("""
        select count(b) from Restaurant b, Restaurant root
        where root.id = :home and root.active = true and root.parentRestaurantId is null
          and b.parentRestaurantId = root.id and b.id = :branch and b.active = true
        """)
    long countAccessibleBranches(@Param("home") Long home, @Param("branch") Long branch);

    boolean existsBySlug(String slug);

    long countByActive(boolean active);

    java.util.List<Restaurant> findAllByOrderByIdDesc();

    @Query("""
            select r from Restaurant r
            where (:active is null or r.active = :active)
              and (:search is null or :search = ''
                or lower(r.name) like lower(concat('%', :search, '%'))
                or lower(r.slug) like lower(concat('%', :search, '%')))
            """)
    Page<Restaurant> search(@Param("search") String search,
                            @Param("active") Boolean active,
                            Pageable pageable);
}