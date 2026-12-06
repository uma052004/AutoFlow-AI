package ai.autoflow.settings;

import ai.autoflow.audit.AuditWriter;
import ai.autoflow.organization.TenantAccess;
import com.fasterxml.jackson.annotation.JsonCreator;
import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class SettingsService {
    enum Role {
        ORG_ADMIN, REQUESTER, OPERATOR, APPROVER, AUDITOR;

        @JsonCreator
        static Role parse(String value) {
            return Role.valueOf(value);
        }
    }
    record Profile(UUID id, String slug, String name, long version) {}
    record Member(UUID id, String email, boolean active, long version, List<Role> roles) {}
    @Schema(name = "SettingsDepartment")
    record Department(UUID id, String name, boolean active, long version) {}
    record Preferences(String email, String timezone, long version) {}
    record Rename(String name, Long version) {}
    record AddMember(String email, Set<Role> roles) {}
    record MemberChange(Boolean active, Set<Role> roles, Long version) {}
    record CreateDepartment(String name) {}
    record DepartmentChange(String name, Boolean active, Long version) {}
    record PreferenceChange(String timezone, Long version) {}
    record Page<T>(List<T> items, boolean hasMore) {
        static <T> Page<T> of(List<T> rows, int size) {
            return new Page<>(rows.subList(0, Math.min(size, rows.size())), rows.size() > size);
        }
    }

    private static final String MEMBER = """
        select m.user_id,settings_roster_email(m.org_id,m.user_id) as email,m.active,m.version,
            array(select r.role from membership_roles r where r.org_id=m.org_id and r.user_id=m.user_id
                  order by r.role) as roles
        from memberships m where m.org_id=:org
        """;
    private static final Set<String> ZONES = ZoneId.getAvailableZoneIds();
    private final TenantAccess tenants;
    private final JdbcClient db;
    private final AuditWriter audits;

    SettingsService(TenantAccess tenants, JdbcClient db, AuditWriter audits) {
        this.tenants = tenants;
        this.db = db;
        this.audits = audits;
    }

    @Transactional(readOnly = true)
    public Profile profile(String email, UUID org) {
        tenants.bind(email, org);
        return profile(org);
    }

    @Transactional
    public Profile rename(String email, UUID org, Rename input) {
        var actor = admin(email, org);
        String name = name(input.name());
        checkVersion(input.version());
        var previous = profile(org);
        current(input.version(), previous.version());
        if (name.equals(previous.name())) return previous;
        db.sql("update organizations set name=:name,version=version+1 where id=:org")
            .param("name", name).param("org", org).update();
        audits.settings(org, actor, "WORKSPACE_RENAMED", "WORKSPACE", org);
        return profile(org);
    }

    @Transactional(readOnly = true)
    public Page<Member> members(String email, UUID org, int page, int size) {
        tenants.bind(email, org, "ORG_ADMIN");
        long offset = offset(page, size);
        return Page.of(db.sql(MEMBER + " order by m.user_id limit :limit offset :offset")
            .param("org", org).param("limit", size + 1).param("offset", offset)
            .query((row, index) -> member(row)).list(), size);
    }

    @Transactional
    public Member addMember(String email, UUID org, AddMember input) {
        var actor = admin(email, org);
        if (input.email() == null || input.email().strip().length() > 254 || !input.email().strip().matches("[^\\s@]+@[^\\s@]+")) {
            throw bad("Enter an existing account email address.");
        }
        var roles = roles(input.roles());
        String targetEmail = input.email().strip().toLowerCase(Locale.ROOT);
        UUID target = eligible(org, targetEmail);
        if (db.sql("insert into memberships(org_id,user_id) values(:org,:id) on conflict do nothing")
            .param("org", org).param("id", target).update() == 0) throw conflict("The account is already a member.");
        saveRoles(org, target, roles);
        audits.settings(org, actor, "MEMBERSHIP_CREATED", "MEMBERSHIP", target);
        return new Member(target, targetEmail, true, 0, roles);
    }

    @Transactional
    public Member changeMember(String email, UUID org, UUID target, MemberChange input) {
        var actor = admin(email, org);
        checkVersion(input.version());
        if (input.active() == null && input.roles() == null) throw bad("Provide roles or membership state.");
        var previous = db.sql(MEMBER + " and m.user_id=:id").param("org", org).param("id", target)
            .query((row, index) -> member(row)).optional().orElseThrow(SettingsService::missing);
        current(input.version(), previous.version());
        var roles = input.roles() == null ? previous.roles() : roles(input.roles());
        boolean active = input.active() == null ? previous.active() : input.active();
        if (active == previous.active() && roles.equals(previous.roles())) return previous;
        if ((active && !previous.active()) || !previous.roles().containsAll(roles)) eligible(org, previous.email());
        db.sql("update memberships set active=:active,version=version+1 where org_id=:org and user_id=:id")
            .param("org", org).param("id", target).param("active", active).update();
        if (!roles.equals(previous.roles())) {
            db.sql("delete from membership_roles where org_id=:org and user_id=:id")
                .param("org", org).param("id", target).update();
            saveRoles(org, target, roles);
        }
        if (db.sql("select settings_active_admin_count(:org)").param("org", org).query(Long.class).single() == 0) {
            throw conflict("The workspace must retain an active administrator.");
        }
        audits.settings(org, actor, "MEMBERSHIP_UPDATED", "MEMBERSHIP", target);
        return new Member(target, previous.email(), active, previous.version() + 1, roles);
    }

    @Transactional(readOnly = true)
    public Page<Department> departments(String email, UUID org, int page, int size) {
        tenants.bind(email, org, "ORG_ADMIN");
        long offset = offset(page, size);
        return Page.of(db.sql("""
            select id,name,active,version from departments where org_id=:org
            order by name,id limit :limit offset :offset
            """).param("org", org).param("limit", size + 1).param("offset", offset).query(Department.class).list(), size);
    }

    @Transactional
    public Department createDepartment(String email, UUID org, CreateDepartment input) {
        var actor = admin(email, org);
        var result = new Department(UUID.randomUUID(), name(input.name()), true, 0);
        if (db.sql("insert into departments(org_id,id,name) values(:org,:id,:name) on conflict (org_id,name) do nothing")
            .param("org", org).param("id", result.id()).param("name", result.name()).update() == 0) {
            throw conflict("A department already has that name.");
        }
        audits.settings(org, actor, "DEPARTMENT_CREATED", "DEPARTMENT", result.id());
        return result;
    }

    @Transactional
    public Department changeDepartment(String email, UUID org, UUID id, DepartmentChange input) {
        var actor = admin(email, org);
        checkVersion(input.version());
        if (input.name() == null && input.active() == null) throw bad("Provide a department name or state.");
        var previous = db.sql("select id,name,active,version from departments where org_id=:org and id=:id")
            .param("org", org).param("id", id).query(Department.class).optional().orElseThrow(SettingsService::missing);
        current(input.version(), previous.version());
        String name = input.name() == null ? previous.name() : name(input.name());
        boolean active = input.active() == null ? previous.active() : input.active();
        if (name.equals(previous.name()) && active == previous.active()) return previous;
        try {
            db.sql("update departments set name=:name,active=:active,version=version+1 where org_id=:org and id=:id")
                .param("org", org).param("id", id).param("name", name).param("active", active).update();
        } catch (DuplicateKeyException error) {
            throw conflict("A department already has that name.");
        }
        audits.settings(org, actor, "DEPARTMENT_UPDATED", "DEPARTMENT", id);
        return new Department(id, name, active, previous.version() + 1);
    }

    @Transactional(readOnly = true)
    public Preferences preferences(String email) {
        UUID id = self(email);
        return db.sql("select timezone,version from user_preferences where user_id=:id")
            .param("id", id).query((row, index) -> new Preferences(email, row.getString(1), row.getLong(2)))
            .optional().orElse(new Preferences(email, null, 0));
    }

    @Transactional
    public Preferences changePreferences(String email, PreferenceChange input) {
        UUID id = self(email);
        checkVersion(input.version());
        String zone = input.timezone();
        if (zone != null && (zone.length() > 100 || !ZONES.contains(zone))) throw bad("Choose a supported IANA timezone.");
        int changed = input.version() == 0
            ? db.sql("insert into user_preferences(user_id,timezone,version) values(:id,:zone,1) on conflict do nothing")
                .param("id", id).param("zone", zone).update()
            : db.sql("update user_preferences set timezone=:zone,version=version+1 where user_id=:id and version=:version")
                .param("id", id).param("zone", zone).param("version", input.version()).update();
        if (changed != 1) throw conflict("Settings changed. Reload and try again.");
        return new Preferences(email, zone, input.version() + 1);
    }

    private Profile profile(UUID org) {
        return db.sql("select id,slug,name,version from organizations where id=:org").param("org", org)
            .query(Profile.class).optional().orElseThrow(SettingsService::missing);
    }

    private AuditWriter.Actor admin(String email, UUID org) {
        tenants.bind(email, org, "ORG_ADMIN");
        db.sql("select id from organizations where id=:org for update")
            .param("org", org).query(UUID.class).optional().orElseThrow(SettingsService::missing);
        var actor = tenants.bind(email, org, "ORG_ADMIN");
        return AuditWriter.Actor.human(actor.userId(), email, actor.role());
    }

    private UUID eligible(UUID org, String email) {
        return db.sql("select user_id from settings_member_identity(:org,:email)")
            .param("org", org).param("email", email).query(UUID.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Eligible account unavailable."));
    }

    private UUID self(String email) {
        UUID id = db.sql("select settings_self(:email)").param("email", email).query(UUID.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        db.sql("select set_config('autoflow.user_id',:id,true)").param("id", id.toString()).query(String.class).single();
        return id;
    }

    private void saveRoles(UUID org, UUID target, List<Role> roles) {
        for (Role role : roles) {
            db.sql("insert into membership_roles(org_id,user_id,role) values(:org,:id,:role)")
                .param("org", org).param("id", target).param("role", role.name()).update();
        }
    }

    private static Member member(ResultSet row) throws SQLException {
        var roles = java.util.Arrays.stream((String[]) row.getArray("roles").getArray()).map(Role::valueOf).toList();
        return new Member(row.getObject("user_id", UUID.class), row.getString("email"), row.getBoolean("active"),
            row.getLong("version"), roles);
    }

    private static List<Role> roles(Set<Role> roles) {
        if (roles == null || roles.isEmpty() || roles.stream().anyMatch(java.util.Objects::isNull)) {
            throw bad("Choose at least one tenant role.");
        }
        return roles.stream().sorted(java.util.Comparator.comparing(Role::name)).toList();
    }

    private static long offset(int page, int size) {
        if (page < 1 || page > 10_000 || size < 1 || size > 100) throw bad("Invalid page or page size.");
        return (long) (page - 1) * size;
    }

    static String name(String value) {
        if (value == null || value.codePoints().anyMatch(Character::isISOControl)) throw bad("Enter a valid name.");
        String clean = value.strip();
        int length = clean.codePointCount(0, clean.length());
        if (length < 1 || length > 120) throw bad("Names must have between 1 and 120 characters.");
        return clean;
    }

    private static void checkVersion(Long version) {
        if (version == null || version < 0) throw bad("A valid version is required.");
    }

    private static void current(long expected, long actual) {
        if (expected != actual) throw conflict("Settings changed. Reload and try again.");
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Settings record unavailable.");
    }

    private static ResponseStatusException bad(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }

    private static ResponseStatusException conflict(String detail) {
        return new ResponseStatusException(HttpStatus.CONFLICT, detail);
    }
}
