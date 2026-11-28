package io.paideia.enrollment.service.idempotency;

public record StoredHttpResponse(int statusCode, String contentType, String location, String body) {
}
