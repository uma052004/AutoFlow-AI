package ai.autoflow.identity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

final class LoginGuard extends OncePerRequestFilter {
    private final Clock clock;
    private final Map<String, Integer> attempts = new HashMap<>();
    private long minute = Long.MIN_VALUE;

    LoginGuard(Clock clock) {
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !("POST".equals(request.getMethod()) && "/api/v1/auth/login".equals(request.getServletPath()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!allow(request.getRemoteAddr())) {
            response.setHeader("Retry-After", "60");
            response.setStatus(429);
            return;
        }
        String email = request.getParameter("email");
        String password = request.getParameter("password");
        if (email == null || email.isBlank() || email.length() > 254 || password == null ||
                password.isEmpty() || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            response.setStatus(401);
            return;
        }
        chain.doFilter(request, response);
    }

    synchronized boolean allow(String address) {
        long now = clock.millis() / 60_000;
        if (now != minute) {
            attempts.clear();
            minute = now;
        }
        if (!attempts.containsKey(address) && attempts.size() >= 1024) {
            return false;
        }
        int used = attempts.getOrDefault(address, 0);
        if (used >= 12) {
            return false;
        }
        attempts.put(address, used + 1);
        return true;
    }
}
