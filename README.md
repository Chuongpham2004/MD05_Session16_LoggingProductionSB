# MD05 Session 16 – Thực hành: Hệ thống Logging chuẩn Production cho Microservice

Cấu hình Logback cho một service Spring Boot của nền tảng thương mại điện tử:

| Yêu cầu | Cách đáp ứng |
|---|---|
| Dev: log ra Console để dễ debug | `ConsoleAppender`, pattern plaintext có màu (`%clr`) |
| Prod: log cuộn ra file JSON để đẩy lên ELK | `RollingFileAppender` + `LogstashEncoder`, cuộn theo ngày và dung lượng |
| Mọi log request có `traceId` | `TraceIdFilter` gắn UUID vào MDC |
| Prod dùng Async Logging | `AsyncAppender` bọc ngoài `RollingFileAppender` |

## Công nghệ

| Thành phần | Phiên bản |
|---|---|
| Java (toolchain) | 17 |
| Spring Boot | 4.2.0 (`spring-boot-starter-webmvc`) |
| Logback + SLF4J | theo Spring Boot |
| logstash-logback-encoder | 9.0 |
| Build | Gradle wrapper |

## Cấu trúc project

```
src/main/java/org/example/md05_session16_thuchanh/
├── Md05Session16ThuchanhApplication.java
├── filter/TraceIdFilter.java              # Bước 4: gắn traceId (UUID) vào MDC
├── controller/LogTestController.java      # Bước 5: API /test-log (INFO, WARN, ném Exception)
└── exception/GlobalExceptionHandler.java  # Log ERROR kèm stacktrace, trả JSON lỗi có traceId

src/main/resources/
├── application.yaml        # spring.profiles.active: prod
├── application-dev.yml     # spring.output.ansi.enabled: always (bật màu console)
└── logback-spring.xml      # Bước 1-4: profile dev và prod
```

## Phân tích từng bước

### Bước 1: `logback-spring.xml` với 2 profile

Dùng tên `logback-spring.xml` (không phải `logback.xml`) để Spring Boot nạp file sau khi đọc `application.yaml`. Nhờ vậy dùng được thẻ `<springProfile>` và `<springProperty>`.

```xml
<springProfile name="dev">  ... ConsoleAppender ... </springProfile>
<springProfile name="prod"> ... RollingFileAppender + AsyncAppender ... </springProfile>
```

Profile đang bật quyết định appender nào được tạo. Ở prod không có console appender nào, nên log chỉ đi vào file JSON.

### Bước 2: Profile `dev`: Console plaintext có màu

```
%clr(%d{yyyy-MM-dd HH:mm:ss.SSS}){faint} %clr(%5p) %clr([%X{traceId:-}]){magenta} %clr([%15.15t]){faint} %clr(%-40.40logger{39}){cyan} %clr(:){faint} %m%n%wEx
```

- `%clr` là converter của Spring Boot (nạp qua `defaults.xml`). Level có màu theo mức: INFO xanh lá, WARN vàng, ERROR đỏ.
- `application-dev.yml` đặt `spring.output.ansi.enabled: always` để luôn in màu, kể cả khi chạy qua Gradle hoặc terminal không tự nhận diện ANSI.
- `%X{traceId:-}` in traceId từ MDC. Log lúc khởi động không thuộc request nào nên để trống.
- Package của ứng dụng để level `DEBUG`, các thư viện khác để `INFO`.

### Bước 3: Profile `prod`: RollingFile + JSON + Async

```
root ──> ASYNC_JSON_FILE (AsyncAppender, queue 1024) ──> JSON_FILE (RollingFileAppender + LogstashEncoder) ──> logs/app.json
```

**RollingFileAppender**, dùng `SizeAndTimeBasedRollingPolicy`:

| Cấu hình | Giá trị | Ý nghĩa |
|---|---|---|
| `file` | `logs/app.json` | File đang ghi |
| `fileNamePattern` | `logs/app-%d{yyyy-MM-dd}.%i.json` | Sang ngày mới hoặc vượt dung lượng thì đổi tên file cũ |
| `maxFileSize` | `10MB` | Mỗi file tối đa 10MB |
| `maxHistory` | `30` | Giữ log 30 ngày |
| `totalSizeCap` | `3GB` | Giới hạn tổng dung lượng, chống đầy ổ đĩa |

