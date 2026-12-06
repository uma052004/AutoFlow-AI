package ai.autoflow.approval;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class ApprovalRules {
    enum State { PENDING, APPROVED, REJECTED, REVISION_REQUESTED }
    enum Decision { APPROVE, REJECT, REQUEST_REVISION;
        State state() {
            return switch (this) {
                case APPROVE -> State.APPROVED;
                case REJECT -> State.REJECTED;
                case REQUEST_REVISION -> State.REVISION_REQUESTED;
            };
        }
    }

    static void review(State state, UUID author, UUID reviewer) {
        if (state != State.PENDING) throw conflict();
        if (author.equals(reviewer)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A different reviewer must decide this draft.");
        }
    }

    static void version(long current, int revision, Long supplied, Integer suppliedRevision) {
        if (supplied == null || suppliedRevision == null || supplied < 0 || suppliedRevision < 1) {
            throw bad("A valid approval version and draft revision are required.");
        }
        if (supplied != current || suppliedRevision != revision) throw conflict();
    }

    static String comment(String value, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) throw bad("Add a reviewer comment explaining your decision.");
            return null;
        }
        return text(value, 1000, "Comment");
    }

    static String text(String value, int limit, String name) {
        if (value == null || value.isBlank() || value.strip().length() > limit || value.indexOf(0) >= 0) {
            throw bad(name + " must contain between 1 and " + limit + " characters.");
        }
        return value.strip();
    }

    static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "The review changed or is closed. Refresh before continuing.");
    }

    static ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
