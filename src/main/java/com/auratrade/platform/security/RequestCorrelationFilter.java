package com.auratrade.platform.security;

import com.auratrade.platform.audit.AuditLog;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/** Assigns an application-owned ID before authentication and clears it after the request. */
final class RequestCorrelationFilter extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String id = UUID.randomUUID().toString();
    String previous = MDC.get(AuditLog.CORRELATION_ID);
    MDC.put(AuditLog.CORRELATION_ID, id);
    response.setHeader("X-Correlation-ID", id);
    try {
      chain.doFilter(request, response);
    } finally {
      if (previous == null) {
        MDC.remove(AuditLog.CORRELATION_ID);
      } else {
        MDC.put(AuditLog.CORRELATION_ID, previous);
      }
    }
  }
}
