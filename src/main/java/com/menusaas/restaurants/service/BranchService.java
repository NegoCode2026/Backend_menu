package com.menusaas.restaurants.service;

import com.menusaas.auth.security.UserPrincipal;
import com.menusaas.restaurants.dto.RestaurantRequest;
import com.menusaas.restaurants.entity.Restaurant;
import com.menusaas.restaurants.repository.RestaurantRepository;
import com.menusaas.shared.api.ConflictException;
import com.menusaas.shared.api.ForbiddenException;
import com.menusaas.shared.security.SecurityUtils;
import com.menusaas.users.entity.Role;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class BranchService {
    private final RestaurantRepository restaurants;

    public record Site(Long id, String name, String slug, String address, boolean open,
                       boolean active, boolean main, boolean selected) {
        static Site from(Restaurant r) {
            return new Site(r.getId(), r.getName(), r.getSlug(), r.getAddress(), r.isOpen(),
                    r.isActive(), r.getParentRestaurantId() == null,
                    r.getId().equals(SecurityUtils.currentRestaurantId()));
        }
    }

    @Transactional(readOnly = true)
    public boolean canAccess(UserPrincipal user, Long branchId) {
        return Role.RESTAURANT_ADMIN.equals(user.getRole()) && user.getHomeRestaurantId() != null
                && restaurants.countAccessibleBranches(user.getHomeRestaurantId(), branchId) == 1;
    }

    @Transactional(readOnly = true)
    public List<Site> list() {
        Long home = SecurityUtils.currentUser().getHomeRestaurantId();
        Restaurant root = restaurants.findById(home).orElseThrow(() -> new ForbiddenException("Sede inválida"));
        List<Site> sites = new ArrayList<>();
        sites.add(Site.from(root));
        if (root.getParentRestaurantId() == null && root.isActive()) {
            restaurants.findByParentRestaurantIdOrderByName(home).stream().map(Site::from).forEach(sites::add);
        }
        return sites;
    }

    @Transactional
    public Site create(RestaurantRequest request) {
        Long home = SecurityUtils.currentUser().getHomeRestaurantId();
        Restaurant root = restaurants.findByIdForUpdate(home)
                .filter(r -> r.isActive() && r.getParentRestaurantId() == null)
                .orElseThrow(() -> new ForbiddenException("Solo la sede principal puede crear sucursales"));
        if (restaurants.existsBySlug(request.slug())) {
            throw new ConflictException("Ya existe una carta con ese enlace");
        }
        Restaurant branch = Restaurant.builder().parentRestaurantId(home)
                .name(request.name().trim()).slug(request.slug()).address(request.address())
                .phone(request.phone()).businessZone(root.getBusinessZone()).open(false).build();
        return Site.from(restaurants.save(branch));
    }
}
