package org.icu.registry.api;

import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletRequest;
import java.util.Set;

@Controller
public class FrontendController {

    /** 仅 POST 的 API 路径：GET 时应 405，而不是被 SPA 吞成 404/HTML */
    private static final Set<String> POST_ONLY_API = Set.of(
            "/api/phenotypes/run",
            "/api/phenotypes/score",
            "/api/phenotypes/trajectory-pilot/run",
            "/api/etl/cohort",
            "/api/etl/details",
            "/api/etl/run"
    );

    /** 显式前端路由（与 app.routes.ts 对齐） */
    @GetMapping({"/", "/overview", "/roster", "/quality", "/export", "/export/quick", "/export/template",
            "/phenotypes", "/trajectory-pilot", "/patients/{id}"})
    public String index() {
        return "forward:/index.html";
    }

    /**
     * SPA 回退：无扩展名的前端路径交给 Angular。
     * /api/** 不进 SPA：文件路径 + Accept 不匹配 → 406；POST-only GET → 405；其余 → 404。
     */
    @GetMapping({"/{path:[^\\.]*}", "/{path:[^\\.]*}/**"})
    public String spaFallback(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri.startsWith("/api/") || uri.startsWith("/error")) {
            String last = uri.substring(uri.lastIndexOf('/') + 1);
            // 走到 SPA 说明 produces 未命中（如 CSV + Accept: application/json）
            if (last.contains(".")) {
                throw new ResponseStatusException(HttpStatus.NOT_ACCEPTABLE,
                        "Resource at " + uri + " is not compatible with the Accept header");
            }
            if (POST_ONLY_API.contains(uri)) {
                throw new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED,
                        "Method " + HttpMethod.POST + " is not supported");
            }
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return "forward:/index.html";
    }
}
