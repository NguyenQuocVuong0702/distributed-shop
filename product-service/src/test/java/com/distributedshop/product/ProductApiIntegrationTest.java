package com.distributedshop.product;

import static org.assertj.core.api.Assertions.*;
import com.distributedshop.product.security.TokenRegistry;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProductApiIntegrationTest {
    private static final String FIRST = "22222222-2222-4222-8222-222222222222";
    private static final String SECOND = "22222222-2222-4222-8222-222222222223";
    private static final String MISSING = "99999999-9999-4999-8999-999999999999";
    private static final String CUSTOMER = UUID.randomUUID() + "-" + UUID.randomUUID();
    private static final String CUSTOMER_B = UUID.randomUUID() + "-" + UUID.randomUUID();
    private static final String ORDER = UUID.randomUUID() + "-" + UUID.randomUUID();
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.13.1")
            .withDatabaseName("product_db").withUsername("product_user").withPassword(UUID.randomUUID().toString())
            .withTmpFs(Map.of("/var/lib/mysql", "rw"))
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci", "--default-time-zone=+00:00")
            .withStartupTimeout(Duration.ofMinutes(3));
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?")
                + "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=1000&socketTimeout=3000");
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        r.add("DEMO_CUSTOMER_A_TOKEN_SHA256", () -> hash(CUSTOMER));
        r.add("DEMO_CUSTOMER_B_TOKEN_SHA256", () -> hash(CUSTOMER_B));
        r.add("ORDER_TO_PRODUCT_TOKEN_SHA256", () -> hash(ORDER));
    }
    @Value("${local.server.port}") int port;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired Flyway flyway;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    static String hash(String s) { return HexFormat.of().formatHex(TokenRegistry.sha256(s)); }
    @BeforeEach
    void restoreOnlyIsolatedTestDatabase() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("product_db");
        assertThat(MYSQL.getMappedPort(3306)).isNotEqualTo(3306);
        jdbc.update("DELETE FROM products");
        var seed = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V2__seed_products.sql"));
        seed.setSqlScriptEncoding("UTF-8");
        seed.execute(Objects.requireNonNull(jdbc.getDataSource()));
    }
    record Reply(int status, Map<String, Object> json, HttpHeaders headers) { }
    @SuppressWarnings("unchecked")
    Reply call(String method, String path, String token, String body, String correlation) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (correlation != null) request.header("X-Correlation-ID", correlation);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Reply(response.statusCode(), mapper.readValue(response.body(), Map.class), response.headers());
    }
    Reply get(String path) throws Exception { return call("GET", path, CUSTOMER, null, null); }
    Reply quote(String items) throws Exception { return call("POST", "/internal/v1/products/price-quotes", ORDER, "{\"items\":" + items + "}", null); }
    String item(String id, String qty) { return "{\"productId\":\"" + id + "\",\"quantity\":" + qty + "}"; }
    @SuppressWarnings("unchecked") Map<String,Object> data(Reply r) { return (Map<String,Object>)r.json().get("data"); }
    @SuppressWarnings("unchecked") List<Map<String,Object>> rows(Reply r) { return (List<Map<String,Object>>)r.json().get("data"); }
    @SuppressWarnings("unchecked") void error(Reply r, int status, String code) {
        assertThat(r.status()).isEqualTo(status);
        var e = (Map<String,Object>)r.json().get("error");
        assertThat(e.keySet()).containsExactlyInAnyOrder("code","message","details","timestamp","correlationId");
        assertThat(e.get("code")).isEqualTo(code);
        assertThat(e.get("correlationId")).isEqualTo(r.headers().firstValue("X-Correlation-ID").orElseThrow());
        assertThat(e.get("timestamp").toString()).matches(".*\\.\\d{3}Z");
        assertThat(e).doesNotContainKeys("trace","stackTrace","exception","sql");
    }
    @Test void listsExactlyFiveActiveSeedProductsInIdOrder() throws Exception {
        var r=get("/api/v1/products"); assertThat(r.status()).isEqualTo(200);
        assertThat(rows(r)).hasSize(5);
        assertThat(rows(r).stream().map(p->p.get("productId").toString()).toList()).isSorted();
        assertThat(rows(r)).allSatisfy(p->assertThat(p.get("status")).isEqualTo("ACTIVE"));
        assertThat(r.headers().firstValue("X-Correlation-ID")).isPresent();
    }
    @Test void paginatesAndReturnsEmptyPage() throws Exception {
        var r=get("/api/v1/products?page=1&size=2");
        assertThat(rows(r)).hasSize(2); assertThat(rows(r).getFirst().get("productId")).isEqualTo("22222222-2222-4222-8222-222222222224");
        assertThat(r.json().get("meta")).isEqualTo(Map.of("page",1,"size",2,"totalElements",5,"totalPages",3));
        assertThat(rows(get("/api/v1/products?page=4&size=2"))).isEmpty();
    }
    @ParameterizedTest @ValueSource(strings={"page=-1","size=0","size=101","page=x","page=2147483648","sort=name","page=0&page=1"})
    void rejectsInvalidPagination(String query) throws Exception { error(get("/api/v1/products?"+query),400,"VALIDATION_ERROR"); }
    @Test void getsDetailWithExactSchemaAndUtcTimestamp() throws Exception {
        var r=get("/api/v1/products/"+FIRST); assertThat(r.status()).isEqualTo(200);
        assertThat(data(r).keySet()).containsExactlyInAnyOrder("productId","name","description","unitPrice","currency","status","priceVersion","updatedAt");
        assertThat(data(r).get("unitPrice")).isEqualTo(250000); assertThat(data(r).get("priceVersion")).isEqualTo(3);
        assertThat(data(r).get("updatedAt")).isEqualTo("2026-11-30T02:00:00.000Z");
    }
    @ParameterizedTest @ValueSource(strings={"bad","22222222-2222-1222-8222-222222222222","22222222-2222-4222-C222-222222222222"})
    void validatesCanonicalUuid(String id) throws Exception { error(get("/api/v1/products/"+id),400,"INVALID_ID"); }
    @Test void missingProductReturns404() throws Exception { error(get("/api/v1/products/"+MISSING),404,"PRODUCT_NOT_FOUND"); }
    @Test void hidesInactiveProductPubliclyAndRejectsItInQuote() throws Exception {
        jdbc.update("UPDATE products SET status='INACTIVE' WHERE product_id=?",FIRST);
        error(get("/api/v1/products/"+FIRST),404,"PRODUCT_NOT_FOUND");
        assertThat(rows(get("/api/v1/products"))).hasSize(4);
        error(quote("["+item(FIRST,"1")+"]"),422,"PRODUCT_INACTIVE");
    }
    @Test void quotesOneAndMultipleProducts() throws Exception {
        var one=quote("["+item(FIRST,"2")+"]"); assertThat(one.status()).isEqualTo(200);
        assertThat(data(one).get("totalAmount")).isEqualTo(500000); assertThat(data(one).get("currency")).isEqualTo("VND");
        var many=quote("["+item(FIRST,"2")+","+item(SECOND,"3")+"]");
        assertThat(many.status()).isEqualTo(200); assertThat(data(many).get("totalAmount")).isEqualTo(950000);
        assertThat(data(many).get("pricedAt").toString()).matches(".*\\.\\d{3}Z");
    }
    @Test void missingProductFailsQuoteWithoutPartialResult() throws Exception {
        var r=quote("["+item(FIRST,"1")+","+item(MISSING,"1")+"]"); error(r,404,"PRODUCT_NOT_FOUND"); assertThat(r.json()).doesNotContainKey("data");
    }
    @ParameterizedTest @ValueSource(strings={"0","-1","1000","null"})
    void rejectsInvalidQuantity(String qty) throws Exception { error(quote("["+item(FIRST,qty)+"]"),400,"VALIDATION_ERROR"); }
    @ParameterizedTest @ValueSource(strings={"1.5","\"2\"","true"})
    void rejectsQuantityCoercion(String qty) throws Exception { error(quote("["+item(FIRST,qty)+"]"),400,"INVALID_JSON"); }
    @Test void rejectsDuplicateProducts() throws Exception { error(quote("["+item(FIRST,"1")+","+item(FIRST,"2")+"]"),400,"VALIDATION_ERROR"); }
    @ParameterizedTest @ValueSource(strings={"[]","null","[null]"})
    void requiresNonemptyValidItems(String items) throws Exception { error(quote(items),400,"VALIDATION_ERROR"); }
    @Test void rejectsTooManyItems() throws Exception {
        error(quote("["+String.join(",",Collections.nCopies(51,item(FIRST,"1")))+"]"),400,"VALIDATION_ERROR");
    }
    @Test void rejectsUnknownFieldsAndClientPrice() throws Exception {
        error(call("POST","/internal/v1/products/price-quotes",ORDER,"{\"items\":["+item(FIRST,"1")+"],\"totalAmount\":1}",null),400,"UNKNOWN_FIELD");
        error(quote("[{\"productId\":\""+FIRST+"\",\"quantity\":1,\"unitPrice\":1}]"),400,"UNKNOWN_FIELD");
    }
    @Test void rejectsMalformedJsonAndInvalidQuoteId() throws Exception {
        error(call("POST","/internal/v1/products/price-quotes",ORDER,"{",null),400,"INVALID_JSON");
        error(quote("["+item("bad","1")+"]"),400,"INVALID_ID");
    }
    @Test void supportsZeroAndExactBoundaryAndRejectsExcessTotals() throws Exception {
        jdbc.update("UPDATE products SET unit_price=0 WHERE product_id=?",FIRST);
        assertThat(data(quote("["+item(FIRST,"999")+"]")).get("totalAmount")).isEqualTo(0);
        jdbc.update("UPDATE products SET unit_price=9000000000000 WHERE product_id=?",FIRST);
        assertThat(((Number)data(quote("["+item(FIRST,"1")+"]")).get("totalAmount")).longValue()).isEqualTo(9000000000000L);
        error(quote("["+item(FIRST,"2")+"]"),422,"AMOUNT_OUT_OF_RANGE");
        error(quote("["+item(FIRST,"1")+","+item(SECOND,"1")+"]"),422,"AMOUNT_OUT_OF_RANGE");
    }
    @Test void databaseConstraintsRejectInvalidMoneyAndCurrency() {
        assertThatThrownBy(()->jdbc.update("UPDATE products SET unit_price=-1 WHERE product_id=?",FIRST)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update("UPDATE products SET currency='USD' WHERE product_id=?",FIRST)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update("UPDATE products SET price_version=0 WHERE product_id=?",FIRST)).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    @Test void rejectsMissingWrongAndWrongRoleTokens() throws Exception {
        error(call("GET","/api/v1/products",null,null,null),401,"UNAUTHENTICATED");
        error(call("GET","/api/v1/products","invalid",null,null),401,"UNAUTHENTICATED");
        error(call("GET","/api/v1/products",ORDER,null,null),403,"FORBIDDEN");
        error(call("POST","/internal/v1/products/price-quotes",CUSTOMER,"{\"items\":["+item(FIRST,"1")+"]}",null),403,"FORBIDDEN");
        assertThat(call("GET","/api/v1/products",CUSTOMER_B,null,null).status()).isEqualTo(200);
    }
    @Test void ignoresClientIdentityHeaders() throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/internal/v1/products/price-quotes"))
                .header("Authorization","Bearer "+CUSTOMER).header("X-Caller","service:order").header("X-Customer-ID",MISSING)
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{\"items\":["+item(FIRST,"1")+"]}")).build();
        assertThat(http.send(request,HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
    }
    @Test void propagatesValidAndReplacesInvalidCorrelationIds() throws Exception {
        String id=UUID.randomUUID().toString();
        var r=call("GET","/api/v1/products",CUSTOMER,null,id);
        assertThat(r.headers().firstValue("X-Correlation-ID")).contains(id);
        error(call("GET","/api/v1/products",CUSTOMER,null,"invalid"),400,"INVALID_HEADER");
    }
    @Test void exposesOnlyMinimalActuatorHealth() throws Exception {
        var health=call("GET","/actuator/health/readiness",null,null,null);
        assertThat(health.status()).isEqualTo(200); assertThat(health.json()).isEqualTo(Map.of("status","UP"));
        assertThat(call("GET","/actuator/env",CUSTOMER,null,null).status()).isEqualTo(403);
    }
    @Test void exposesNoProductCrud() throws Exception {
        error(call("DELETE","/api/v1/products/"+FIRST,CUSTOMER,null,null),405,"METHOD_NOT_ALLOWED");
    }
    private HttpResponse<String> preflight(String origin, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                .header("Origin",origin).header("Access-Control-Request-Method","GET")
                .header("Access-Control-Request-Headers","Authorization,X-Correlation-ID")
                .method("OPTIONS",HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
    }
    @Test void permitsOnlyConfiguredPublicPreflightWithoutAuthentication() throws Exception {
        var r=preflight("http://localhost:3000","/api/v1/products");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:3000");
        assertThat(r.headers().firstValue("X-Correlation-ID")).isPresent();
    }
    @Test void rejectsOtherOriginWithCommonErrorEnvelope() throws Exception {
        var r=preflight("https://untrusted.invalid","/api/v1/products");
        error(new Reply(r.statusCode(),mapper.readValue(r.body(),Map.class),r.headers()),403,"FORBIDDEN");
        assertThat(r.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }
    @Test void neverAllowsInternalCorsPreflight() throws Exception {
        var r=preflight("http://localhost:3000","/internal/v1/products/price-quotes");
        error(new Reply(r.statusCode(),mapper.readValue(r.body(),Map.class),r.headers()),403,"FORBIDDEN");
    }
    @Test void rejectsNonJsonQuoteContentType() throws Exception {
        var r=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/internal/v1/products/price-quotes"))
                .header("Authorization","Bearer "+ORDER).header("Content-Type","text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("{}" )).build(),HttpResponse.BodyHandlers.ofString());
        error(new Reply(r.statusCode(),mapper.readValue(r.body(),Map.class),r.headers()),415,"UNSUPPORTED_MEDIA_TYPE");
    }
    @Test void flywayRerunDoesNotReseedOrOverwriteData() {
        jdbc.update("UPDATE products SET name='Changed only in isolated test' WHERE product_id=?",FIRST);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForObject("SELECT name FROM products WHERE product_id=?",String.class,FIRST)).isEqualTo("Changed only in isolated test");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products",Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL",Integer.class)).isEqualTo(2);
    }
    @Test void unavailablePrimaryReturnsSanitized503AndRecovers() throws Exception {
        MYSQL.getDockerClient().pauseContainerCmd(MYSQL.getContainerId()).exec();
        try {
            error(get("/api/v1/products"),503,"DEPENDENCY_UNAVAILABLE");
        } finally {
            MYSQL.getDockerClient().unpauseContainerCmd(MYSQL.getContainerId()).exec();
        }
        assertThat(get("/api/v1/products").status()).isEqualTo(200);
    }
    @Test void applicationRestartKeepsEditedIsolatedData() {
        jdbc.update("UPDATE products SET name='Keep on restart' WHERE product_id=?",FIRST);
        try(var restarted=new SpringApplicationBuilder(ProductApplication.class).run(
                "--server.port=0", "--spring.datasource.url="+MYSQL.getJdbcUrl(), "--spring.datasource.username=product_user",
                "--spring.datasource.password="+MYSQL.getPassword(), "--DEMO_CUSTOMER_A_TOKEN_SHA256="+hash(CUSTOMER),
                "--DEMO_CUSTOMER_B_TOKEN_SHA256="+hash(CUSTOMER_B),"--ORDER_TO_PRODUCT_TOKEN_SHA256="+hash(ORDER))) {
            assertThat(restarted.getBean(JdbcTemplate.class).queryForObject("SELECT name FROM products WHERE product_id=?",String.class,FIRST)).isEqualTo("Keep on restart");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products",Integer.class)).isEqualTo(5);
        }
    }
    @Test void quoteIsOneConsistentPrimarySnapshotDuringConcurrentPriceChanges() throws Exception {
        var stop=new AtomicBoolean(false);
        var pool=Executors.newSingleThreadExecutor();
        var writer=pool.submit(()->{
            try(var connection=Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
                connection.setAutoCommit(false);
                long price=1;
                while(!stop.get()) {
                    try(var s=connection.prepareStatement("UPDATE products SET unit_price=? WHERE product_id IN (?,?)")) {
                        s.setLong(1,price);s.setString(2,FIRST);s.setString(3,SECOND);s.executeUpdate();connection.commit();price=price==1?2:1;
                    }
                }
            } catch(Exception e) { throw new RuntimeException(e); }
        });
        try {
            for(int n=0;n<20;n++) {
                var r=quote("["+item(FIRST,"1")+","+item(SECOND,"1")+"]");
                assertThat(r.status()).isEqualTo(200);
                @SuppressWarnings("unchecked") var lines=(List<Map<String,Object>>)data(r).get("items");
                var prices=lines.stream().map(l->((Number)l.get("unitPrice")).longValue()).toList();
                assertThat(prices).isIn(List.of(250000L,150000L),List.of(1L,1L),List.of(2L,2L));
            }
        } finally {stop.set(true);writer.get(10,TimeUnit.SECONDS);pool.shutdownNow();}
    }
}
