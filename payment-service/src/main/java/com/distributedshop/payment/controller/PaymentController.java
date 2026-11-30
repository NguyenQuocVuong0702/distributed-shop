package com.distributedshop.payment.controller;

import com.distributedshop.payment.dto.*;
import com.distributedshop.payment.dto.PaymentRequests.*;
import com.distributedshop.payment.exception.ApiException;
import com.distributedshop.payment.security.CorrelationFilter;
import com.distributedshop.payment.service.PaymentService;
import com.distributedshop.payment.service.PaymentService.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Collections;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1/payments")
public class PaymentController {
    private final PaymentService service;
    public PaymentController(PaymentService service){this.service=service;}
    @PostMapping(consumes="application/json")
    public ResponseEntity<String> create(@Valid @RequestBody Create request,HttpServletRequest http){return response(service.create(context(http),http.getRequestURI(),key(http),request));}
    @GetMapping("/{paymentId}")
    public ApiResponse<PaymentView> get(@PathVariable String paymentId){UuidValue.parse(paymentId);return ApiResponse.of(service.get(paymentId,false));}
    @GetMapping("/by-order/{orderId}")
    public ApiResponse<PaymentView> byOrder(@PathVariable String orderId){UuidValue.parse(orderId);return ApiResponse.of(service.get(orderId,true));}
    @PostMapping(value="/closures",consumes="application/json")
    public ResponseEntity<String> close(@Valid @RequestBody Closure request,HttpServletRequest http){return response(service.close(context(http),http.getRequestURI(),key(http),request));}
    @PostMapping(value="/{paymentId}/refunds",consumes="application/json")
    public ResponseEntity<String> refund(@PathVariable String paymentId,@Valid @RequestBody Refund request,HttpServletRequest http){UuidValue.parse(paymentId);return response(service.refund(context(http),http.getRequestURI(),key(http),paymentId,request));}
    private Context context(HttpServletRequest request){return new Context(request.getUserPrincipal().getName(),(String)request.getAttribute(CorrelationFilter.ATTRIBUTE));}
    private String key(HttpServletRequest request){
        var keys=Collections.list(request.getHeaders("Idempotency-Key"));
        if(keys.isEmpty())throw new ApiException(400,"IDEMPOTENCY_KEY_REQUIRED","Yêu cầu Idempotency-Key.");
        if(keys.size()!=1||!keys.getFirst().matches("[A-Za-z0-9._:-]{16,128}"))throw new ApiException(400,"INVALID_HEADER","Idempotency-Key không hợp lệ.");
        return keys.getFirst();
    }
    private ResponseEntity<String> response(Outcome result){
        var response=ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON);
        if(result.location()!=null)response.header("Location",result.location());if(result.replayed())response.header("Idempotency-Replayed","true");
        if(result.status()==409&&result.body().contains("\"REQUEST_IN_PROGRESS\""))response.header("Retry-After","1");return response.body(result.body());
    }
}
