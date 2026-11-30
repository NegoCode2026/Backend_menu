package com.menusaas.orders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.menusaas.BaseIntegrationTest;
import com.menusaas.TestHttp;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ciclo de vida completo de pedidos: creación desde el menú público (sin
 * autenticación), validaciones (producto inexistente / no disponible / slug
 * desconocido / items vacíos), gestión por el restaurante (listado por estado,
 * detalle, cambio de estado) y aislamiento entre tenants.
 *
 * El restaurante demo "fritomix" (restaurant 1, products 1-8) lo siembra Flyway.
 */
class OrdersIT extends BaseIntegrationTest {

    @Autowired
    TestRestTemplate rest;

    @Autowired
    ObjectMapper objectMapper;

    @Test
    void publicOrder_validations_andLifecycle() throws Exception {
        // Pedido público válido contra el restaurante demo
        ResponseEntity<JsonNode> created = postPublicOrder("fritomix", Map.of(
                "customerName", "Cliente Demo",
                "customerPhone", "3001234567",
                "tableNumber", "Mesa 4",
                "deliveryAddress", "Av. Siempre Viva 742",
                "notes", "Sin cebolla",
                "items", List.of(
                        Map.of("productId", 1, "quantity", 2, "notes", "Salsa extra"),
                        Map.of("productId", 4, "quantity", 1)
                )
        ));
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        JsonNode data = created.getBody().get("data");
        assertThat(data.get("orderNumber").asText()).startsWith("FRIT-");
        assertThat(data.get("status").asText()).isEqualTo("PENDING");
        assertThat(data.get("orderType").asText()).isEqualTo("DINE_IN");
        assertThat(data.get("deliveryAddress").asText()).isEqualTo("Av. Siempre Viva 742");
        assertThat(data.get("totalAmount").asDouble()).isEqualTo(62000.0);
        assertThat(data.get("items")).hasSize(2);
        assertThat(data.get("items").get(0).get("productName").asText()).isEqualTo("Hamburguesa Especial");
        assertThat(data.get("items").get(0).get("subtotal").asDouble()).isEqualTo(36000.0);
        assertThat(data.get("customerName").asText()).isEqualTo("Cliente Demo");
        assertThat(data.get("timeline")).hasSize(1);
        assertThat(data.get("timeline").get(0).get("toStatus").asText()).isEqualTo("PENDING");

        // Producto inexistente → 400
        ResponseEntity<JsonNode> badProduct = postPublicOrder("fritomix", Map.of(
                "customerName", "C",
                "items", List.of(Map.of("productId", 99999, "quantity", 1))
        ));
        assertThat(badProduct.getStatusCode().value()).isEqualTo(400);

        // Slug desconocido → 404
        ResponseEntity<JsonNode> badSlug = postPublicOrder("no-existe", Map.of(
                "customerName", "C",
                "items", List.of(Map.of("productId", 1, "quantity", 1))
        ));
        assertThat(badSlug.getStatusCode().value()).isEqualTo(404);

        // Items vacíos → 400 (validación)
        ResponseEntity<JsonNode> emptyItems = postPublicOrder("fritomix", Map.of(
                "customerName", "C",
                "items", List.of()
        ));
        assertThat(emptyItems.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void unavailableProduct_isRejected() throws Exception {
        TestHttp.Session session = TestHttp.register(rest, objectMapper,
                "Orders User", "orders-user@test.com", "orders-user");

        // Crear categoría y producto, luego marcarlo como NO disponible
        ResponseEntity<JsonNode> category = rest.exchange("/api/categories", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of("name", "Papas", "position", 1, "active", true), session),
                JsonNode.class);
        long categoryId = category.getBody().get("data").get("id").asLong();

        ResponseEntity<JsonNode> product = rest.exchange("/api/products", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of(
                        "categoryId", categoryId,
                        "name", "Papas Francesas",
                        "price", 8000,
                        "available", true,
                        "position", 1), session),
                JsonNode.class);
        long productId = product.getBody().get("data").get("id").asLong();

        ResponseEntity<JsonNode> unavailable = rest.exchange("/api/products/" + productId, HttpMethod.PUT,
                TestHttp.body(objectMapper, Map.of(
                        "categoryId", categoryId,
                        "name", "Papas Francesas",
                        "price", 8000,
                        "available", false), session),
                JsonNode.class);
        assertThat(unavailable.getStatusCode().is2xxSuccessful()).isTrue();

        ResponseEntity<JsonNode> order = postPublicOrder("orders-user", Map.of(
                "customerName", "C",
                "items", List.of(Map.of("productId", productId, "quantity", 1))
        ));
        assertThat(order.getStatusCode().value()).isEqualTo(400);
        assertThat(order.getBody().toString()).contains("no se encuentra disponible");
    }

