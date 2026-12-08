package org.example.md05_session16_thuchanh.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Gắn traceId (UUID) vào MDC cho mỗi HTTP request.
 * <p>
 * Dùng Filter (chạy trước DispatcherServlet) thay vì Interceptor để traceId bao trùm toàn bộ request,
 * kể cả phần log của exception handler. MDC lưu theo ThreadLocal nên mọi dòng log trên thread
 * xử lý request (Controller -> Service -> ExceptionHandler) đều tự có traceId.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String TRACE_ID = "traceId";
    public static final String TRACE_HEADER = "X-Trace-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Gateway/service phía trước đã gửi traceId thì dùng lại để trace xuyên nhiều service
        String traceId = request.getHeader(TRACE_HEADER);
        if (!StringUtils.hasText(traceId)) {
            traceId = UUID.randomUUID().toString();
        }
        MDC.put(TRACE_ID, traceId);
        // Trả traceId cho client: khi báo lỗi chỉ cần gửi mã này để tìm log
        response.setHeader(TRACE_HEADER, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            // Bắt buộc: thread của Tomcat được tái sử dụng, không xóa thì request sau dính traceId cũ
            MDC.remove(TRACE_ID);
        }
    }
}
