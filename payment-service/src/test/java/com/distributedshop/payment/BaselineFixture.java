package com.distributedshop.payment;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

/** Only forwards real HTTP; it never supplies a payment/context/ledger business result. */
final class BaselineFixture implements AutoCloseable {
    final int orderPort=freePort(),paymentPort=freePort();
    final String customer=random(),customerB=random(),orderToken=random(),callbackToken=random();
    final String productToken=env("TEST_ORDER_TO_PRODUCT_TOKEN"),inventoryToken=env("TEST_ORDER_TO_INVENTORY_TOKEN");
    final String sku=UUID.randomUUID().toString(),emptySku=UUID.randomUUID().toString();
    final JdbcTemplate productDb=database("product",env("TEST_PRODUCT_DB_PASSWORD")),inventoryDb=database("inventory",env("TEST_INVENTORY_DB_PASSWORD"));
    final JsonMapper mapper=JsonMapper.builder().build();
    final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    final ExecutorService executor=Executors.newCachedThreadPool();
    final AtomicBoolean dropCallbackOnce=new AtomicBoolean(),failContext=new AtomicBoolean(),holdCharge=new AtomicBoolean(),failPaymentLink=new AtomicBoolean();
    final AtomicInteger active=new AtomicInteger(),callbackCalls=new AtomicInteger();
    volatile CountDownLatch chargeSeen=new CountDownLatch(1),chargeRelease=new CountDownLatch(1);
    volatile Process orderProcess;
    JdbcTemplate orderDb;
    private final HttpServer orderLink,paymentLink;
    private final String seedFilter="product_id IN ('22222222-2222-4222-8222-222222222222','22222222-2222-4222-8222-222222222223','22222222-2222-4222-8222-222222222224','22222222-2222-4222-8222-222222222225','22222222-2222-4222-8222-222222222226')";
    private final List<String> productsBefore,inventoryBefore;
    BaselineFixture(){
        productsBefore=productSeed();inventoryBefore=inventorySeed();
        if(productsBefore.size()!=5||inventoryBefore.size()!=5)throw new IllegalStateException("Five demo seeds are required before integration tests.");
        for(String id:List.of(sku,emptySku)){
            productDb.update("INSERT INTO products(product_id,name,unit_price,currency,status,price_version,updated_at) VALUES (?,'Payment baseline fixture',1000,'VND','ACTIVE',1,UTC_TIMESTAMP(3))",id);
            inventoryDb.update("INSERT INTO inventory_stock(product_id,on_hand_quantity,reserved_quantity,version) VALUES (?,?,0,1)",id,id.equals(sku)?10:0);
        }
        orderLink=server(exchange->forward(exchange,false));paymentLink=server(exchange->forward(exchange,true));
    }
    String orderUrl(){return "http://127.0.0.1:"+orderPort;}
    String paymentUrl(){return "http://127.0.0.1:"+paymentPort;}
    String orderLinkUrl(){return "http://127.0.0.1:"+orderLink.getAddress().getPort();}
    String paymentLinkUrl(){return "http://127.0.0.1:"+paymentLink.getAddress().getPort();}
    void startOrder(String jdbcUrl,String password)throws Exception{
        orderDb=new JdbcTemplate(new DriverManagerDataSource(jdbcUrl,"order_user",password));
        Path root=Path.of(env("TEST_WORKSPACE"));
        ProcessBuilder builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),"-Xmx192m","-XX:+UseSerialGC",
                "-Djdk.httpclient.disableRetryConnect=true","-Djdk.httpclient.enableAllMethodRetry=false","-jar",root.resolve("order-service/target/order-service-0.1.0-SNAPSHOT.jar").toString());
        Map<String,String> vars=builder.environment();
        vars.put("SERVER_PORT",Integer.toString(orderPort));vars.put("SPRING_DATASOURCE_URL",jdbcUrl);vars.put("SPRING_DATASOURCE_USERNAME","order_user");vars.put("SPRING_DATASOURCE_PASSWORD",password);
        vars.put("PRODUCT_SERVICE_URL",env("TEST_PRODUCT_URL"));vars.put("INVENTORY_SERVICE_URL",env("TEST_INVENTORY_URL"));vars.put("PAYMENT_SERVICE_URL",paymentLinkUrl());
        vars.put("ORDER_TO_PRODUCT_TOKEN",productToken);vars.put("ORDER_TO_INVENTORY_TOKEN",inventoryToken);vars.put("ORDER_TO_PAYMENT_TOKEN",orderToken);
        vars.put("DEMO_CUSTOMER_A_TOKEN_SHA256",hash(customer));vars.put("DEMO_CUSTOMER_B_TOKEN_SHA256",hash(customerB));vars.put("PAYMENT_TO_ORDER_TOKEN_SHA256",hash(callbackToken));
        vars.put("ORDER_ACCEPT_NEW_ORDERS","true");vars.put("ORDER_WORKER_INTERVAL_MILLIS","100");vars.put("RECONCILIATION_INTERVAL_SECONDS","1");
        builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(root.resolve("payment-service/target/order-test-process.log").toFile()));
        orderProcess=builder.start();
        long deadline=System.nanoTime()+Duration.ofSeconds(45).toNanos();
        while(System.nanoTime()<deadline){
            if(!orderProcess.isAlive())throw new IllegalStateException("Actual Order process exited; see ignored test process log.");
            try{if(http.send(HttpRequest.newBuilder(URI.create(orderUrl()+"/actuator/health/readiness")).timeout(Duration.ofSeconds(1)).build(),HttpResponse.BodyHandlers.discarding()).statusCode()==200)return;}catch(Exception ignored){}
            Thread.sleep(100);
        }
        throw new IllegalStateException("Actual Order readiness timeout.");
    }
    void stopOrder(){
        holdCharge.set(false);chargeRelease.countDown();
        Process process=orderProcess;
        if(process!=null){process.destroy();try{if(!process.waitFor(8,TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor(5,TimeUnit.SECONDS);}}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}orderProcess=null;}
        drain();
    }
    void reset(){
        dropCallbackOnce.set(false);failContext.set(false);holdCharge.set(false);failPaymentLink.set(false);callbackCalls.set(0);
        chargeSeen=new CountDownLatch(1);chargeRelease=new CountDownLatch(1);
        inventoryDb.update("UPDATE inventory_stock SET on_hand_quantity=10,reserved_quantity=0,version=1 WHERE product_id=?",sku);
        productDb.update("UPDATE products SET unit_price=1000,price_version=1 WHERE product_id=?",sku);
    }
    void cleanInventory(List<String> orders)throws Exception{
        for(String order:orders){
            var released=call(env("TEST_INVENTORY_URL"),"POST","/internal/v1/inventory/reservations/by-order/"+order+"/release",inventoryToken,"{\"reason\":\"ORDER_COMPENSATION\"}","order-"+order+"-cleanup",UUID.randomUUID().toString());
            if(released.statusCode()==409){
                var reply=call(env("TEST_INVENTORY_URL"),"GET","/internal/v1/inventory/reservations/by-order/"+order,inventoryToken,null,null,UUID.randomUUID().toString());
                var resource=mapper.readTree(reply.body()).get("data");
                if(!resource.get("status").asText().equals("CONFIRMED"))throw new IllegalStateException("Unknown fixture inventory state.");
                var returned=call(env("TEST_INVENTORY_URL"),"POST","/internal/v1/inventory/reservations/"+resource.get("reservationId").asText()+"/returns",inventoryToken,
                        "{\"orderId\":\""+order+"\",\"reason\":\"ORDER_COMPENSATION\"}","order-"+order+"-cleanup-return",UUID.randomUUID().toString());
                if(returned.statusCode()!=200)throw new IllegalStateException("Fixture return failed.");
            }else if(released.statusCode()!=200)throw new IllegalStateException("Fixture release failed.");
            inventoryDb.update("DELETE FROM idempotency_records WHERE caller_principal='service:order' AND idempotency_key LIKE ?","order-"+order+"-%");
            inventoryDb.update("DELETE i FROM reservation_items i JOIN reservations r ON r.reservation_id=i.reservation_id WHERE r.order_id=?",order);
            inventoryDb.update("DELETE FROM reservations WHERE order_id=?",order);inventoryDb.update("DELETE FROM inventory_orders WHERE order_id=?",order);
        }
        assertSeeds();
    }
    HttpResponse<String> call(String origin,String method,String path,String token,String body,String key,String correlation)throws Exception{
        var builder=HttpRequest.newBuilder(URI.create(origin+path)).timeout(Duration.ofSeconds(15));
        if(token!=null)builder.header("Authorization","Bearer "+token);if(key!=null)builder.header("Idempotency-Key",key);if(correlation!=null)builder.header("X-Correlation-ID",correlation);
        if(body!=null)builder.header("Content-Type","application/json");
        return http.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    @FunctionalInterface private interface Handler{void handle(HttpExchange exchange)throws Exception;}
    private HttpServer server(Handler handler){
        try{HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/",exchange->{active.incrementAndGet();try{handler.handle(exchange);}catch(Exception ignored){try{byte[] bytes="{\"error\":{\"code\":\"DEPENDENCY_UNAVAILABLE\"}}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(503,bytes.length);exchange.getResponseBody().write(bytes);}catch(Exception suppressed){}}finally{exchange.close();active.decrementAndGet();}});
            server.start();return server;
        }catch(IOException e){throw new IllegalStateException("Test proxy could not start.",e);}
    }
    private void forward(HttpExchange exchange,boolean toPayment)throws Exception{
        String path=exchange.getRequestURI().getPath();byte[] body=exchange.getRequestBody().readAllBytes();
        if((!toPayment&&path.endsWith("/payment-context")&&failContext.get())||(toPayment&&failPaymentLink.get())){byte[] error="{\"error\":{\"code\":\"DEPENDENCY_UNAVAILABLE\"}}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(503,error.length);exchange.getResponseBody().write(error);return;}
        if(toPayment&&exchange.getRequestMethod().equals("POST")&&path.equals("/internal/v1/payments")&&holdCharge.get()){
            chargeSeen.countDown();if(!chargeRelease.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Test charge gate timed out.");
        }
        var builder=HttpRequest.newBuilder(URI.create((toPayment?paymentUrl():orderUrl())+exchange.getRequestURI())).timeout(Duration.ofSeconds(10));
        for(String header:List.of("Authorization","Content-Type","Accept","X-Correlation-ID","Idempotency-Key")){String value=exchange.getRequestHeaders().getFirst(header);if(value!=null)builder.header(header,value);}
        var reply=http.send(builder.method(exchange.getRequestMethod(),body.length==0?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(body)).build(),HttpResponse.BodyHandlers.ofByteArray());
        if(!toPayment&&path.endsWith("/payment-results")){callbackCalls.incrementAndGet();if(dropCallbackOnce.getAndSet(false))Thread.sleep(3500);}
        exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(reply.statusCode(),reply.body().length);exchange.getResponseBody().write(reply.body());
    }
    void drain(){long deadline=System.nanoTime()+Duration.ofSeconds(15).toNanos();while(active.get()>0&&System.nanoTime()<deadline){try{Thread.sleep(10);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}if(active.get()!=0)throw new IllegalStateException("Requests still in flight; refusing fixture reset.");}
    void assertSeeds(){if(!productsBefore.equals(productSeed())||!inventoryBefore.equals(inventorySeed()))throw new IllegalStateException("Demo seed changed during four-service test.");}
    private List<String> productSeed(){return productDb.queryForList("SELECT CONCAT_WS('|',product_id,name,COALESCE(description,'<null>'),unit_price,currency,status,price_version,updated_at) FROM products WHERE "+seedFilter+" ORDER BY product_id",String.class);}
    private List<String> inventorySeed(){return inventoryDb.queryForList("SELECT CONCAT_WS('|',product_id,on_hand_quantity,reserved_quantity,version) FROM inventory_stock WHERE "+seedFilter+" ORDER BY product_id",String.class);}
    static String random(){return UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","");}
    static String hash(String value){return HexFormat.of().formatHex(com.distributedshop.payment.security.TokenRegistry.sha256(value));}
    static String env(String name){String value=System.getenv(name);if(value==null||value.isBlank())throw new IllegalStateException("Run Test-Payment.ps1; missing "+name);return value;}
    private static JdbcTemplate database(String name,String password){return new JdbcTemplate(new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"+env("TEST_MYSQL_PORT")+"/"+name+"_db?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true",name+"_user",password));}
    private static int freePort(){try(ServerSocket socket=new ServerSocket(0,0,InetAddress.getLoopbackAddress())){return socket.getLocalPort();}catch(IOException e){throw new IllegalStateException(e);}}
    @Override public void close(){stopOrder();orderLink.stop(0);paymentLink.stop(0);executor.shutdownNow();http.shutdownNow();assertSeeds();
        for(String id:List.of(sku,emptySku)){if(inventoryDb.queryForObject("SELECT reserved_quantity FROM inventory_stock WHERE product_id=?",Integer.class,id)!=0)throw new IllegalStateException("Fixture still holds stock.");inventoryDb.update("DELETE FROM inventory_stock WHERE product_id=?",id);productDb.update("DELETE FROM products WHERE product_id=?",id);}
    }
}
