package ai.autoflow.enquiry;

public enum EnquiryStatus {
    PENDING, PROCESSING, AWAITING_APPROVAL, APPROVED, RESOLVED;

    public boolean canMoveTo(EnquiryStatus next) {
        return switch (this) {
            case PENDING -> next == PROCESSING || next == RESOLVED;
            case PROCESSING -> next == PENDING || next == AWAITING_APPROVAL || next == RESOLVED;
            case AWAITING_APPROVAL -> next == PROCESSING;
            case APPROVED -> false;
            case RESOLVED -> next == PENDING;
        };
    }
}
