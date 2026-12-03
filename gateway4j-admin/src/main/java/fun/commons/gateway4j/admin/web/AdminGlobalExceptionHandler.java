package fun.commons.gateway4j.admin.web;

import fun.commons.framework4j.accesstoken.exception.AuthException;
import fun.commons.framework4j.api.ApiCode;
import fun.commons.framework4j.web.ApiError;
import fun.commons.framework4j.web.ApiResponse;
import fun.commons.framework4j.web.TraceContext;
import fun.commons.framework4j.web.exception.GlobalExceptionHandler;
import fun.commons.gateway4j.common.exception.BusinessException;
import io.lettuce.core.RedisCommandTimeoutException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ElementKind;
import jakarta.validation.Path;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.exceptions.PersistenceException;
import org.mybatis.spring.MyBatisSystemException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 管理后台统一异常处理。
 * <p>
 * 继承 framework4j-web 的 {@link GlobalExceptionHandler}（注册本 Bean 后其
 * ConditionalOnMissingBean 自动装配退避，保留全部默认处理器），并补齐：
 * <ul>
 *   <li>{@link BusinessException}（gateway4j 106xx 业务码）→ 统一信封失败响应，
 *       修复业务异常落入兜底 500「系统繁忙」的问题（D10）。</li>
 *   <li>参数校验异常（D9）：字段级 errors 键转换为 API 契约的 snake_case
 *       （Hibernate 属性路径为 routeName → 前端表单键 route_name），并把类级约束
 *       （如 BACKEND 路由 path/upstream_url 必填）还原为对应字段。</li>
 *   <li>瞬时基础设施异常（S14-B3）：Redis/PG 等本机依赖抖动抛出的 Spring DAO 瞬时
 *       资源异常（QueryTimeout / 连接失败，含 cause 链穿透，如 MyBatis
 *       PersistenceException 包裹形态）与 lettuce Redis 命令超时 → HTTP 200 +
 *       10001「系统繁忙」稳定信封，日志降为 WARN 一行；客户端已断开
 *       （AsyncRequestNotUsableException）→ WARN 一行、不写响应体。</li>
 * </ul>
 */
@Slf4j
@RestControllerAdvice
public class AdminGlobalExceptionHandler extends GlobalExceptionHandler {

    /** 与 framework4j 全局处理器一致的字段错误子码表（key = 校验注解简单名）。 */
    private static final Map<String, String> ANNOTATION_ERROR_CODE_MAP = Map.ofEntries(
            Map.entry("NotBlank", "REQUIRED_MISSING"),
            Map.entry("NotNull", "REQUIRED_MISSING"),
            Map.entry("NotEmpty", "REQUIRED_MISSING"),
            Map.entry("Email", "FORMAT_INVALID"),
            Map.entry("Pattern", "FORMAT_INVALID"),
            Map.entry("Min", "OUT_OF_RANGE"),
            Map.entry("Max", "OUT_OF_RANGE"),
            Map.entry("Size", "OUT_OF_RANGE"),
            Map.entry("DecimalMin", "OUT_OF_RANGE"),
            Map.entry("DecimalMax", "OUT_OF_RANGE"),
            Map.entry("Positive", "OUT_OF_RANGE"),
            Map.entry("PositiveOrZero", "OUT_OF_RANGE"),
            Map.entry("Negative", "OUT_OF_RANGE"),
            Map.entry("NegativeOrZero", "OUT_OF_RANGE"));

