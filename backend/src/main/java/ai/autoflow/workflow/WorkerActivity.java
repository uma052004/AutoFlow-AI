package ai.autoflow.workflow;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Keeps leased workers responsive during API activity and throttles idle database claims. */
@Component
public final class WorkerActivity extends OncePerRequestFilter {
    private static final long ACTIVE_WINDOW = TimeUnit.SECONDS.toNanos(120);
    private final long quietPoll;
    private volatile long lastActivity = System.nanoTime();

    public WorkerActivity(@Value("${autoflow.worker.quiet-poll-ms:0}") long quietPollMs) {
        quietPoll = TimeUnit.MILLISECONDS.toNanos(quietPollMs);
    }

    public Poll newPoll() {
        return new Poll();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return quietPoll <= 0 || !request.getServletPath().startsWith("/api/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        lastActivity = System.nanoTime();
        chain.doFilter(request, response);
    }

    public final class Poll {
        private long lastPoll = System.nanoTime();

        public boolean due() {
            long now = System.nanoTime();
            if (quietPoll > 0 && now - lastActivity >= ACTIVE_WINDOW && now - lastPoll < quietPoll) {
                return false;
            }
            lastPoll = now;
            return true;
        }

        public void worked() {
            lastActivity = System.nanoTime();
        }
    }
}
