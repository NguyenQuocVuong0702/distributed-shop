package com.distributedshop.payment;

import static org.assertj.core.api.Assertions.*;
import com.distributedshop.payment.service.PaymentWorker;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.DEFINED_PORT,properties="payment.worker.enabled=false")
class PaymentIntegrationTest {
    static final BaselineFixture F=new BaselineFixture();
    static final String ORDER_PASSWORD=BaselineFixture.random();
    static final String INIT="""
            #!/bin/bash
            set -eu
            export MYSQL_PWD=$MYSQL_ROOT_PASSWORD
            mysql --user=root <<SQL
            CREATE DATABASE order_db CHARACTER SET utf8mb4;
            CREATE USER 'order_user'@'%' IDENTIFIED BY '$TEST_ORDER_PASSWORD';
            GRANT ALL PRIVILEGES ON order_db.* TO 'order_user'@'%';
            SQL
            """;
    @Container static final MySQLContainer MYSQL=new MySQLContainer("mysql:8.4.13.1")
            .withDatabaseName("payment_db").withUsername("payment_user").withPassword(BaselineFixture.random())
            .withEnv("TEST_ORDER_PASSWORD",ORDER_PASSWORD).withTmpFs(Map.of("/var/lib/mysql","rw"))
            .withCopyToContainer(Transferable.of(INIT.getBytes(StandardCharsets.UTF_8),0755),"/docker-entrypoint-initdb.d/10-order.sh")
            .withCommand("--default-time-zone=+00:00","--character-set-server=utf8mb4").withStartupTimeout(Duration.ofMinutes(3));
    static String jdbc(String name){return "jdbc:mysql://127.0.0.1:"+MYSQL.getMappedPort(3306)+"/"+name+"_db?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=1000&socketTimeout=3000";}
    @DynamicPropertySource static void config(DynamicPropertyRegistry r){
        r.add("server.port",()->F.paymentPort);r.add("spring.datasource.url",()->jdbc("payment"));r.add("spring.datasource.username",()->"payment_user");r.add("spring.datasource.password",MYSQL::getPassword);
        r.add("ORDER_SERVICE_URL",F::orderLinkUrl);r.add("PAYMENT_TO_ORDER_TOKEN",()->F.callbackToken);r.add("ORDER_TO_PAYMENT_TOKEN_SHA256",()->BaselineFixture.hash(F.orderToken));
    }
    @Autowired JdbcTemplate db;
    @Autowired PaymentWorker worker;
    @Autowired JsonMapper mapper;
    final Map<String,String> correlations=new HashMap<>();
    @BeforeEach void setup()throws Exception{
        for(String table:List.of("payment_notifications","payment_ledger","payment_work","payments","payment_orders","api_idempotency"))db.update("DELETE FROM "+table);
        F.reset();correlations.clear();F.startOrder(jdbc("order"),ORDER_PASSWORD);
    }
    @AfterEach void cleanup()throws Exception{
        F.stopOrder();
        List<String> ids=F.orderDb.queryForList("SELECT order_id FROM orders",String.class);
        for(String id:ids){
            call("POST","/internal/v1/payments/closures","{\"orderId\":\""+id+"\",\"reason\":\"ORDER_COMPENSATION\"}",key(),F.orderToken,corr(id));
        }
        db.update("UPDATE payment_work SET resolve_at=UTC_TIMESTAMP(3) WHERE started_at IS NOT NULL");worker.simulate();
        for(var row:db.queryForList("SELECT payment_id,order_id FROM payments WHERE status='SUCCEEDED'")){
            call("POST","/internal/v1/payments/"+row.get("payment_id")+"/refunds","{\"orderId\":\""+row.get("order_id")+"\",\"reason\":\"ORDER_COMPENSATION\"}",key(),F.orderToken,corr(row.get("order_id").toString()));
        }
        F.cleanInventory(ids);
        for(String table:List.of("payment_inbox","api_idempotency","order_actions","order_progress","order_items","orders"))F.orderDb.update("DELETE FROM "+table);
    }
    @AfterAll static void close(){F.close();}
    String key(){return "payment-test-"+UUID.randomUUID();}
    String corr(String id){return correlations.getOrDefault(id,UUID.randomUUID().toString());}
    HttpResponse<String> call(String method,String path,String body,String key,String token,String correlation)throws Exception{return F.call(F.paymentUrl(),method,path,token,body,key,correlation);}
    HttpResponse<String> post(String path,String body,String key,String order)throws Exception{return call("POST",path,body,key,F.orderToken,corr(order));}
    JsonNode data(HttpResponse<String> reply){return mapper.readTree(reply.body()).get("data");}
    JsonNode order(String id)throws Exception{return data(F.call(F.orderUrl(),"GET","/api/v1/orders/"+id,F.customer,null,null,UUID.randomUUID().toString()));}
    JsonNode payment(String id)throws Exception{var reply=call("GET","/internal/v1/payments/by-order/"+id,null,null,F.orderToken,corr(id));return reply.statusCode()==404?null:data(reply);}
    String create(String scenario,String sku)throws Exception{
        String correlation=UUID.randomUUID().toString();
        var reply=F.call(F.orderUrl(),"POST","/api/v1/orders",F.customer,"{\"items\":[{\"productId\":\""+sku+"\",\"quantity\":2}],\"simulationScenario\":\""+scenario+"\"}",key(),correlation);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(202);String id=data(reply).get("orderId").asText();correlations.put(id,correlation);return id;
    }
    void await(BooleanSupplier condition,boolean advance)throws Exception{
        long deadline=System.nanoTime()+Duration.ofSeconds(25).toNanos();
        while(System.nanoTime()<deadline){if(advance){worker.simulate();worker.deliver();}if(condition.getAsBoolean())return;Thread.sleep(100);}
        fail("Four real services did not reach the expected state; inspect ignored test logs.");
    }
    boolean state(String id,String expected){try{return order(id).get("status").asText().equals(expected);}catch(Exception e){throw new CompletionException(e);}}
    void waitState(String id,String expected)throws Exception{await(()->state(id,expected),true);}
    boolean paymentState(String id,String expected){try{JsonNode p=payment(id);return p!=null&&p.get("status").asText().equals(expected);}catch(Exception e){throw new CompletionException(e);}}
    void stock(int onHand,int reserved){assertThat(F.inventoryDb.queryForMap("SELECT on_hand_quantity,reserved_quantity FROM inventory_stock WHERE product_id=?",F.sku)).containsEntry("on_hand_quantity",onHand).containsEntry("reserved_quantity",reserved);}
    int ledger(String id,String operation){return db.queryForObject("SELECT COUNT(*) FROM payment_ledger l JOIN payments p ON p.payment_id=l.payment_id WHERE p.order_id=? AND l.operation=?",Integer.class,id,operation);}
    void error(HttpResponse<String> reply,int status,String code){assertThat(reply.statusCode()).as(reply.body()).isEqualTo(status);JsonNode error=mapper.readTree(reply.body()).get("error");assertThat(error.get("code").asText()).isEqualTo(code);assertThat(error.get("details").isArray()).isTrue();assertThat(reply.body()).doesNotContain("SQLException","jdbc:mysql","stackTrace");}
    String chargeBody(String id)throws Exception{JsonNode order=order(id);return "{\"orderId\":\""+id+"\",\"reservationId\":\""+order.get("reservationId").asText()+"\",\"expectedAmount\":"+order.get("totalAmount").asLong()+",\"currency\":\"VND\"}";}
    void holdCharge(String id)throws Exception{assertThat(F.chargeSeen.await(5,TimeUnit.SECONDS)).isTrue();assertThat(order(id).get("reservationId").isTextual()).isTrue();}
    @Test void fourRealServicesApproveAndReduceStockOnce()throws Exception{
        String id=create("APPROVE",F.sku);waitState(id,"CONFIRMED");
        assertThat(payment(id).get("status").asText()).isEqualTo("SUCCEEDED");assertThat(payment(id).get("amount").asLong()).isEqualTo(2000);
        assertThat(ledger(id,"DEBIT")).isEqualTo(1);stock(8,0);
        System.out.println("REAL BASELINE: APPROVE => Order CONFIRMED, Payment SUCCEEDED amount=2000, stock 10->8, debit=1; no business test doubles.");
    }
    @Test void declineClosesAndReleasesWithoutDebit()throws Exception{
        String id=create("DECLINE",F.sku);waitState(id,"CANCELLED");
        assertThat(payment(id).get("status").asText()).isEqualTo("FAILED");assertThat(payment(id).get("closureRequested").asBoolean()).isTrue();
        assertThat(order(id).get("failureCode").asText()).isEqualTo("SIMULATED_DECLINE");assertThat(ledger(id,"DEBIT")).isZero();stock(10,0);
    }
    @Test void insufficientStockNeverCreatesPayment()throws Exception{
        String id=create("APPROVE",F.emptySku);waitState(id,"REJECTED");assertThat(payment(id)).isNull();stock(10,0);
    }
    @Test void concurrentChargeCreationAndReplayHaveOnePaymentAndOneDebit()throws Exception{
        F.holdCharge.set(true);String id=create("APPROVE",F.sku);holdCharge(id);
        String body=chargeBody(id);List<HttpResponse<String>> replies=new ArrayList<>();List<String> keys=new ArrayList<>();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            List<Future<HttpResponse<String>>> futures=new ArrayList<>();var start=new CountDownLatch(1);
            for(int i=0;i<24;i++){String key=key();keys.add(key);futures.add(executor.submit(()->{start.await();return post("/internal/v1/payments",body,key,id);}));}
            start.countDown();for(var future:futures)replies.add(future.get(20,TimeUnit.SECONDS));
        }finally{F.holdCharge.set(false);F.chargeRelease.countDown();}
        assertThat(replies).allSatisfy(reply->assertThat(reply.statusCode()).as(reply.body()).isIn(200,202));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM payments WHERE order_id=?",Integer.class,id)).isEqualTo(1);
        int accepted=0;while(replies.get(accepted).statusCode()!=202)accepted++;
        var replay=post("/internal/v1/payments",body,keys.get(accepted),id);assertThat(replay.body()).isEqualTo(replies.get(accepted).body());assertThat(replay.headers().firstValue("Idempotency-Replayed")).contains("true");
        waitState(id,"CONFIRMED");assertThat(ledger(id,"DEBIT")).isEqualTo(1);stock(8,0);
        error(post("/internal/v1/payments",body.replace("2000","2001"),keys.get(accepted),id),409,"IDEMPOTENCY_KEY_REUSED");
        error(post("/internal/v1/payments",body.replace("2000","2001"),key(),id),409,"BUSINESS_KEY_CONFLICT");
        System.out.println("PAYMENT CONCURRENCY: 24 distinct-key charge requests, payment=1, debit=1.");
    }
    @Test void closureWinsWhileLateChargeHasNotArrived()throws Exception{
        F.holdCharge.set(true);String id=create("APPROVE",F.sku);holdCharge(id);String body=chargeBody(id);
        try{
            var cancelled=F.call(F.orderUrl(),"POST","/api/v1/orders/"+id+"/cancellations",F.customer,"{\"reason\":\"CUSTOMER_REQUESTED\"}",key(),corr(id));assertThat(cancelled.statusCode()).isEqualTo(202);
            waitState(id,"CANCELLED");error(post("/internal/v1/payments",body,key(),id),409,"PAYMENT_CLOSED");
            assertThat(payment(id).get("status").asText()).isEqualTo("CLOSED");assertThat(ledger(id,"DEBIT")).isZero();stock(10,0);
        }finally{F.holdCharge.set(false);F.chargeRelease.countDown();}
    }
    @ParameterizedTest @ValueSource(strings={"DELAYED_APPROVE","DELAYED_DECLINE"})
    void lateResultAfterCancellationIsResolvedWithoutPrematureCancelled(String scenario)throws Exception{
        String id=create(scenario,F.sku);await(()->paymentState(id,"UNKNOWN"),true);
        var cancelled=F.call(F.orderUrl(),"POST","/api/v1/orders/"+id+"/cancellations",F.customer,"{\"reason\":\"CUSTOMER_REQUESTED\"}",key(),corr(id));assertThat(cancelled.statusCode()).isEqualTo(202);
        await(()->{try{return payment(id).get("closureRequested").asBoolean()&&state(id,"COMPENSATING")&&F.inventoryDb.queryForObject("SELECT reserved_quantity FROM inventory_stock WHERE product_id=?",Integer.class,F.sku)==0;}catch(Exception e){throw new CompletionException(e);}},true);
        assertThat(state(id,"CANCELLED")).isFalse();db.update("UPDATE payment_work w JOIN payments p ON p.payment_id=w.payment_id SET w.resolve_at=UTC_TIMESTAMP(3) WHERE p.order_id=?",id);
        waitState(id,"CANCELLED");assertThat(payment(id).get("status").asText()).isEqualTo(scenario.endsWith("APPROVE")?"REFUNDED":"FAILED");
        assertThat(ledger(id,"DEBIT")).isEqualTo(scenario.endsWith("APPROVE")?1:0);assertThat(ledger(id,"REFUND")).isEqualTo(scenario.endsWith("APPROVE")?1:0);stock(10,0);
    }
    @Test void expiredHoldAndLateSuccessRefundInsteadOfShipping()throws Exception{
        String id=create("DELAYED_APPROVE",F.sku);await(()->paymentState(id,"UNKNOWN"),true);
        F.inventoryDb.update("UPDATE reservations SET expires_at=UTC_TIMESTAMP(3) WHERE order_id=?",id);
        await(()->state(id,"COMPENSATING"),true);db.update("UPDATE payment_work w JOIN payments p ON p.payment_id=w.payment_id SET w.resolve_at=UTC_TIMESTAMP(3) WHERE p.order_id=?",id);
        waitState(id,"CANCELLED");assertThat(payment(id).get("status").asText()).isEqualTo("REFUNDED");stock(10,0);
    }
    @Test void lostCallbackResponseRetriesSameEventAndOrderInboxOnce()throws Exception{
        String id=create("APPROVE",F.sku);await(()->paymentState(id,"PENDING"),false);
        worker.simulate();String event=db.queryForObject("SELECT event_id FROM payment_notifications WHERE order_id=?",String.class,id);
        String body=db.queryForObject("SELECT payload_json FROM payment_notifications WHERE event_id=?",String.class,event);
        F.dropCallbackOnce.set(true);worker.deliver();
        assertThat(db.queryForObject("SELECT delivered_at IS NULL FROM payment_notifications WHERE event_id=?",Boolean.class,event)).isTrue();
        assertThat(F.orderDb.queryForObject("SELECT COUNT(*) FROM payment_inbox WHERE event_id=?",Integer.class,event)).isEqualTo(1);
        db.update("UPDATE payment_notifications SET next_attempt_at=UTC_TIMESTAMP(3) WHERE event_id=?",event);worker.deliver();
        assertThat(db.queryForObject("SELECT delivered_at IS NOT NULL FROM payment_notifications WHERE event_id=?",Boolean.class,event)).isTrue();
        assertThat(db.queryForObject("SELECT payload_json FROM payment_notifications WHERE event_id=?",String.class,event)).isEqualTo(body);
        assertThat(F.orderDb.queryForObject("SELECT COUNT(*) FROM payment_inbox WHERE event_id=?",Integer.class,event)).isEqualTo(1);
        waitState(id,"CONFIRMED");assertThat(ledger(id,"DEBIT")).isEqualTo(1);
    }
    @Test void validatesAmountReservationSchemaAndAuthorizationAgainstRealOrder()throws Exception{
        F.holdCharge.set(true);String id=create("APPROVE",F.sku);holdCharge(id);String body=chargeBody(id);
        try{
            error(post("/internal/v1/payments",body.replace("2000","1"),key(),id),422,"AMOUNT_MISMATCH");
            error(post("/internal/v1/payments",body.replace(order(id).get("reservationId").asText(),UUID.randomUUID().toString()),key(),id),422,"RESERVATION_MISMATCH");
            error(call("POST","/internal/v1/payments",body,key(),null,corr(id)),401,"UNAUTHENTICATED");
            error(call("POST","/internal/v1/payments",body,key(),F.customer,corr(id)),401,"UNAUTHENTICATED");
            error(post("/internal/v1/payments",body.replace("\"currency\"","\"simulationScenario\":\"APPROVE\",\"currency\""),key(),id),400,"UNKNOWN_FIELD");
            F.failContext.set(true);String retryKey=key();error(post("/internal/v1/payments",body,retryKey,id),503,"DEPENDENCY_UNAVAILABLE");
            F.failContext.set(false);assertThat(post("/internal/v1/payments",body,retryKey,id).statusCode()).isEqualTo(202);
        }finally{F.failContext.set(false);F.holdCharge.set(false);F.chargeRelease.countDown();}
        waitState(id,"CONFIRMED");
    }
    @Test void refundDifferentKeysOnlyCreatesOneCredit()throws Exception{
        String id=create("DELAYED_APPROVE",F.sku);await(()->paymentState(id,"UNKNOWN"),true);
        F.call(F.orderUrl(),"POST","/api/v1/orders/"+id+"/cancellations",F.customer,"{\"reason\":\"CUSTOMER_REQUESTED\"}",key(),corr(id));
        await(()->{try{return payment(id).get("closureRequested").asBoolean()
                &&F.orderDb.queryForObject("SELECT lease_owner IS NULL FROM order_progress WHERE order_id=?",Boolean.class,id);
            }catch(Exception e){throw new CompletionException(e);}},true);F.stopOrder();
        db.update("UPDATE payment_work w JOIN payments p ON p.payment_id=w.payment_id SET w.resolve_at=UTC_TIMESTAMP(3) WHERE p.order_id=?",id);worker.simulate();
        String paymentId=payment(id).get("paymentId").asText(),body="{\"orderId\":\""+id+"\",\"reason\":\"ORDER_COMPENSATION\"}";
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            List<Future<HttpResponse<String>>> futures=new ArrayList<>();for(int i=0;i<12;i++)futures.add(executor.submit(()->post("/internal/v1/payments/"+paymentId+"/refunds",body,key(),id)));
            for(var future:futures)assertThat(future.get(15,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        assertThat(ledger(id,"REFUND")).isEqualTo(1);F.startOrder(jdbc("order"),ORDER_PASSWORD);waitState(id,"CANCELLED");stock(10,0);
    }
    @Test void newPaymentApplicationRecoversStartedSimulationWithoutDoubleDebit()throws Exception{
        String id=create("DELAYED_APPROVE",F.sku);await(()->paymentState(id,"UNKNOWN"),true);
        var started=db.queryForObject("SELECT started_at FROM payment_work w JOIN payments p ON p.payment_id=w.payment_id WHERE p.order_id=?",LocalDateTime.class,id);
        db.update("UPDATE payment_work w JOIN payments p ON p.payment_id=w.payment_id SET w.resolve_at=UTC_TIMESTAMP(3) WHERE p.order_id=?",id);
        var env=new StandardEnvironment();Map<String,Object> values=new HashMap<>();values.put("server.port",0);values.put("spring.datasource.url",jdbc("payment"));values.put("spring.datasource.username","payment_user");values.put("spring.datasource.password",MYSQL.getPassword());
        values.put("payment.worker.enabled",false);values.put("ORDER_SERVICE_URL",F.orderLinkUrl());values.put("ORDER_TO_PAYMENT_TOKEN_SHA256",BaselineFixture.hash(F.orderToken));values.put("PAYMENT_TO_ORDER_TOKEN",F.callbackToken);
        env.getPropertySources().addFirst(new MapPropertySource("paymentRestart",values));
        try(var restarted=new SpringApplicationBuilder(PaymentApplication.class).environment(env).run()){restarted.getBean(PaymentWorker.class).simulate();restarted.getBean(PaymentWorker.class).deliver();}
        waitState(id,"CONFIRMED");assertThat(ledger(id,"DEBIT")).isEqualTo(1);
        assertThat(db.queryForObject("SELECT started_at FROM payment_work w JOIN payments p ON p.payment_id=w.payment_id WHERE p.order_id=?",LocalDateTime.class,id)).isEqualTo(started);
    }
    @Test void zeroVndStillHasOneSimulatedTransaction()throws Exception{
        F.productDb.update("UPDATE products SET unit_price=0 WHERE product_id=?",F.sku);String id=create("APPROVE",F.sku);waitState(id,"CONFIRMED");
        assertThat(payment(id).get("amount").asLong()).isZero();assertThat(ledger(id,"DEBIT")).isEqualTo(1);stock(8,0);
    }
    @Test void reconciliationResumesOriginalClosureAfterFastRetryBudgetIsExhausted()throws Exception{
        String id=create("DELAYED_APPROVE",F.sku);await(()->paymentState(id,"UNKNOWN"),true);
        F.failPaymentLink.set(true);
        try{
            F.call(F.orderUrl(),"POST","/api/v1/orders/"+id+"/cancellations",F.customer,"{\"reason\":\"CUSTOMER_REQUESTED\"}",key(),corr(id));
            await(()->{
                F.orderDb.update("UPDATE order_progress SET next_attempt_at=UTC_TIMESTAMP(3) WHERE order_id=?",id);
                return F.orderDb.queryForObject("SELECT attempt_count>=4 FROM order_progress WHERE order_id=?",Boolean.class,id);
            },true);
            assertThat(state(id,"COMPENSATING")).isTrue();stock(10,0);
            String key=F.orderDb.queryForObject("SELECT action_key FROM order_actions WHERE order_id=? AND action='CLOSE'",String.class,id);
            F.failPaymentLink.set(false);
            await(()->{try{return payment(id).get("closureRequested").asBoolean();}catch(Exception e){throw new CompletionException(e);}},true);
            assertThat(F.orderDb.queryForObject("SELECT action_key FROM order_actions WHERE order_id=? AND action='CLOSE'",String.class,id)).isEqualTo(key);
            db.update("UPDATE payment_work w JOIN payments p ON p.payment_id=w.payment_id SET w.resolve_at=UTC_TIMESTAMP(3) WHERE p.order_id=?",id);
            waitState(id,"CANCELLED");assertThat(ledger(id,"REFUND")).isEqualTo(1);stock(10,0);
        }finally{F.failPaymentLink.set(false);}
    }
}
