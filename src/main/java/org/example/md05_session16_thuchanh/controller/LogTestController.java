package org.example.md05_session16_thuchanh.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LogTestController {

    private static final Logger log = LoggerFactory.getLogger(LogTestController.class);

    /**
     * In log INFO, WARN rồi ném exception để xem stacktrace trong JSON (profile prod)
     * hoặc trên console (profile dev). Cả 3 dòng log có cùng traceId.
     */
    @GetMapping("/test-log")
    public String testLog() {
        log.info("Nhận request /test-log, bắt đầu xử lý đơn hàng orderId={}", 1001);
        log.warn("Tồn kho sản phẩm productId={} sắp hết, chỉ còn {} sản phẩm", 42, 3);
        throw new IllegalStateException("Lỗi giả lập khi xử lý đơn hàng orderId=1001");
    }
}
