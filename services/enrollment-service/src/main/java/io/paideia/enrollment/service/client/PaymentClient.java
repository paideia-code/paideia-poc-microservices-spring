package io.paideia.enrollment.service.client;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import io.paideia.enrollment.service.client.dto.PaymentClientRequestDTO;
import io.paideia.enrollment.service.client.dto.PaymentClientResponseDTO;

@HttpExchange("/payments")
public interface PaymentClient {

    @PostExchange(contentType = "application/json")
    PaymentClientResponseDTO process(@RequestBody PaymentClientRequestDTO request, @RequestHeader(name = "X-Payment-Simulation", required = false) String paymentSimulation);
}
