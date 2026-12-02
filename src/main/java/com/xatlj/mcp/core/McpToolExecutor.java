package com.xatlj.mcp.core;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.type.TypeFactory;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import javax.validation.*;
import javax.validation.executable.ExecutableValidator;
import java.lang.reflect.*;
import java.util.*;

// 核心：工具执行器
public class McpToolExecutor {
    private final ObjectMapper mapper;
    private final Validator validator;

    public McpToolExecutor(ObjectMapper mapper,Validator validator){this.mapper=mapper;this.validator=validator;}

    public Object execute(McpToolDefinition tool, Map<String,Object> args, HttpServletRequest request, HttpServletResponse response) throws Exception {
        if(args==null)args=Collections.emptyMap();
        // 复制参数，避免修改 Endpoint 传入的原始 Map
        Map<String, Object> actualArgs =
                new HashMap<String, Object>(args);
        HttpServletRequest actualRequest = request;
        // 自动分页参数
        if (tool.isPaginationEnabled()) {
            Integer pageNum = getIntegerArgument(
                    actualArgs.remove("pageNum"),
                    "pageNum"
            );
            Integer pageSize = getIntegerArgument(
                    actualArgs.remove("pageSize"),
                    "pageSize"
            );
            if (pageNum != null && pageNum < 1) {
                throw new McpValidationException(
                        "pageNum must be greater than or equal to 1");
            }
            if (pageSize != null && pageSize < 1) {
                throw new McpValidationException(
                        "pageSize must be greater than or equal to 1");
            }
            // 限制单次查询最大页大小，避免 Agent 请求过大数据量
            if (pageSize != null && pageSize > 500) {
                throw new McpValidationException(
                        "pageSize must not exceed 500");
            }
            actualRequest = new PaginationRequestWrapper(
                    request,
                    pageNum,
                    pageSize
            );
        }
        Set<String> known = new HashSet<String>();
        Object[] values = new Object[tool.getMethod().getParameterCount()];
        // 两个独立索引
        int businessIndex = 0;
        java.lang.reflect.Parameter[] methodParameters =
                tool.getMethod().getParameters();
        for(int methodIndex=0;methodIndex<methodParameters.length;methodIndex++){
            Class<?> parameterType = methodParameters[methodIndex].getType();
            // 1. Servlet Request
            if (ServletRequest.class.isAssignableFrom(parameterType)) {
                if (!parameterType.isInstance(request)) {
                    throw new IllegalArgumentException(
                            "Unsupported ServletRequest parameter type: "
                                    + parameterType.getName());
                }
                values[methodIndex] = actualRequest;
                continue;
            }
            // 2. Servlet Response
            if (ServletResponse.class.isAssignableFrom(parameterType)) {
                if (!parameterType.isInstance(response)) {
                    throw new IllegalArgumentException(
                            "Unsupported ServletResponse parameter type: "
                                    + parameterType.getName());
                }
                values[methodIndex] = response;
                continue;
            }
            // 3. HttpSession
            if (HttpSession.class.isAssignableFrom(parameterType)) {
                HttpSession session = actualRequest.getSession(false);

                if (session != null && !parameterType.isInstance(session)) {
                    throw new IllegalArgumentException(
                            "Unsupported HttpSession parameter type: "
                                    + parameterType.getName());
                }

                values[methodIndex] = session;
                continue;
            }
            // 4. MCP 业务参数
            if (businessIndex >= tool.getParameters().size()) {
                throw new IllegalStateException(
                        "MCP parameter definition mismatch: " + tool.getMethod());
            }

            McpToolDefinition.ParameterDefinition p=tool.getParameters().get(businessIndex);
            known.add(p.getName());
            Object raw=actualArgs.get(p.getName());
            if(raw==null&&p.isRequired())throw new McpValidationException("Missing required argument: "+p.getName());
            JavaType jt=mapper.getTypeFactory().constructType(p.getGenericType());
            values[methodIndex]=raw==null?null:mapper.convertValue(raw,jt);
            businessIndex++;
        }
        // 检查参数定义数量是否匹配
        if (businessIndex != tool.getParameters().size()) {
            throw new IllegalStateException(
                    "MCP parameter definition count mismatch: " + tool.getMethod());
        }
        for(String key:actualArgs.keySet())if(!known.contains(key))throw new McpValidationException("Unknown argument: "+key);

        if (validator != null) {
            ExecutableValidator ev = validator.forExecutables();
            // 校验 Java 方法的全部参数，包含 Servlet 参数位置
            Set<ConstraintViolation<Object>> violations =
                    (Set) ev.validateParameters(
                            tool.getBean(),
                            tool.getMethod(),
                            values
                    );
            if (!violations.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (ConstraintViolation<Object> v : violations) {
                    if (sb.length() > 0) {
                        sb.append("; ");
                    }
                    sb.append(v.getPropertyPath())
                            .append(": ")
                            .append(v.getMessage());
                }
                throw new McpValidationException(sb.toString());
            }
            // 只对 MCP 业务参数进行对象级校验
            for (int i = 0; i < methodParameters.length; i++) {
                Class<?> parameterType = methodParameters[i].getType();

                boolean servletParameter =
                        ServletRequest.class.isAssignableFrom(parameterType)
                                || ServletResponse.class.isAssignableFrom(parameterType)
                                || HttpSession.class.isAssignableFrom(parameterType);
                if (servletParameter) {
                    continue;
                }
                Object value = values[i];

                if (value != null) {
                    Set<ConstraintViolation<Object>> nested =
                            (Set) validator.validate(value);
                    if (!nested.isEmpty()) {
                        StringBuilder sb = new StringBuilder();

                        for (ConstraintViolation<Object> v : nested) {
                            if (sb.length() > 0) {
                                sb.append("; ");
                            }
                            sb.append(v.getPropertyPath())
                                    .append(": ")
                                    .append(v.getMessage());
                        }
                        throw new McpValidationException(sb.toString());
                    }
                }
            }
        }

        org.springframework.web.context.request.RequestAttributes previousAttributes =
                RequestContextHolder.getRequestAttributes();
        ServletRequestAttributes currentAttributes =
                new ServletRequestAttributes(
                        actualRequest,
                        response
                );
        try {
            // 让若依 ServletUtils 等工具能够获取当前 MCP 请求
            RequestContextHolder.setRequestAttributes(currentAttributes);
            return tool.getMethod().invoke(
                    tool.getBean(),
                    values
            );
        } catch (InvocationTargetException e) {
            Throwable t = e.getTargetException();
            if (t instanceof Exception) {
                throw (Exception) t;
            }
            throw new RuntimeException(t);
        } finally {
            // 清理请求上下文，避免线程复用污染
            currentAttributes.requestCompleted();
            if (previousAttributes != null) {
                RequestContextHolder.setRequestAttributes(
                        previousAttributes
                );
            } else {
                RequestContextHolder.resetRequestAttributes();
            }
        }
    }
    private Integer getIntegerArgument(Object value, String name) {
        if (value == null) {
            return null;
        }
        try {
            java.math.BigDecimal number =
                    new java.math.BigDecimal(String.valueOf(value));
            return number.intValueExact();
        } catch (Exception e) {
            throw new McpValidationException(
                    name + " must be an integer");
        }
    }
    private String join(List<String> s){StringBuilder b=new StringBuilder();for(String x:s){if(b.length()>0)b.append("; ");b.append(x);}return b.toString();}
}
