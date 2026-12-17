package com.jeff.inventorymanagement;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class SmokeIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16")
        .withDatabaseName("inventory_db")
        .withUsername("inventory_user")
        .withPassword("inventory_password");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine")
        .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("security.jwt.secret",
            () -> "test-secret-key-that-is-long-enough-for-hs256-tests!");
        registry.add("security.jwt.expiration-seconds", () -> "3600");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RedisConnectionFactory redisConnectionFactory;

    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        adminToken = login("admin@example.com", "Admin@123!");
    }

    @Test
    void purchaseOrderReceipt_updatesInventory() throws Exception {
        long productId = createProduct("SMOKE-PO-" + UUID.randomUUID(), "Smoke PO Product", 1L);
        int quantityBefore = getInventoryQuantity(productId, 1L);

        MvcResult createResult = mockMvc.perform(post("/api/purchase-orders")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "supplierId": 1,
                      "destinationLocationId": 1,
                      "notes": "Smoke PO receipt test"
                    }
                    """))
            .andExpect(status().isCreated())
            .andReturn();

        long purchaseOrderId = readId(createResult);

        mockMvc.perform(post("/api/purchase-orders/" + purchaseOrderId + "/items")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "productId": %d,
                      "orderedQuantity": 10,
                      "unitCost": 5.00
                    }
                    """.formatted(productId)))
            .andExpect(status().isCreated());

        mockMvc.perform(post("/api/purchase-orders/" + purchaseOrderId + "/submit")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SUBMITTED"));

        mockMvc.perform(post("/api/purchase-orders/" + purchaseOrderId + "/receive")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("RECEIVED"));

        int quantityAfter = getInventoryQuantity(productId, 1L);
        assertThat(quantityAfter).isEqualTo(quantityBefore + 10);

        MvcResult transactionsResult = mockMvc.perform(get("/api/inventory/transactions")
                .param("productId", String.valueOf(productId))
                .param("locationId", "1")
                .param("type", "STOCK_IN")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andReturn();

        JsonNode transactions = objectMapper.readTree(
            transactionsResult.getResponse().getContentAsString()
        ).get("content");

        assertThat(transactions.isArray()).isTrue();
        assertThat(transactions).anyMatch(tx ->
            tx.get("quantityChange").asInt() == 10
                && tx.get("transactionType").asText().equals("STOCK_IN")
                && tx.get("reason").asText().contains("PO #" + purchaseOrderId)
        );

        mockMvc.perform(post("/api/purchase-orders/" + purchaseOrderId + "/receive")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isBadRequest());
    }

    @Test
    void stockTransfer_movesInventoryBetweenLocations() throws Exception {
        long productId = createProduct("SMOKE-TR-" + UUID.randomUUID(), "Smoke Transfer Product", 1L);

        mockMvc.perform(post("/api/inventory/stock-in")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "productId": %d,
                      "locationId": 1,
                      "quantity": 20,
                      "reason": "Seed stock for transfer smoke test"
                    }
                    """.formatted(productId)))
            .andExpect(status().isOk());

        MvcResult transferResult = mockMvc.perform(post("/api/inventory/transfer")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "productId": %d,
                      "fromLocationId": 1,
                      "toLocationId": 2,
                      "quantity": 7,
                      "reason": "Transfer smoke test"
                    }
                    """.formatted(productId)))
            .andExpect(status().isOk())
            .andReturn();

        JsonNode transferResponse = objectMapper.readTree(
            transferResult.getResponse().getContentAsString()
        );
        assertThat(transferResponse).hasSize(2);

        int locationA = getInventoryQuantity(productId, 1L);
        int locationB = getInventoryQuantity(productId, 2L);
        assertThat(locationA).isEqualTo(13);
        assertThat(locationB).isEqualTo(7);
        assertThat(locationA + locationB).isEqualTo(20);

        MvcResult transactionsResult = mockMvc.perform(get("/api/inventory/transactions")
                .param("productId", String.valueOf(productId))
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andReturn();

        JsonNode transactions = objectMapper.readTree(
            transactionsResult.getResponse().getContentAsString()
        ).get("content");

        JsonNode transferOut = null;
        JsonNode transferIn = null;
        for (JsonNode tx : transactions) {
            String type = tx.get("transactionType").asText();
            if (type.equals("TRANSFER_OUT") && tx.get("quantityChange").asInt() == 7) {
                transferOut = tx;
            }
            if (type.equals("TRANSFER_IN") && tx.get("quantityChange").asInt() == 7) {
                transferIn = tx;
            }
        }

        assertThat(transferOut).isNotNull();
        assertThat(transferIn).isNotNull();
        assertThat(transferOut.get("locationId").asLong()).isEqualTo(1L);
        assertThat(transferIn.get("locationId").asLong()).isEqualTo(2L);
        assertThat(transferOut.get("relatedTransactionId").asLong())
            .isEqualTo(transferIn.get("id").asLong());
        assertThat(transferIn.get("relatedTransactionId").asLong())
            .isEqualTo(transferOut.get("id").asLong());
    }

    @Test
    void protectedWorkflow_rejectsUnauthorizedAccess() throws Exception {
        mockMvc.perform(get("/api/inventory"))
            .andExpect(status().isUnauthorized());

        String staffEmail = "staff-" + UUID.randomUUID() + "@example.com";
        mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "email": "%s",
                      "password": "StaffPass1"
                    }
                    """.formatted(staffEmail)))
            .andExpect(status().isCreated());

        String staffToken = login(staffEmail, "StaffPass1");

        mockMvc.perform(post("/api/products")
                .header("Authorization", "Bearer " + staffToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "sku": "STAFF-BLOCKED-%s",
                      "name": "Should Be Blocked",
                      "unitPrice": 1.00,
                      "supplierId": 1,
                      "categoryId": 1
                    }
                    """.formatted(UUID.randomUUID())))
            .andExpect(status().isForbidden());

        String sku = "ADMIN-OK-" + UUID.randomUUID();
        MvcResult createResult = mockMvc.perform(post("/api/products")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "sku": "%s",
                      "name": "Admin Created Product",
                      "unitPrice": 9.99,
                      "supplierId": 1,
                      "categoryId": 1
                    }
                    """.formatted(sku)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.sku").value(sku))
            .andReturn();

        long productId = readId(createResult);

        mockMvc.perform(get("/api/products/" + productId)
                .header("Authorization", "Bearer " + staffToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(productId))
            .andExpect(jsonPath("$.sku").value(sku))
            .andExpect(jsonPath("$.name").value("Admin Created Product"));
    }

    // A seeded book description includes author Benjamín Labatut (accented í).
    // Searching for "Benjamin" without the accent should still find that book
    // via Postgres unaccent matching.
    @Test
    void productSearch_isAccentNeutral() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/products")
                .param("search", "Benjamin")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andReturn();

        JsonNode products = objectMapper.readTree(result.getResponse().getContentAsString())
            .get("content");

        assertThat(products.isArray()).isTrue();
        assertThat(products).anyMatch(product ->
            product.get("sku").asText().equals("BK-978-1681375663")
                && product.get("description").asText().contains("Benjamín")
        );
    }

    @Test
    void firstGet_storesProductInRedis() throws Exception {
        long productId = createProduct("CGET-" + UUID.randomUUID(), "Cached Product", 1L);

        mockMvc.perform(get("/api/products/" + productId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("Cached Product"));

        assertThat(cachedProduct(productId)).contains("Cached Product");
    }

    @Test
    void secondGet_returnsCachedProductWithoutAnotherDatabaseLookup() throws Exception {
        long productId = createProduct("CHIT-" + UUID.randomUUID(), "Cached Name", 1L);
        getProduct(productId);

        jdbcTemplate.update(
            "UPDATE products SET name = ? WHERE id = ?",
            "Name Changed In Database",
            productId);

        mockMvc.perform(get("/api/products/" + productId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("Cached Name"));
    }

    @Test
    void updateProduct_storesUpdatedProductInCache() throws Exception {
        String sku = "CUPD-" + UUID.randomUUID();
        long productId = createProduct(sku, "Before Update", 1L);
        getProduct(productId);

        updateProduct(productId, sku, "After Update");

        assertThat(cachedProduct(productId)).contains("After Update");
    }

    @Test
    void getAfterUpdate_returnsCachedProductWithoutAnotherDatabaseLookup() throws Exception {
        String sku = "CAFTER-" + UUID.randomUUID();
        long productId = createProduct(sku, "Before Update", 1L);
        updateProduct(productId, sku, "After Update");

        jdbcTemplate.update(
            "UPDATE products SET name = ? WHERE id = ?",
            "Name Changed In Database",
            productId);

        mockMvc.perform(get("/api/products/" + productId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("After Update"));
    }

    @Test
    void failedUpdate_leavesCachedProductUnchanged() throws Exception {
        String sku = "CFAIL-" + UUID.randomUUID();
        long productId = createProduct(sku, "Stays Cached", 1L);
        getProduct(productId);

        String takenSku = "CTAKEN-" + UUID.randomUUID();
        createProduct(takenSku, "Other Product", 1L);

        mockMvc.perform(put("/api/products/" + productId)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "sku": "%s",
                      "name": "Should Not Be Cached",
                      "unitPrice": 12.50,
                      "supplierId": 1,
                      "categoryId": 1
                    }
                    """.formatted(takenSku)))
            .andExpect(status().isConflict());

        assertThat(cachedProduct(productId)).contains("Stays Cached");
    }

    @Test
    void deleteProduct_evictsCachedProduct() throws Exception {
        long productId = createProduct("CDEL-" + UUID.randomUUID(), "To Delete", 1L);
        getProduct(productId);

        mockMvc.perform(delete("/api/products/" + productId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isNoContent());

        assertThat(cachedProduct(productId)).isNull();
    }

    @Test
    void updateCategory_updatesCachedProduct() throws Exception {
        long categoryId = createCategory("Cache Category " + UUID.randomUUID());
        long productId = createProduct(
            "CCAT-" + UUID.randomUUID(),
            "Category Cached Product",
            1L,
            categoryId);
        getProduct(productId);

        String renamed = "Renamed " + UUID.randomUUID();
        mockMvc.perform(put("/api/categories/" + categoryId)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "name": "%s"
                    }
                    """.formatted(renamed)))
            .andExpect(status().isOk());

        assertThat(cachedProduct(productId)).contains(renamed);
    }

    @Test
    void updateSupplier_updatesCachedProduct() throws Exception {
        long supplierId = createSupplier("Cache Supplier " + UUID.randomUUID());
        long productId = createProduct(
            "CSUP-" + UUID.randomUUID(),
            "Supplier Cached Product",
            supplierId);
        getProduct(productId);

        String renamed = "Renamed " + UUID.randomUUID();
        mockMvc.perform(put("/api/suppliers/" + supplierId)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "name": "%s"
                    }
                    """.formatted(renamed)))
            .andExpect(status().isOk());

        assertThat(cachedProduct(productId)).contains(renamed);
    }

    @Test
    void getMissingProduct_cachesNothing() throws Exception {
        mockMvc.perform(get("/api/products/999999")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.message").value("Product not found"));

        assertThat(cachedProduct(999999)).isNull();
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "email": "%s",
                      "password": "%s"
                    }
                    """.formatted(email, password)))
            .andExpect(status().isOk())
            .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
            .get("accessToken")
            .asText();
    }

    private long createProduct(String sku, String name, long supplierId) throws Exception {
        return createProduct(sku, name, supplierId, 1L);
    }

    private long createProduct(String sku, String name, long supplierId, long categoryId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/products")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "sku": "%s",
                      "name": "%s",
                      "unitPrice": 12.50,
                      "supplierId": %d,
                      "categoryId": %d
                    }
                    """.formatted(sku, name, supplierId, categoryId)))
            .andExpect(status().isCreated())
            .andReturn();

        return readId(result);
    }

    private long createCategory(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/categories")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "name": "%s"
                    }
                    """.formatted(name)))
            .andExpect(status().isCreated())
            .andReturn();

        return readId(result);
    }

    private long createSupplier(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/suppliers")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "name": "%s"
                    }
                    """.formatted(name)))
            .andExpect(status().isCreated())
            .andReturn();

        return readId(result);
    }

    private void getProduct(long productId) throws Exception {
        mockMvc.perform(get("/api/products/" + productId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk());
    }

    private void updateProduct(long productId, String sku, String name) throws Exception {
        mockMvc.perform(put("/api/products/" + productId)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "sku": "%s",
                      "name": "%s",
                      "unitPrice": 12.50,
                      "supplierId": 1,
                      "categoryId": 1
                    }
                    """.formatted(sku, name)))
            .andExpect(status().isOk());
    }

    private String cachedProduct(long productId) {
        try (var connection = redisConnectionFactory.getConnection()) {
            byte[] value = connection.stringCommands().get(
                ("inventory:v1:productsById::" + productId).getBytes(StandardCharsets.UTF_8)
            );
            return value == null ? null : new String(value, StandardCharsets.UTF_8);
        }
    }

    private int getInventoryQuantity(long productId, long locationId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/inventory")
                .param("productId", String.valueOf(productId))
                .param("locationId", String.valueOf(locationId))
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andReturn();

        JsonNode content = objectMapper.readTree(result.getResponse().getContentAsString())
            .get("content");

        if (content == null || !content.isArray() || content.isEmpty()) {
            return 0;
        }

        return content.get(0).get("quantity").asInt();
    }

    private long readId(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString())
            .get("id")
            .asLong();
    }
}