    @Test
    void tenantOrderManagement_isolationAndStatusTransitions() throws Exception {
        TestHttp.Session owner = TestHttp.register(rest, objectMapper,
                "Orders Owner", "orders-owner@test.com", "orders-owner");
        TestHttp.Session other = TestHttp.register(rest, objectMapper,
                "Orders Other", "orders-other@test.com", "orders-other");

        // Crear producto propio y recibir un pedido público sobre él
        ResponseEntity<JsonNode> category = rest.exchange("/api/categories", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of("name", "Bebidas", "position", 1, "active", true), owner),
                JsonNode.class);
        long categoryId = category.getBody().get("data").get("id").asLong();

        ResponseEntity<JsonNode> product = rest.exchange("/api/products", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of(
                        "categoryId", categoryId,
                        "name", "Limonada",
                        "price", 5000,
                        "available", true), owner),
                JsonNode.class);
        long productId = product.getBody().get("data").get("id").asLong();

        ResponseEntity<JsonNode> placed = postPublicOrder("orders-owner", Map.of(
                "customerName", "Cliente",
                "items", List.of(Map.of("productId", productId, "quantity", 3))
        ));
        assertThat(placed.getStatusCode().value()).isEqualTo(201);
        long orderId = placed.getBody().get("data").get("id").asLong();
        assertThat(placed.getBody().get("data").get("totalAmount").asDouble()).isEqualTo(15000.0);

        // Listado sin filtro y filtrado por estado
        ResponseEntity<JsonNode> list = rest.exchange("/api/orders", HttpMethod.GET, owner.get(), JsonNode.class);
        assertThat(list.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(list.getBody().get("data")).hasSize(1);

        ResponseEntity<JsonNode> filtered = rest.exchange("/api/orders?status=PENDING", HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(filtered.getBody().get("data")).hasSize(1);

        ResponseEntity<JsonNode> filteredNone = rest.exchange("/api/orders?status=DELIVERED", HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(filteredNone.getBody().get("data")).hasSize(0);

        // Detalle propio → 200; ajeno → 404; inexistente → 404
        ResponseEntity<JsonNode> mine = rest.exchange("/api/orders/" + orderId, HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(mine.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(mine.getBody().get("data").get("id").asLong()).isEqualTo(orderId);

        ResponseEntity<JsonNode> others = rest.exchange("/api/orders/" + orderId, HttpMethod.GET,
                other.get(), JsonNode.class);
        assertThat(others.getStatusCode().value()).isEqualTo(404);

        ResponseEntity<JsonNode> missing = rest.exchange("/api/orders/99999", HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(missing.getStatusCode().value()).isEqualTo(404);

        // Máquina de transiciones: PENDING → CONFIRMED → IN_PREPARATION → READY → DELIVERED.
        // Saltos inválidos (PENDING → DELIVERED) y modificaciones de estados terminales → 400.
        ResponseEntity<JsonNode> confirmed = rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "CONFIRMED"), owner), JsonNode.class);
        assertThat(confirmed.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(confirmed.getBody().get("data").get("status").asText()).isEqualTo("CONFIRMED");

        ResponseEntity<JsonNode> skip = rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "DELIVERED"), owner), JsonNode.class);
        assertThat(skip.getStatusCode().value()).isEqualTo(400);

        ResponseEntity<JsonNode> inPreparation = rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "IN_PREPARATION"), owner), JsonNode.class);
        assertThat(inPreparation.getStatusCode().is2xxSuccessful()).isTrue();

        ResponseEntity<JsonNode> ready = rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "READY"), owner), JsonNode.class);
        assertThat(ready.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(ready.getBody().get("data").get("readyAt").isNull()).isFalse();

        ResponseEntity<JsonNode> delivered = rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "DELIVERED"), owner), JsonNode.class);
        assertThat(delivered.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(delivered.getBody().get("data").get("status").asText()).isEqualTo("DELIVERED");
        assertThat(delivered.getBody().get("data").get("deliveredAt").isNull()).isFalse();
        assertThat(delivered.getBody().get("data").get("timeline")).hasSize(5);

        ResponseEntity<JsonNode> reDelivered = rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "PENDING"), owner), JsonNode.class);
        assertThat(reDelivered.getStatusCode().value()).isEqualTo(400);

        // Cambiar estado de pedido ajeno → 404
        ResponseEntity<JsonNode> statusOthers = rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "CANCELLED"), other), JsonNode.class);
        assertThat(statusOthers.getStatusCode().value()).isEqualTo(404);

        // Pedido cancelado ya no se puede modificar
        ResponseEntity<JsonNode> secondOrder = postPublicOrder("orders-owner", Map.of(
                "customerName", "Cliente 2",
                "items", List.of(Map.of("productId", productId, "quantity", 1))
        ));
        long secondId = secondOrder.getBody().get("data").get("id").asLong();

        ResponseEntity<JsonNode> cancelled = rest.exchange("/api/orders/" + secondId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "CANCELLED"), owner), JsonNode.class);
        assertThat(cancelled.getStatusCode().is2xxSuccessful()).isTrue();

        ResponseEntity<JsonNode> afterCancel = rest.exchange("/api/orders/" + secondId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "PENDING"), owner), JsonNode.class);
        assertThat(afterCancel.getStatusCode().value()).isEqualTo(400);
    }

    /**
     * Flujo de caja: un pedido ENTREGADO sin cobrar aparece en la lista de
     * "Pendientes de cobro" (con sus platos); al registrar el pago deja de
     * aparecer y suma al efectivo esperado del día.
     */
    @Test
    void cashToday_listsUnpaidDeliveredOrders_andPaymentClosesThem() throws Exception {
        TestHttp.Session owner = TestHttp.register(rest, objectMapper,
                "Cash Flow Owner", "cash-flow-owner@test.com", "cash-flow-owner");

        long productId = createProduct(owner, "Huevos con tostada", 12000);
        ResponseEntity<JsonNode> created = rest.exchange("/api/orders", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of(
                        "tableNumber", "3",
                        "orderType", "DINE_IN",
                        "items", List.of(Map.of("productId", productId, "quantity", 2))
                ), owner), JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long orderId = created.getBody().get("data").get("id").asLong();

        // Se sirve a la mesa: PENDING → CONFIRMED → IN_PREPARATION → READY → DELIVERED
        for (String status : List.of("CONFIRMED", "IN_PREPARATION", "READY", "DELIVERED")) {
            ResponseEntity<JsonNode> step = rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                    TestHttp.body(objectMapper, Map.of("status", status), owner), JsonNode.class);
            assertThat(step.getStatusCode().is2xxSuccessful()).as("status=%s", status).isTrue();
        }

        // Caja: sigue sin cobrarse → lista con sus platos y no suma al esperado
        ResponseEntity<JsonNode> today = rest.exchange("/api/cash/today", HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(today.getStatusCode().is2xxSuccessful()).isTrue();
        JsonNode todayData = today.getBody().get("data");
        assertThat(todayData.get("unpaidDelivered").asLong()).isEqualTo(1);
        JsonNode unpaid = todayData.get("unpaidOrders");
        assertThat(unpaid).hasSize(1);
        assertThat(unpaid.get(0).get("id").asLong()).isEqualTo(orderId);
        assertThat(unpaid.get(0).get("tableNumber").asText()).isEqualTo("3");
        assertThat(unpaid.get(0).get("paymentMethod").isNull()).isTrue();
        assertThat(unpaid.get(0).get("items")).hasSize(1);
        assertThat(unpaid.get(0).get("items").get(0).get("productName").asText())
                .isEqualTo("Huevos con tostada");
        assertThat(todayData.get("expectedCash").asDouble()).isEqualTo(0.0);

        // La mesa paga en efectivo → se registra el cobro
        ResponseEntity<JsonNode> paid = rest.exchange("/api/orders/" + orderId + "/pay", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of("paymentMethod", "CASH"), owner), JsonNode.class);
        assertThat(paid.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(paid.getBody().get("data").get("paidAt").isNull()).isFalse();
        assertThat(paid.getBody().get("data").get("paymentMethod").asText()).isEqualTo("CASH");

        // Ya no está pendiente y el efectivo esperado del día lo incluye
        ResponseEntity<JsonNode> after = rest.exchange("/api/cash/today", HttpMethod.GET,
                owner.get(), JsonNode.class);
        JsonNode afterData = after.getBody().get("data");
        assertThat(afterData.get("unpaidDelivered").asLong()).isZero();
        assertThat(afterData.get("unpaidOrders")).isEmpty();
        assertThat(afterData.get("expectedCash").asDouble()).isEqualTo(24000.0);
        // Historial de cobros: qué se cobró y por cuánto
        JsonNode paidOrders = afterData.get("paidOrders");
        assertThat(paidOrders).hasSize(1);
        assertThat(paidOrders.get(0).get("id").asLong()).isEqualTo(orderId);
        assertThat(paidOrders.get(0).get("paymentMethod").asText()).isEqualTo("CASH");
        assertThat(paidOrders.get(0).get("paidAt").isNull()).isFalse();
        assertThat(paidOrders.get(0).get("totalAmount").asDouble()).isEqualTo(24000.0);

        // Notificar por WhatsApp (desactivado en tests → false, pero responde 200)
        ResponseEntity<JsonNode> notified = rest.exchange("/api/orders/" + orderId + "/notify-whatsapp", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of(), owner), JsonNode.class);
        assertThat(notified.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(notified.getBody().get("data").asBoolean()).isFalse();

        // Un pedido que aún no se sirve no aparece pendiente de cobro
        ResponseEntity<JsonNode> kitchen = postPublicOrder("cash-flow-owner", Map.of(
                "customerName", "Cliente",
                "items", List.of(Map.of("productId", productId, "quantity", 1))
        ));
        assertThat(kitchen.getStatusCode().value()).isEqualTo(201);
        ResponseEntity<JsonNode> third = rest.exchange("/api/cash/today", HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(third.getBody().get("data").get("unpaidDelivered").asLong()).isZero();
        assertThat(third.getBody().get("data").get("unpaidOrders")).isEmpty();
    }

    /**
     * Un plato se puede crear solo con nombre y precio: sin descripción,
     * sin foto y sin categoría (queda "sin categoría").
     */
    @Test
    void product_canBeCreatedBare() throws Exception {
        TestHttp.Session owner = TestHttp.register(rest, objectMapper,
                "Bare Product Owner", "bare-product@test.com", "bare-product");

        ResponseEntity<JsonNode> created = rest.exchange("/api/products", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of(
                        "name", "Plato Simple",
                        "price", 15000,
                        "available", true), owner), JsonNode.class);

        assertThat(created.getStatusCode().value()).isEqualTo(201);
        JsonNode data = created.getBody().get("data");
        assertThat(data.get("name").asText()).isEqualTo("Plato Simple");
        assertThat(data.path("categoryId").isNull()).isTrue();
    }

    /**
     * La mesa del QR debe existir: con mesas registradas, un pedido público
     * a una mesa fantasma (?mesa=2000) se rechaza; a una real pasa.
     */
    @Test
    void publicOrder_unknownTable_isRejected() throws Exception {
        TestHttp.Session owner = TestHttp.register(rest, objectMapper,
                "Table Guard Owner", "table-guard@test.com", "table-guard");
        long productId = createProduct(owner, "Plato Mesa", 8000);
        for (String num : List.of("01", "02")) {
            ResponseEntity<JsonNode> t = rest.exchange("/api/tables", HttpMethod.POST,
                    TestHttp.body(objectMapper, Map.of("number", num, "seats", 4), owner), JsonNode.class);
            assertThat(t.getStatusCode().value()).isEqualTo(201);
        }

        // El menú público expone las mesas registradas
        ResponseEntity<JsonNode> menu = rest.getForEntity("/api/public/menu/table-guard", JsonNode.class);
        assertThat(menu.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(menu.getBody().get("data").get("tables").toString()).contains("01", "02");

        // Mesa fantasma → 400
        ResponseEntity<JsonNode> ghost = postPublicOrder("table-guard", Map.of(
                "customerName", "Mesa 2000",
                "tableNumber", "Mesa 2000",
                "orderType", "DINE_IN",
                "items", List.of(Map.of("productId", productId, "quantity", 1))));
        assertThat(ghost.getStatusCode().value()).isEqualTo(400);

        // Mesa real (con o sin prefijo) → 201
        ResponseEntity<JsonNode> ok1 = postPublicOrder("table-guard", Map.of(
                "customerName", "Mesa 02",
                "tableNumber", "Mesa 02",
                "orderType", "DINE_IN",
                "items", List.of(Map.of("productId", productId, "quantity", 1))));
        assertThat(ok1.getStatusCode().value()).isEqualTo(201);

        ResponseEntity<JsonNode> ok2 = postPublicOrder("table-guard", Map.of(
                "customerName", "Mesa 1",
                "tableNumber", "1",
                "orderType", "DINE_IN",
                "items", List.of(Map.of("productId", productId, "quantity", 1))));
        assertThat(ok2.getStatusCode().value()).isEqualTo(201);
        assertThat(ok2.getBody().get("data").get("tableNumber").asText()).isEqualTo("1");
    }

    @Test
    void manualOrder_canUseTableWithoutCustomerName() throws Exception {
        TestHttp.Session owner = TestHttp.register(rest, objectMapper,
                "Manual Without Name", "manual-without-name@test.com", "manual-without-name");

        long productId = createProduct(owner, "Arepa Para Mesa", 9000);
        ResponseEntity<JsonNode> created = rest.exchange("/api/orders", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of(
                        "tableNumber", "12",
                        "orderType", "DINE_IN",
                        "items", List.of(Map.of("productId", productId, "quantity", 1))
                ), owner), JsonNode.class);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().get("data").get("tableNumber").asText()).isEqualTo("12");
        assertThat(created.getBody().get("data").get("customerName").asText()).isEqualTo("12");
    }

    @Test
    void tenantOrderManagement_createEditStatsAndTimeline() throws Exception {
        TestHttp.Session owner = TestHttp.register(rest, objectMapper,
                "Admin Orders", "admin-orders@test.com", "admin-orders");

        long productId = createProduct(owner, "Arepa Rellena", 10000);

        // Create manual por el restaurante (teléfono/presencial) → 201
        ResponseEntity<JsonNode> created = rest.exchange("/api/orders", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of(
                        "customerName", "Cliente Telefónico",
                        "customerPhone", "3155558877",
                        "tableNumber", "Domicilio",
                        "deliveryAddress", "Calle 93 # 14-20, Zona Gourmet, Bogotá",
                        "orderType", "DELIVERY",
                        "items", List.of(Map.of("productId", productId, "quantity", 2))
                ), owner), JsonNode.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        JsonNode data = created.getBody().get("data");
        long orderId = data.get("id").asLong();
        assertThat(data.get("orderNumber").asText()).startsWith("ADMI-");
        assertThat(data.get("orderType").asText()).isEqualTo("DELIVERY");
        assertThat(data.get("deliveryAddress").asText()).isEqualTo("Calle 93 # 14-20, Zona Gourmet, Bogotá");
        assertThat(data.get("totalAmount").asDouble()).isEqualTo(20000.0);
        assertThat(data.get("timeline")).hasSize(1);

        // Edición: cambia datos (incluida la dirección) e ítems recalculando el total
        ResponseEntity<JsonNode> edited = rest.exchange("/api/orders/" + orderId, HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of(
                        "customerName", "Cliente Editado",
                        "tableNumber", "Mesa 9",
                        "deliveryAddress", "Cra 7 # 71-52, Chapinero",
                        "items", List.of(Map.of("productId", productId, "quantity", 3))
                ), owner), JsonNode.class);
        assertThat(edited.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(edited.getBody().get("data").get("customerName").asText()).isEqualTo("Cliente Editado");
        assertThat(edited.getBody().get("data").get("tableNumber").asText()).isEqualTo("Mesa 9");
        assertThat(edited.getBody().get("data").get("deliveryAddress").asText()).isEqualTo("Cra 7 # 71-52, Chapinero");
        assertThat(edited.getBody().get("data").get("totalAmount").asDouble()).isEqualTo(30000.0);
        assertThat(edited.getBody().get("data").get("items")).hasSize(1);

        // Items vacíos → 400
        ResponseEntity<JsonNode> emptyEdit = rest.exchange("/api/orders/" + orderId, HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("items", List.of()), owner), JsonNode.class);
        assertThat(emptyEdit.getStatusCode().value()).isEqualTo(400);

        // Filtro "since": con el pasaso 1 hora trae el pedido; con el futuro no trae nada
        String past = java.time.Instant.now().minusSeconds(3600).toString();
        ResponseEntity<JsonNode> since = rest.exchange("/api/orders?since=" + past, HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(since.getBody().get("data")).hasSize(1);

        String future = java.time.Instant.now().plusSeconds(3600).toString();
        ResponseEntity<JsonNode> sinceFuture = rest.exchange("/api/orders?since=" + future, HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(sinceFuture.getBody().get("data")).isEmpty();

        // Paginación: page/size devuelven el pedido
        ResponseEntity<JsonNode> paged = rest.exchange("/api/orders?page=0&size=1", HttpMethod.GET,
                owner.get(), JsonNode.class);
        assertThat(paged.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(paged.getBody().get("data")).hasSize(1);

        // Cancelado → ya no se puede editar
        rest.exchange("/api/orders/" + orderId + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status", "CANCELLED"), owner), JsonNode.class);
        ResponseEntity<JsonNode> editCancelled = rest.exchange("/api/orders/" + orderId, HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("customerName", "Nope"), owner), JsonNode.class);
        assertThat(editCancelled.getStatusCode().value()).isEqualTo(400);

        // Aislamiento: editar pedido ajeno → 404
        TestHttp.Session other = TestHttp.register(rest, objectMapper,
                "Admin Orders Other", "admin-orders-other@test.com", "admin-orders-other");
        ResponseEntity<JsonNode> editOther = rest.exchange("/api/orders/" + orderId, HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("customerName", "Hack"), other), JsonNode.class);
        assertThat(editOther.getStatusCode().value()).isEqualTo(404);
    }

    @Autowired
    org.springframework.jdbc.core.JdbcTemplate sql;

    @Test
    void yesterdayOrderIsPayableOnceAndClosingRetainsTheOriginal() throws Exception {
        var owner = TestHttp.register(rest, objectMapper, "Turno", "turno-caja@test.com", "turno-caja");
        long product = createProduct(owner, "Plato", 12000);
        var created = postPublicOrder("turno-caja", Map.of("customerName", "Mesa 5",
                "items", List.of(Map.of("productId", product, "quantity", 1))));
        long id = created.getBody().at("/data/id").asLong();
        for (String status : List.of("CONFIRMED", "IN_PREPARATION", "READY", "DELIVERED")) {
            var updated = rest.exchange("/api/orders/" + id + "/status", HttpMethod.PATCH,
                    TestHttp.body(objectMapper, Map.of("status", status), owner), JsonNode.class);
            assertThat(updated.getStatusCode().value()).isEqualTo(200);
        }
        sql.update("update orders set created_at = now() - interval '2 days' where id = ?", id);
        var before = rest.exchange("/api/cash/today", HttpMethod.GET, owner.get(), JsonNode.class);
        assertThat(before.getBody().at("/data/unpaidDelivered").asLong()).isEqualTo(1);
        var cash = TestHttp.body(objectMapper, Map.of("paymentMethod", "CASH"), owner);
        String payUrl = "/api/orders/" + id + "/pay";
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> rest.postForEntity(payUrl, cash, JsonNode.class));
            var second = pool.submit(() -> rest.postForEntity(payUrl, cash, JsonNode.class));
            var a = first.get(20, TimeUnit.SECONDS);
            var b = second.get(20, TimeUnit.SECONDS);
            assertThat(a.getStatusCode().value()).isEqualTo(200);
            assertThat(b.getStatusCode().value()).isEqualTo(200);
            assertThat(a.getBody().at("/data/paidAt").asText()).isEqualTo(b.getBody().at("/data/paidAt").asText());
        } finally { pool.shutdownNow(); }
        assertThat(rest.postForEntity(payUrl, TestHttp.body(objectMapper,
                Map.of("paymentMethod", "CARD"), owner), JsonNode.class).getStatusCode().value()).isEqualTo(409);
        var close = rest.postForEntity("/api/cash/close", TestHttp.body(objectMapper,
                Map.of("countedCash", 12000), owner), JsonNode.class);
        assertThat(close.getBody().at("/data/expectedCash").asInt()).isEqualTo(12000);
        long closing = close.getBody().at("/data/id").asLong();
        var corrected = rest.postForEntity("/api/cash/close", TestHttp.body(objectMapper,
                Map.of("countedCash", 11900, "notes", "Segundo conteo"), owner), JsonNode.class);
        assertThat(corrected.getBody().at("/data/difference").asInt()).isEqualTo(-100);
        assertThat(sql.queryForObject("select (previous_count->>'counted_cash')::numeric::int from cash_closing_revisions where closing_id = ?", Integer.class, closing)).isEqualTo(12000);
    }

    @Test
    void inventoryAdviceScopesSharedRecipesToTheRestaurant() throws Exception {
        var owner = TestHttp.register(rest, objectMapper, "Chef", "chef-capacity@test.com", "chef-capacity");
        var other = TestHttp.register(rest, objectMapper, "Otro", "other-capacity@test.com", "other-capacity");
        long product = createProduct(owner, "Pollo", 12000);
        var ingredient = rest.postForEntity("/api/inventory/ingredients", TestHttp.body(objectMapper,
                Map.of("name","Pollo crudo","unit","g","stockQuantity",1500),owner),JsonNode.class);
        long ingredientId = ingredient.getBody().at("/data/id").asLong();
        var recipe = rest.exchange("/api/products/" + product + "/recipe",HttpMethod.PUT,TestHttp.body(objectMapper,
                List.of(Map.of("ingredientId",ingredientId,"quantity",250)),owner),JsonNode.class);
        assertThat(recipe.getStatusCode().value()).isEqualTo(200);
        String url = "/api/inventory/recipe-capacities";
        var result = rest.exchange(url,HttpMethod.GET,owner.get(),JsonNode.class);
        assertThat(result.getBody().at("/data/0/servings").asInt()).isEqualTo(6);
        assertThat(rest.exchange(url,HttpMethod.GET,other.get(),JsonNode.class).getBody().get("data")).isEmpty();
    }

    @Test
    void publicCheckoutRespectsPricesAndReplaysOnlyTheSameBasket() throws Exception {
        var owner = TestHttp.register(rest, objectMapper, "Checkout", "checkout-retry@test.com", "checkout-retry");
        long id = createProduct(owner, "Almuerzo", 12000);
        var body = new java.util.HashMap<String, Object>();
        body.put("customerName", "Mesa 4");
        body.put("requestId", java.util.UUID.randomUUID().toString());
        body.put("items", List.of(Map.of("productId", id, "quantity", 1)));
        body.put("discountAmount", 1000);
        assertThat(postPublicOrder("checkout-retry", body).getStatusCode().value()).isEqualTo(400);
        body.remove("discountAmount");
        var first = postPublicOrder("checkout-retry", body);
        var retry = postPublicOrder("checkout-retry", body);
        assertThat(first.getStatusCode().value()).isEqualTo(201);
        assertThat(retry.getBody().at("/data/id")).isEqualTo(first.getBody().at("/data/id"));
        body.put("items", List.of(Map.of("productId", id, "quantity", 2)));
        assertThat(postPublicOrder("checkout-retry", body).getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void sixSimultaneousRetriesChargeStockOnlyOnce() throws Exception {
        assertLastPortionRace("last-portion-retry", true);
    }

    @Test
    void sixIndependentOrdersCompeteForTheLastPortion() throws Exception {
        assertLastPortionRace("last-portion-sale", false);
    }

    private void assertLastPortionRace(String slug, boolean replay) throws Exception {
        var owner = TestHttp.register(rest, objectMapper, "Cocina", slug + "@test.com", slug);
        long product = createProduct(owner, "Última porción", 12000);
        sql.update("update products set track_stock = true, stock_quantity = 1 where id = ?", product);
        int clients = 6;
        String key = UUID.randomUUID().toString();
        var ready = new CountDownLatch(clients);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(clients);
        List<Future<ResponseEntity<JsonNode>>> requests = new ArrayList<>();
        try {
            for (int i = 0; i < clients; i++) {
                var body = Map.<String, Object>of("customerName", "Cliente",
                        "requestId", replay ? key : UUID.randomUUID().toString(),
                        "items", List.of(Map.of("productId", product, "quantity", 1)));
                requests.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Tiempo de espera");
                    return postPublicOrder(slug, body);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Long> accepted = new ArrayList<>();
            for (var request : requests) {
                var response = request.get(20, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 201) {
                    accepted.add(response.getBody().at("/data/id").longValue());
                } else {
                    assertThat(response.getStatusCode().value()).isEqualTo(400);
                }
            }
            assertThat(accepted).hasSize(replay ? clients : 1);
            assertThat(accepted.stream().distinct().toList()).hasSize(1);
            assertThat(sql.queryForObject("select count(*) from orders where restaurant_id = (select restaurant_id from products where id = ?)", Integer.class, product)).isOne();
            assertThat(sql.queryForObject("select stock_quantity from products where id = ?", Integer.class, product)).isZero();
            assertThat(sql.queryForObject("select count(*) from stock_movements where product_id = ? and quantity = -1", Integer.class, product)).isOne();
            assertThat(sql.queryForObject("select count(*) from order_status_history where order_id = ?", Integer.class, accepted.getFirst())).isOne();
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void publicOrders_concurrentCreation_hasUniqueNumbers() throws Exception {
        // Crear restaurante con producto y lanzar 2 pedidos concurrentes: el lock
        // pesimista en la fila del restaurante serializa el consecutivo.
        TestHttp.Session owner = TestHttp.register(rest, objectMapper,
                "Concurrent Owner", "concurrent-owner@test.com", "concurrent-orders");
        long productId = createProduct(owner, "Concurrent Burger", 15000);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            pool.submit(() -> postPublicOrder("concurrent-orders",
                    Map.of("customerName", "A", "items", List.of(Map.of("productId", productId, "quantity", 1)))));
            pool.submit(() -> postPublicOrder("concurrent-orders",
                    Map.of("customerName", "B", "items", List.of(Map.of("productId", productId, "quantity", 1)))));
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }

        ResponseEntity<JsonNode> list = rest.exchange("/api/orders", HttpMethod.GET, owner.get(), JsonNode.class);
        assertThat(list.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(list.getBody().get("data")).hasSize(2);

        JsonNode orders = list.getBody().get("data");
        String first = orders.get(0).get("orderNumber").asText();
        String second = orders.get(1).get("orderNumber").asText();
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void publicOrders_rateLimit_returns429() throws Exception {
        // Slug dedicado para no contaminar otros tests: 12 peticiones inválidas
        // (cuerpo vacío) a la creación pública; las últimas deben dar 429.
        ResponseEntity<JsonNode> last = null;
        for (int i = 0; i < 12; i++) {
            last = postPublicOrder("rate-limited", Map.of());
        }
        assertThat(last.getStatusCode().value()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void publicOrder_trackingCode_returnsStatus() {
        // Crear pedido público: la respuesta incluye el código de seguimiento
        ResponseEntity<JsonNode> created = postPublicOrder("fritomix", Map.of(
                "customerName", "Cliente Seguimiento",
                "customerPhone", "3123456789",
                "items", List.of(Map.of("productId", 1, "quantity", 1))
        ));
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        String trackingCode = created.getBody().get("data").get("trackingCode").asText();
        assertThat(trackingCode).isNotBlank();

        // Seguimiento sin autenticación con el código → 200 con el mismo pedido
        ResponseEntity<JsonNode> tracked = rest.getForEntity(
                "/api/public/orders/track/" + trackingCode, JsonNode.class);
        assertThat(created.getHeaders().getCacheControl()).contains("no-store");
        assertThat(tracked.getHeaders().getCacheControl()).contains("no-store");
        assertThat(tracked.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(tracked.getBody().get("data").get("orderNumber").asText())
                .isEqualTo(created.getBody().get("data").get("orderNumber").asText());
        assertThat(tracked.getBody().get("data").get("status").asText()).isEqualTo("PENDING");
        assertThat(tracked.getBody().get("data").get("trackingCode").asText()).isEqualTo(trackingCode);

        // Código desconocido → 404
        ResponseEntity<JsonNode> unknown = rest.getForEntity(
                "/api/public/orders/track/no-existe-el-codigo", JsonNode.class);
        assertThat(unknown.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void comboPublicationOrdersAndRestoresEachComponent() throws Exception {
        var owner = TestHttp.register(rest, objectMapper, "Chef", "chef-combo@test.com", "chef-combo");
        var other = TestHttp.register(rest, objectMapper, "Otro", "otro-combo@test.com", "otro-combo");
        long burger = createProduct(owner, "Burger", 20000);
        long drink = createProduct(owner, "Jugo", 5000);
        sql.update("update products set track_stock = true, stock_quantity = 5 where id = ?", drink);
        long ingredient = sql.queryForObject("insert into ingredients (restaurant_id,name,unit,stock_quantity) select restaurant_id,'Pan','und',4 from products where id=? returning id", Long.class, burger);
        var recipe = rest.exchange("/api/products/" + burger + "/recipe", HttpMethod.PUT,
                TestHttp.body(objectMapper, List.of(Map.of("ingredientId", ingredient, "quantity", 1)), owner), JsonNode.class);
        assertThat(recipe.getStatusCode().value()).isEqualTo(200);
        var lines = List.of(Map.of("productId", burger, "quantity", 1), Map.of("productId", drink, "quantity", 2));
        var payload = Map.of("name","Menú especial", "type","COMBO", "price",25000, "items",lines);
        assertThat(rest.postForEntity("/api/promotions", TestHttp.body(objectMapper, payload, other), JsonNode.class)
                .getStatusCode().value()).isEqualTo(400);
        var response = rest.postForEntity("/api/promotions", TestHttp.body(objectMapper, payload, owner), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        long id = response.getBody().at("/data/id").asLong();
        String menu = "/api/public/menu/chef-combo";
        var category = rest.getForEntity(menu, JsonNode.class).getBody().at("/data/categories/0");
        assertThat(category.get("name").asText()).isEqualTo("Promociones y combos");
        assertThat(category.at("/products/0/promotionType").asText()).isEqualTo("COMBO");
        var basket = Map.<String,Object>of("customerName","Mesa", "items",List.of(Map.of("productId",id,"quantity",2)));
        var purchase = postPublicOrder("chef-combo", basket);
        assertThat(purchase.getStatusCode().value()).isEqualTo(201);
        assertThat(purchase.getBody().at("/data/totalAmount").decimalValue()).isEqualByComparingTo("50000");
        assertThat(sql.queryForObject("select stock_quantity from products where id=?", Integer.class, drink)).isOne();
        assertThat(sql.queryForObject("select stock_quantity from ingredients where id=?", Integer.class, ingredient)).isEqualTo(2);
        assertThat(postPublicOrder("chef-combo", basket).getStatusCode().value()).isEqualTo(400);
        String publication = "/api/promotions/" + id + "/publication";
        assertThat(rest.exchange(publication, HttpMethod.PUT, TestHttp.body(objectMapper, Map.of("active",false), other), JsonNode.class).getStatusCode().value()).isEqualTo(404);
        assertThat(rest.exchange(publication, HttpMethod.PUT, TestHttp.body(objectMapper, Map.of("active",false), owner), JsonNode.class).getStatusCode().value()).isEqualTo(200);
        assertThat(rest.getForEntity(menu, JsonNode.class).getBody().at("/data/categories").toString()).doesNotContain("Menú especial");
        long order = purchase.getBody().at("/data/id").asLong();
        assertThat(rest.exchange("/api/orders/" + order + "/status", HttpMethod.PATCH,
                TestHttp.body(objectMapper, Map.of("status","CANCELLED"), owner), JsonNode.class).getStatusCode().value()).isEqualTo(200);
        assertThat(sql.queryForObject("select stock_quantity from products where id=?", Integer.class, drink)).isEqualTo(5);
        assertThat(sql.queryForObject("select stock_quantity from ingredients where id=?", Integer.class, ingredient)).isEqualTo(4);
        assertThat(postPublicOrder("chef-combo", basket).getStatusCode().value()).isEqualTo(400);
        var single = Map.of("name","Jugo especial","type","OFFER","price",4000,"items",List.of(Map.of("productId",drink,"quantity",1)));
        assertThat(rest.postForEntity("/api/promotions",TestHttp.body(objectMapper,single,owner),JsonNode.class).getStatusCode().value()).isEqualTo(201);
        assertThat(rest.getForEntity(menu, JsonNode.class).getBody().at("/data/categories/0/products/0/promotionType").asText()).isEqualTo("OFFER");
        sql.update("update products set available = false where id=?", drink);
        assertThat(rest.getForEntity(menu,JsonNode.class).getBody().at("/data/categories").toString()).doesNotContain("Jugo especial");
    }

    private long createProduct(TestHttp.Session session, String name, int price) throws Exception {
        ResponseEntity<JsonNode> category = rest.exchange("/api/categories", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of("name", name + " Cat", "position", 1, "active", true), session),
                JsonNode.class);
        long categoryId = category.getBody().get("data").get("id").asLong();

        ResponseEntity<JsonNode> product = rest.exchange("/api/products", HttpMethod.POST,
                TestHttp.body(objectMapper, Map.of(
                        "categoryId", categoryId,
                        "name", name,
                        "price", price,
                        "available", true), session),
                JsonNode.class);
        return product.getBody().get("data").get("id").asLong();
    }

    private ResponseEntity<JsonNode> postPublicOrder(String slug, Map<String, Object> body) {
        HttpEntity<String> entity = new HttpEntity<>(json(body), jsonHeaders());
        return rest.postForEntity("/api/public/orders/" + slug, entity, JsonNode.class);
    }

    private org.springframework.http.HttpHeaders jsonHeaders() {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        return headers;
    }

    private String json(Map<String, Object> body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
