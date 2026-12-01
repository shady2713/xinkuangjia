package com.basicframework.framework.web.core.handler;

import com.basicframework.framework.common.exception.ServiceException;
import com.basicframework.framework.common.pojo.CommonResult;
import jakarta.validation.ValidationException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.nio.charset.StandardCharsets;

import static com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR;
import static com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.METHOD_NOT_ALLOWED;
import static com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static com.basicframework.framework.common.exception.enums.GlobalErrorCodeConstants.UNAUTHORIZED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 {@link GlobalExceptionHandler} 对全量 Spring MVC / Security / 业务异常的脱敏转换契约。
 *
 * @author shady
 */
class GlobalExceptionHandlerCoreTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler("basic-framework-server");

    @Test
    void translatesAllMvcSecurityValidationAndFallbackExceptionsSafely() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/admin-api/demo");

        assertThat(handler.allExceptionHandler(req, new MissingServletRequestParameterException("id", "Long")).getCode())
                .isEqualTo(BAD_REQUEST.getCode());
        assertThat(handler.allExceptionHandler(req, new MissingServletRequestPartException("file")).getCode())
                .isEqualTo(BAD_REQUEST.getCode());
        assertThat(handler.allExceptionHandler(req, new HttpMessageNotReadableException(
                "bad json", new MockHttpInputMessage("{}".getBytes(StandardCharsets.UTF_8)))).getCode())
                .isEqualTo(BAD_REQUEST.getCode());

        BeanPropertyBindingResult binding = new BeanPropertyBindingResult(new Object(), "req");
        binding.addError(new FieldError("req", "name", "不能为空"));
        CommonResult<?> bindRes = handler.allExceptionHandler(req, new BindException(binding));
        assertThat(bindRes.getCode()).isEqualTo(BAD_REQUEST.getCode());
        assertThat(bindRes.getMsg()).contains("不能为空");

        assertThat(handler.allExceptionHandler(req, new ValidationException("参数无效")).getCode())
                .isEqualTo(BAD_REQUEST.getCode());
        assertThat(handler.allExceptionHandler(req, new MaxUploadSizeExceededException(1024L)).getCode())
                .isEqualTo(BAD_REQUEST.getCode());
        assertThat(handler.allExceptionHandler(req, new NoHandlerFoundException("GET", "/missing", HttpHeaders.EMPTY)).getCode())
                .isEqualTo(NOT_FOUND.getCode());
        assertThat(handler.allExceptionHandler(req, new NoResourceFoundException(HttpMethod.GET, "/missing.js")).getCode())
                .isEqualTo(NOT_FOUND.getCode());
        assertThat(handler.allExceptionHandler(req, new HttpRequestMethodNotSupportedException("DELETE")).getCode())
                .isEqualTo(METHOD_NOT_ALLOWED.getCode());
        assertThat(handler.allExceptionHandler(req, new HttpMediaTypeNotSupportedException("text/plain not supported")).getCode())
                .isEqualTo(BAD_REQUEST.getCode());

        ServiceException biz = new ServiceException(1002003001, "业务错误");
        CommonResult<?> bizRes = handler.allExceptionHandler(req, biz);
        assertThat(bizRes.getCode()).isEqualTo(1002003001);
        assertThat(bizRes.getMsg()).isEqualTo("业务错误");

        assertThat(handler.allExceptionHandler(req, new BadCredentialsException("bad")).getCode())
                .isEqualTo(UNAUTHORIZED.getCode());
        assertThat(handler.allExceptionHandler(req, new AccessDeniedException("denied")).getCode())
                .isEqualTo(FORBIDDEN.getCode());

        // 未知异常不向前端泄露内部堆栈细节
        CommonResult<?> fallback = handler.allExceptionHandler(req, new RuntimeException("SQL secret leak"));
        assertThat(fallback.getCode()).isEqualTo(INTERNAL_SERVER_ERROR.getCode());
        assertThat(fallback.getMsg()).doesNotContain("SQL secret leak");
    }
}
