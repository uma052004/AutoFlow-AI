package ai.autoflow.identity;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
class DemoFixtures implements ApplicationRunner {
    private final String url;
    private final String user;
    private final String password;
    private final String demoPassword;
    private final PasswordEncoder encoder;

    DemoFixtures(@Value("${spring.flyway.url}") String url,
                 @Value("${spring.flyway.user}") String user,
                 @Value("${spring.flyway.password}") String password,
                 @Value("${autoflow.demo-password}") String demoPassword,
                 PasswordEncoder encoder) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.demoPassword = demoPassword;
        this.encoder = encoder;
    }

    @Override
    public void run(ApplicationArguments args) throws SQLException {
        if (demoPassword.isEmpty()) {
            return;
        }
        if (demoPassword.length() < 12 || demoPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Demo password must be at least 12 characters and at most 72 UTF-8 bytes");
        }
        String hash = encoder.encode(demoPassword);
        try (Connection db = DriverManager.getConnection(url, user, password)) {
            db.setAutoCommit(false);
            seed(db, "northwind", "Northwind Support", "operator@example.test", hash, "OPERATOR", "AUDITOR");
            seed(db, "harbor", "Harbor Services", "reviewer@example.test", hash, "APPROVER");
            seed(db, "northwind", "Northwind Support", "northwind-reviewer@example.test", hash, "APPROVER");
            db.commit();
        }
    }

    private void seed(Connection db, String slug, String name, String email, String hash,
                      String... roles) throws SQLException {
        UUID orgId = UUID.nameUUIDFromBytes(slug.getBytes(StandardCharsets.UTF_8));
        UUID userId = UUID.nameUUIDFromBytes(email.getBytes(StandardCharsets.UTF_8));
        execute(db, "insert into organizations(id, slug, name) values (?, ?, ?) on conflict (id) do nothing",
            orgId, slug, name);
        execute(db, """
            insert into users(id, email, password_hash, verified_at)
            values (?, ?, ?, now()) on conflict (id) do update set password_hash = excluded.password_hash
            """, userId, email, hash);
        if (execute(db, "insert into memberships(org_id, user_id) values (?, ?) on conflict do nothing", orgId, userId) == 1) {
            for (String role : roles) {
                execute(db, "insert into membership_roles(org_id, user_id, role) values (?, ?, ?)", orgId, userId, role);
            }
        }
        seedEnquiries(db, orgId, userId, slug.equals("northwind"));
        seedPolicies(db, orgId, name);
    }

    private void seedPolicies(Connection db, UUID orgId, String name) throws SQLException {
        String originalRefundPolicy = "Billing reviews invoice identifiers and reported amounts against payment records. A duplicate payment and refund eligibility must be verified by an authorized reviewer before any refund is approved or issued. Do not guarantee eligibility or timing.";
        String[][] policies = {
            {"BILLING", "Duplicate payment and refund policy",
                originalRefundPolicy + " A refund typically takes 5–7 business days to process after verification and approval."},
            {"TECHNICAL_SUPPORT", "Technical incident handling",
                "Technical Support reviews the affected service, symptoms, time and impact. Use the incident process for a reported outage and avoid stating that service has been restored without confirmation."},
            {"ACCOUNT", "Account changes and verification",
                "Customer Support asks the account owner to complete identity verification before sensitive changes. Customers should never share passwords or one-time codes."},
            {"FEEDBACK", "Product feedback intake",
                "Record the suggestion, affected feature and customer context. Share the suggestion with the responsible team without promising a release."},
            {"GENERAL", "General customer enquiry handling",
                "Customer Support acknowledges the request and identifies the next internal step. Ask for missing information that is necessary to review the request."},
        };
        for (String[] policy : policies) {
            UUID id = UUID.nameUUIDFromBytes((orgId + ":policy:" + policy[0]).getBytes(StandardCharsets.UTF_8));
            execute(db, """
                insert into workflow_policies(org_id,id,title,category,content) values(?,?,?,?,?)
                on conflict (org_id,id) do update set content=excluded.content
                where workflow_policies.category='BILLING' and workflow_policies.content=?
                """, orgId, id, name + " · " + policy[1], policy[0], policy[2], originalRefundPolicy);
        }
    }

    private void seedEnquiries(Connection db, UUID orgId, UUID userId, boolean northwind) throws SQLException {
        String[] departments = {"Customer Support", "Billing", "Technical Support"};
        UUID[] departmentIds = new UUID[departments.length];
        for (int index = 0; index < departments.length; index++) {
            departmentIds[index] = UUID.nameUUIDFromBytes((orgId + ":department:" + index).getBytes(StandardCharsets.UTF_8));
            execute(db, "insert into departments(org_id, id, name) values (?, ?, ?) on conflict do nothing",
                orgId, departmentIds[index], departments[index]);
        }
        String[] subjects = northwind
            ? new String[]{"Duplicate charge on August invoice", "Update workspace billing address", "Cannot access reporting exports", "Portal navigation feedback", "Request a copy of our service agreement"}
            : new String[]{"Harbor invoice address correction", "Intermittent dashboard timeout", "Change the account contact", "Question about onboarding", "Suggest a weekly summary"};
        String[] categories = northwind
            ? new String[]{"BILLING", "BILLING", "TECHNICAL_SUPPORT", "FEEDBACK", "GENERAL"}
            : new String[]{"BILLING", "TECHNICAL_SUPPORT", "ACCOUNT", "GENERAL", "FEEDBACK"};
        String[] statuses = {"PENDING", "PROCESSING", "AWAITING_APPROVAL", "RESOLVED", "PENDING"};
        int[] ages = {0, 1, 3, 4, 6};
        for (int index = 0; index < subjects.length; index++) {
            UUID id = UUID.nameUUIDFromBytes((orgId + ":sample:" + index).getBytes(StandardCharsets.UTF_8));
            int department = switch (categories[index]) {
                case "BILLING" -> 1;
                case "TECHNICAL_SUPPORT" -> 2;
                default -> 0;
            };
            int inserted = execute(db, """
                insert into enquiries (org_id, id, created_by, customer_name, customer_email, subject, message,
                    source, category, priority, department_id, status, synthetic, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true, now() - ? * interval '1 day',
                    now() - ? * interval '1 day')
                on conflict (org_id, id) do nothing
                """, orgId, id, userId, "Demo Customer " + (index + 1),
                "sample-" + (index + 1) + "@example.test", subjects[index],
                "Synthetic customer enquiry for the local demonstration. Topic: " + subjects[index] + ".",
                index % 2 == 0 ? "EMAIL" : "WEB", categories[index], index == 2 ? "HIGH" : "NORMAL",
                departmentIds[department], statuses[index], ages[index], ages[index]);
            if (inserted == 1) {
                execute(db, """
                    insert into audit_events (org_id, actor_id, enquiry_id, event_name, next_status, occurred_at, actor_kind)
                    select org_id, created_by, id, 'ENQUIRY_CREATED', status, created_at, 'SYSTEM' from enquiries
                    where org_id = ? and id = ?
                    """, orgId, id);
            }
        }
    }

    private int execute(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                statement.setObject(index + 1, values[index]);
            }
            return statement.executeUpdate();
        }
    }
}