**LogstashEncoder**: mỗi event là một dòng JSON (JSON Lines), Filebeat/Logstash đọc thẳng được, không cần grok. Encoder tự thêm mọi key trong MDC (`traceId`) thành field. Exception nằm trong field `stack_trace`. Thêm `customFields` `app_name` (lấy từ `spring.application.name`) và `env` để lọc trên Kibana.

**AsyncAppender**: thread xử lý request chỉ đưa event vào hàng đợi trong bộ nhớ rồi chạy tiếp. Một worker thread nền (`AsyncAppender-Worker-ASYNC_JSON_FILE`) encode JSON và ghi đĩa. Nhờ vậy IO ghi file không chặn luồng chính.

| Cấu hình | Giá trị | Lý do |
|---|---|---|
| `queueSize` | `1024` | Hàng đợi đủ lớn để hấp thụ lúc tải tăng đột biến |
| `discardingThreshold` | `0` | Mặc định khi queue còn dưới 20% chỗ trống, Logback bỏ log INFO/DEBUG. Đặt 0 để không bỏ |
| `neverBlock` | `true` | Nếu queue đầy thì bỏ log thay vì bắt thread nghiệp vụ chờ. Ưu tiên hiệu suất API |
| `includeCallerData` | `false` | Không lấy class/dòng code của nơi gọi log vì phải dựng stacktrace, rất tốn CPU |
| `maxFlushTime` | `5000` | Khi tắt app, chờ tối đa 5s để ghi nốt log còn trong queue |

MDC vẫn đúng khi ghi bất đồng bộ: Logback chụp lại MDC tại thời điểm tạo event, trên chính thread request, trước khi đưa vào queue.

### Bước 4: `TraceIdFilter`: gắn UUID vào MDC

- Kế thừa `OncePerRequestFilter`, `@Order(HIGHEST_PRECEDENCE)` để chạy đầu tiên. Chọn Filter thay vì Interceptor vì Filter bọc toàn bộ request, gồm cả DispatcherServlet và exception handler. Vì vậy dòng log ERROR cũng có traceId.
- Nếu request có header `X-Trace-Id` (do gateway hoặc service khác gửi) thì dùng lại, không thì sinh `UUID.randomUUID()`. Nhờ đó có thể trace xuyên nhiều service.
- Trả traceId về client qua response header `X-Trace-Id` và trong body lỗi. Người dùng báo lỗi kèm mã này, dev tìm ngay trên Kibana: `traceId:"..."`.
- `MDC.remove("traceId")` trong `finally`: Tomcat tái sử dụng thread, không xóa thì request sau sẽ dính traceId cũ.

Cấu hình XML in traceId: dev dùng `%X{traceId:-}` trong pattern. Prod không cần khai báo gì vì `LogstashEncoder` tự đưa MDC vào JSON.

### Bước 5: Controller `/test-log`

`GET /test-log` lần lượt:
1. `log.info(...)`
2. `log.warn(...)`
3. `throw new IllegalStateException(...)`

`GlobalExceptionHandler` (`@RestControllerAdvice`) bắt exception, gọi `log.error("...", ex)` (truyền exception làm tham số cuối để in stacktrace), rồi trả HTTP 500 dạng JSON có `traceId`. Cả 3 dòng log có cùng một traceId.

## Lệnh thực thi

> Các lệnh dưới đây dùng Git Bash. Trên PowerShell/CMD thay `./gradlew` bằng `.\gradlew.bat`.

### Build và test

```bash
./gradlew clean build
```

### Chạy profile prod (mặc định trong `application.yaml`)

```bash
./gradlew bootRun
# hoặc
./gradlew bootJar
java -jar build/libs/MD05_Session16_Thuchanh-0.0.1-SNAPSHOT.jar
```

Gọi API (Git Bash, cửa sổ khác):

```bash
curl -i http://localhost:8080/test-log
curl -i -H "X-Trace-Id: my-trace-123" http://localhost:8080/test-log   # dùng lại traceId từ upstream
```

Kiểm tra file log:

```bash
ls logs/                       # app.json
tail -n 3 logs/app.json
grep "<traceId>" logs/app.json # lọc toàn bộ log của 1 request
```