    /**
     * 认证异常（token 缺失/无效/过期/签名校验失败，102xx 认证类错误码）→ HTTP 401。
     * <p>
     * framework4j-accesstoken 的 {@code TokenInterceptor} 在 preHandle 阶段抛出
     * {@link AuthException}，framework4j-web v1.2.1 的默认处理器无对应分支，
     * 此前落入 {@code Exception} 兜底返回 500「系统繁忙」（D22）——前端 401 →
     * 静默 refresh → 重放链路因此无法触发。仅映射认证类异常，真正的服务器异常
     * 仍走 500 兜底。信封业务码沿用异常自带 code（10200 未认证/10201 过期/
     * 10202 签名校验失败/10207 格式错误），message 为拦截器给出的友好文案。
     */
    @ExceptionHandler(AuthException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public ApiResponse<?> handleAuthException(AuthException e) {
        log.warn("[认证异常] code={}, message={}", e.getCode(), e.getMessage());
        String message = e.getMessage() != null && !e.getMessage().isBlank()
                ? e.getMessage() : "认证失败，请重新登录";
        return ApiResponse.fail(e.getCode(), message);
    }

    /**
     * gateway4j 业务异常（ErrorCode 106xx 业务自定义段）→ 信封失败响应，HTTP 200。
     */
    @ExceptionHandler(BusinessException.class)
    @ResponseStatus(HttpStatus.OK)
    public ApiResponse<?> handleBusinessException(BusinessException e) {
        log.warn("[业务异常] code={}, message={}", e.getCode(), e.getMessage());
        return ApiResponse.fail(e.getCode(), e.getMessage());
    }

    /**
     * 瞬时基础设施异常（S14-B3）→ HTTP 200 + 10001「系统繁忙」稳定信封，data=null。
     * <p>
     * 本机 Docker 端口转发抖动等场景下，PostgreSQL 超时被 spring-tx 翻译为
     * {@link QueryTimeoutException}（{@code TransientDataAccessException} 的直接子类），
     * 连接失败为 {@code CannotGetJdbcConnectionException}（{@link DataAccessResourceFailureException}
     * 子类，spring-data-redis 3.x 的 {@code RedisConnectionFailureException} 同样继承后者），
     * lettuce 的 {@link RedisCommandTimeoutException} 则在 Spring DAO 体系之外。framework4j-web
     * v1.10.1 的 {@code DataAccessExceptionAdvice} 只接管 DuplicateKey / BadSqlGrammar /
     * DataIntegrityViolation，上述类型此前全部落入 {@code handleException(Exception)} 兜底 →
     * ERROR + HTTP 500；HTTP 状态不稳定导致前端的信封分类与退避重试（code=10001）失效。
     * <p>
     * 包装层必须显式声明：Spring 的 {@code @ExceptionHandler} 解析沿异常类层级向上找最近
     * 已映射祖先类型（{@code PersistenceException} → {@code Exception} 即命中兜底），
     * <b>不会</b>再下钻 cause 链，因此 MyBatis/MP 的统一包装
     * {@link PersistenceException} / {@link MyBatisSystemException} 必须列入注解并由
     * {@link #findTransientInfraCause} 穿透 cause 链判定；判定未命中瞬时类型时原样复刻
     * framework4j 兜底语义（ERROR 两行 + HTTP 500 + 10001），不吞掉真实故障。
     * 未列出的异常（NPE、IllegalState 等）不受本分支影响。日志：瞬时故障降为 WARN 一行
     * （类型 + 命中根因 + 路径 + traceId），堆栈仅 DEBUG。鉴权（102xx）与业务（106xx）路径零改动。
     */
    @ExceptionHandler({QueryTimeoutException.class,
            TransientDataAccessResourceException.class,
            DataAccessResourceFailureException.class,
            RecoverableDataAccessException.class,
            RedisCommandTimeoutException.class,
            PersistenceException.class,
            MyBatisSystemException.class})
    public ResponseEntity<ApiResponse<?>> handleTransientInfraException(Exception e, HttpServletRequest request) {
        Throwable infraCause = findTransientInfraCause(e);
        if (infraCause == null) {
            // 包装层不含瞬时类型（如真实 SQL 语法错误）：保持 framework4j 兜底语义
            log.error("[系统异常] 兜底捕获，实际异常类型: {}", e.getClass().getName(), e);
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.fail(ApiCode.SYSTEM_BUSY, "系统繁忙，请稍后重试"));
        }
        log.warn("[瞬时基础设施异常] type={}, infraCause={}, path={}, traceId={}",
                e.getClass().getName(), infraCause.getClass().getName(),
                request.getRequestURI(), TraceContext.getTraceId());
        log.debug("[瞬时基础设施异常] 堆栈", e);
        return ResponseEntity.ok(ApiResponse.fail(ApiCode.SYSTEM_BUSY, "系统繁忙，请稍后重试"));
    }

    /** 瞬时基础设施异常类型表（cause 链判定与注解声明保持一致）。 */
    private static final List<Class<? extends Throwable>> TRANSIENT_INFRA_EXCEPTION_TYPES = List.of(
            QueryTimeoutException.class,
            TransientDataAccessResourceException.class,
            DataAccessResourceFailureException.class,
            RecoverableDataAccessException.class,
            RedisCommandTimeoutException.class);

