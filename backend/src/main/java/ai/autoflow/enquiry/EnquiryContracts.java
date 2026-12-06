package ai.autoflow.enquiry;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class EnquiryContracts {
    private EnquiryContracts() {}

    public enum Source { EMAIL, WEB, PHONE, CHAT, OTHER }
    public enum Category { GENERAL, BILLING, TECHNICAL_SUPPORT, ACCOUNT, FEEDBACK }
    public enum Priority { LOW, NORMAL, HIGH, URGENT }

    public record Intake(String customerName, String customerEmail, String subject, String message,
                         Source source, Category category, Priority priority, UUID departmentId) {
        Intake normalized() {
            String email = required(customerEmail, "Customer email", 254);
            if (!email.matches("[^\\s@]+@[^\\s@.]+(?:\\.[^\\s@.]+)+")) {
                throw invalid("Enter a valid customer email.");
            }
            if (source == null || category == null || priority == null) {
                throw invalid("Source, category and priority are required.");
            }
            return new Intake(required(customerName, "Customer name", 120), email,
                required(subject, "Subject", 180), required(message, "Message", 10000),
                source, category, priority, departmentId);
        }

        private static String required(String value, String field, int limit) {
            if (value == null || value.isBlank() || value.strip().length() > limit || value.indexOf(0) >= 0) {
                throw invalid(field + " must have between 1 and " + limit + " characters.");
            }
            return value.strip();
        }
    }

    public record StatusUpdate(EnquiryStatus status, Long version) {}
    public record Department(UUID id, String name) {}
    public record Summary(UUID id, String customerName, String subject, Source source, Category category,
                          Priority priority, EnquiryStatus status, String department, boolean synthetic,
                          OffsetDateTime createdAt, OffsetDateTime updatedAt) {}
    public record Event(UUID id, String event, EnquiryStatus previousStatus, EnquiryStatus nextStatus,
                        OffsetDateTime occurredAt) {}
    public record Detail(Summary enquiry, String customerEmail, String message, long version,
                         List<EnquiryStatus> allowedStatuses, List<Event> activity, UUID approvalId) {}
    public record Page(List<Summary> items, long total, int page, int size) {}
    public record Day(LocalDate date, long count) {}
    public record Overview(long total, Map<EnquiryStatus, Long> statuses, Map<Category, Long> categories,
                           List<Day> activity, List<Summary> recent) {}

    static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
