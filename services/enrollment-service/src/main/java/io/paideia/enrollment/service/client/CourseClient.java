package io.paideia.enrollment.service.client;

import java.util.UUID;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;

import io.paideia.enrollment.service.client.dto.CourseClientDTO;

@HttpExchange("/courses")
public interface CourseClient {

    @Retry(name = "courses")
    @CircuitBreaker(name = "courses")
    @Bulkhead(name = "courses", type = Bulkhead.Type.SEMAPHORE)
    @GetExchange("/{id}")
    CourseClientDTO findById(@PathVariable("id") UUID courseId);
}