    /**
     * 穿透 cause 链寻找瞬时基础设施异常（MyBatis/MP 包装形态：
     * {@code PersistenceException} 包 {@code QueryTimeoutException} 等）。
     */
    private static Throwable findTransientInfraCause(Throwable t) {
        while (t != null) {
            for (Class<? extends Throwable> type : TRANSIENT_INFRA_EXCEPTION_TYPES) {
                if (type.isInstance(t)) {
                    return t;
                }
            }
            t = (t.getCause() == t) ? null : t.getCause(); // NOPMD CompareObjectsWithEquals,AvoidReassigningParameters cause 链防环游标（引用同一性判断 + 有意复写入参）
        }
        return null;
    }

    /**
     * 客户端已断开（S14-B3）→ WARN 一行，返回 void（requestHandled）不写响应体。
     * <p>
     * 前端刷新/断网时响应已不可用，此前落入 {@code handleException(Exception)} 兜底：ERROR
     * 一行 + 尝试写 500 信封失败，再叠加 {@code ExceptionHandlerExceptionResolver} 的
     * "Failure in @ExceptionHandler" WARN —— 控制台双份噪音。返回 void 后不再尝试写 body。
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleAsyncRequestNotUsable(AsyncRequestNotUsableException e, HttpServletRequest request) {
        log.warn("[客户端已断开] type={}, path={}, traceId={}（响应已不可用，不写响应体）",
                e.getClass().getName(), request.getRequestURI(), TraceContext.getTraceId());
    }

    /**
     * 参数校验异常（D9）：返回 PARAM_ERROR + 字段级 errors（键为 snake_case 字段名）。
     */
    @Override
    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    @ResponseStatus(HttpStatus.OK)
    public ApiResponse<?> handleValidationException(Exception e) {
        // S20-B3 BC_UNCONFIRMED_CAST：instanceof 链确认类型（MANVE 是 BindException 子类，
        // Spring 按 @ExceptionHandler 声明路由，二者必居其一；兜底防御）
        BindingResult bindingResult;
        if (e instanceof MethodArgumentNotValidException manve) {
            bindingResult = manve.getBindingResult();
        } else if (e instanceof BindException be) {
            bindingResult = be.getBindingResult();
        } else {
            throw new IllegalStateException("Unexpected validation exception: " + e.getClass().getName());
        }

        List<ApiError> errors = new ArrayList<>();
        for (ObjectError oe : bindingResult.getAllErrors()) {
            ConstraintViolation<?> violation = unwrap(oe);
            errors.add(new ApiError(
                    resolveField(oe, violation),
                    resolveCode(oe, violation),
                    oe.getDefaultMessage(),
                    resolveRejectedValue(oe, violation)));
        }
        log.warn("[参数校验异常] {}", errors);
        return ApiResponse.fail(ApiCode.PARAM_ERROR, errors);
    }

    private ConstraintViolation<?> unwrap(ObjectError oe) {
        try {
            return oe.unwrap(ConstraintViolation.class);
        } catch (Exception e) {
            return null;
        }
    }

    private String resolveField(ObjectError oe, ConstraintViolation<?> violation) {
        String property = null;
        if (oe instanceof FieldError fe && fe.getField() != null && !fe.getField().isBlank()) {
            property = fe.getField();
        }
        if (property == null && violation != null) {
            // 类级约束：取属性路径上最后一个 PROPERTY 节点（校验器用 addPropertyNode 报告字段）
            for (Path.Node node : violation.getPropertyPath()) {
                if (node.getKind() == ElementKind.PROPERTY) {
                    property = node.getName();
                }
            }
        }
        return property != null ? toSnakeCase(property) : null;
    }

    private String resolveCode(ObjectError oe, ConstraintViolation<?> violation) {
        if (violation != null && violation.getConstraintDescriptor() != null
                && violation.getConstraintDescriptor().getAnnotation() != null) {
            String annotation = violation.getConstraintDescriptor().getAnnotation()
                    .annotationType().getSimpleName();
            return ANNOTATION_ERROR_CODE_MAP.getOrDefault(annotation, "INVALID");
        }
        if (oe instanceof FieldError fe && fe.getCode() != null) {
            return ANNOTATION_ERROR_CODE_MAP.getOrDefault(fe.getCode(), "INVALID");
        }
        return "INVALID";
    }

    private Object resolveRejectedValue(ObjectError oe, ConstraintViolation<?> violation) {
        if (oe instanceof FieldError fe) {
            return fe.getRejectedValue();
        }
        return violation != null ? violation.getInvalidValue() : null;
    }

    private static String toSnakeCase(String property) {
        return property.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }
}
