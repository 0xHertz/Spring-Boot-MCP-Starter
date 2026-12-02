package com.xatlj.mcp.core;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;

public class PaginationRequestWrapper extends HttpServletRequestWrapper {
    private final Map<String, String[]> parameters =
            new LinkedHashMap<String, String[]>();
    public PaginationRequestWrapper(
            HttpServletRequest request,
            Integer pageNum,
            Integer pageSize) {
        super(request);
        // 复制原始请求参数
        Map<String, String[]> original = request.getParameterMap();
        if (original != null) {
            parameters.putAll(original);
        }
        // MCP 参数覆盖同名 HTTP 参数
        if (pageNum != null) {
            parameters.put(
                    "pageNum",
                    new String[]{String.valueOf(pageNum)}
            );
        }
        if (pageSize != null) {
            parameters.put(
                    "pageSize",
                    new String[]{String.valueOf(pageSize)}
            );
        }
    }
    @Override
    public String getParameter(String name) {
        String[] values = parameters.get(name);
        if (values == null || values.length == 0) {
            return null;
        }
        return values[0];
    }

    @Override
    public String[] getParameterValues(String name) {
        return parameters.get(name);
    }

    @Override
    public Enumeration<String> getParameterNames() {
        return Collections.enumeration(parameters.keySet());
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        return Collections.unmodifiableMap(parameters);
    }
}