### Chạy profile dev

```bash
./gradlew bootRun --args='--spring.profiles.active=dev'
# hoặc
java -jar build/libs/MD05_Session16_Thuchanh-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev
```

## Kết quả chạy thực tế

### Prod: response

```
HTTP/1.1 500
X-Trace-Id: b1967fa0-d93e-490e-8f60-fabe87d87064
Content-Type: application/json

{"timestamp":"2026-12-08T13:44:33.803186300Z","status":500,"error":"Internal Server Error","path":"/test-log","traceId":"b1967fa0-d93e-490e-8f60-fabe87d87064"}
```

### Prod: `logs/app.json` (stack_trace rút gọn)

```json
{"@timestamp":"2026-12-08T20:44:33.8021847+07:00","@version":"1","message":"Nhận request /test-log, bắt đầu xử lý đơn hàng orderId=1001","logger_name":"org.example.md05_session16_thuchanh.controller.LogTestController","thread_name":"http-nio-8089-exec-2","level":"INFO","level_value":20000,"traceId":"b1967fa0-d93e-490e-8f60-fabe87d87064","app_name":"MD05_Session16_Thuchanh","env":"prod"}
{"@timestamp":"2026-12-08T20:44:33.8021847+07:00","@version":"1","message":"Tồn kho sản phẩm productId=42 sắp hết, chỉ còn 3 sản phẩm","logger_name":"org.example.md05_session16_thuchanh.controller.LogTestController","thread_name":"http-nio-8089-exec-2","level":"WARN","level_value":30000,"traceId":"b1967fa0-d93e-490e-8f60-fabe87d87064","app_name":"MD05_Session16_Thuchanh","env":"prod"}
{"@timestamp":"2026-12-08T20:44:33.8031863+07:00","@version":"1","message":"Lỗi khi xử lý GET /test-log","logger_name":"org.example.md05_session16_thuchanh.exception.GlobalExceptionHandler","thread_name":"http-nio-8089-exec-2","level":"ERROR","level_value":40000,"stack_trace":"java.lang.IllegalStateException: Lỗi giả lập khi xử lý đơn hàng orderId=1001\r\n\tat org.example.md05_session16_thuchanh.controller.LogTestController.testLog(LogTestController.java:21)\r\n\tat ...","traceId":"b1967fa0-d93e-490e-8f60-fabe87d87064","app_name":"MD05_Session16_Thuchanh","env":"prod"}
```

Kiểm tra bằng Python: cả 20 dòng trong `logs/app.json` đều parse được bằng `json.loads`. Field có trong dòng ERROR: `@timestamp, @version, message, logger_name, thread_name, level, level_value, stack_trace, traceId, app_name, env`.

`thread_name` là thread của Tomcat (`http-nio-...-exec-N`) dù file được ghi bởi worker của AsyncAppender. Điều này cho thấy metadata được chụp trên luồng request, còn việc ghi đĩa diễn ra ở luồng nền.

### Dev: console

Console in màu (ngày giờ mờ, INFO xanh lá, WARN vàng, ERROR đỏ, traceId tím, tên logger xanh lơ), kèm stacktrace dạng text:

```
2026-12-08 20:44:48.047  INFO [ecb2becb-5962-447b-8fbb-bc23dfc2b3f6] [nio-8089-exec-1] o.e.m.controller.LogTestController       : Nhận request /test-log, bắt đầu xử lý đơn hàng orderId=1001
2026-12-08 20:44:48.047  WARN [ecb2becb-5962-447b-8fbb-bc23dfc2b3f6] [nio-8089-exec-1] o.e.m.controller.LogTestController       : Tồn kho sản phẩm productId=42 sắp hết, chỉ còn 3 sản phẩm
2026-12-08 20:44:48.050 ERROR [ecb2becb-5962-447b-8fbb-bc23dfc2b3f6] [nio-8089-exec-1] o.e.m.exception.GlobalExceptionHandler   : Lỗi khi xử lý GET /test-log
java.lang.IllegalStateException: Lỗi giả lập khi xử lý đơn hàng orderId=1001
	at org.example.md05_session16_thuchanh.controller.LogTestController.testLog(LogTestController.java:21)
	...
```
